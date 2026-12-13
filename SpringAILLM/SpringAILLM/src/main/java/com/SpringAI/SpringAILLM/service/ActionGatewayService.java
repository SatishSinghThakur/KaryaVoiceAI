package com.SpringAI.SpringAILLM.service;

import com.SpringAI.SpringAILLM.config.GatewayApiException;
import com.SpringAI.SpringAILLM.config.KaryaVoiceProperties;
import com.SpringAI.SpringAILLM.domain.ErpModels.AuditLogEntry;
import com.SpringAI.SpringAILLM.domain.ErpModels.BillingInvoice;
import com.SpringAI.SpringAILLM.domain.ErpModels.CalendarEvent;
import com.SpringAI.SpringAILLM.domain.ErpModels.InventoryItem;
import com.SpringAI.SpringAILLM.domain.ErpModels.WorkOrder;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.ActionExecutionReceipt;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.ApprovalDecisionRequest;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.BenchmarkRunResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.DraftActionBundle;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.EdgeAudioTelemetry;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.LatencyBreakdown;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.OfflineBatchSyncRequest;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.OfflineBatchSyncResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.OfflineQueueItem;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.OfflineSyncItemResult;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.RejectDecisionRequest;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.TelemetrySummaryResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.UnitEconomicsBreakdown;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.VoiceExtractionResult;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.VoiceParseRequest;
import com.SpringAI.SpringAILLM.service.SopGroundingValidatorService.ValidationOutcome;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * Approval-Gated Spring Boot Action Gateway.
 * Enforces zero direct model-to-DB writes, payload-hashed idempotency keys,
 * optimistic work-order version checks, stock re-validation at commit,
 * and HMAC-SHA256 single-use approval tokens.
 */
@Service
public class ActionGatewayService {

    private static final ZoneId INDIA_ZONE = ZoneId.of("Asia/Kolkata");

    private final KaryaVoiceProperties properties;
    private final FieldErpSandboxService erpSandbox;
    private final GeminiVoiceExtractionService geminiExtractor;
    private final SopGroundingValidatorService sopValidator;
    private final UnitEconomicsAndLatencyService telemetryService;

    private final Map<String, DraftActionBundle> draftsById = new ConcurrentHashMap<>();
    private final Map<String, String> draftIdByIdempotencyKey = new ConcurrentHashMap<>();
    private final Map<String, String> payloadHashByIdempotencyKey = new ConcurrentHashMap<>();
    private final Map<String, ActionExecutionReceipt> receiptsByIdempotencyKey = new ConcurrentHashMap<>();

    public ActionGatewayService(
            KaryaVoiceProperties properties,
            FieldErpSandboxService erpSandbox,
            GeminiVoiceExtractionService geminiExtractor,
            SopGroundingValidatorService sopValidator,
            UnitEconomicsAndLatencyService telemetryService
    ) {
        this.properties = properties;
        this.erpSandbox = erpSandbox;
        this.geminiExtractor = geminiExtractor;
        this.sopValidator = sopValidator;
        this.telemetryService = telemetryService;
    }

    public synchronized void resetAll() {
        draftsById.clear();
        draftIdByIdempotencyKey.clear();
        payloadHashByIdempotencyKey.clear();
        receiptsByIdempotencyKey.clear();
        erpSandbox.resetSandbox();
        telemetryService.reset();
    }

    public DraftActionBundle parseAndDraft(VoiceParseRequest request, String geminiHeaderKey) {
        String idempotencyKey = (request.idempotencyKey() != null && !request.idempotencyKey().isBlank())
                ? request.idempotencyKey().trim()
                : "IDEM-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        String requestHash = hashRequestPayload(request);
        String existingDraftId = draftIdByIdempotencyKey.get(idempotencyKey);
        if (existingDraftId != null && draftsById.containsKey(existingDraftId)) {
            String originalHash = payloadHashByIdempotencyKey.get(idempotencyKey);
            if (!Objects.equals(originalHash, requestHash)) {
                throw new GatewayApiException(
                        409,
                        "Idempotency key '" + idempotencyKey + "' already belongs to different report content."
                );
            }
            telemetryService.recordIdempotentReplayPrevented();
            DraftActionBundle cached = draftsById.get(existingDraftId);
            return new DraftActionBundle(
                    cached.draftId(),
                    cached.idempotencyKey(),
                    cached.approvalToken(),
                    cached.status(),
                    cached.createdAt(),
                    cached.expiresAt(),
                    true,
                    cached.blockedFromCommit(),
                    cached.blockReason(),
                    cached.workOrderVersion(),
                    cached.extraction(),
                    cached.validationChecks(),
                    cached.proposedActions(),
                    cached.latency(),
                    cached.unitEconomics()
            );
        }

        EdgeAudioTelemetry edge = request.edgeAudioTelemetry() != null
                ? request.edgeAudioTelemetry()
                : EdgeAudioTelemetry.defaults();

        long extractStart = System.nanoTime();
        VoiceExtractionResult extraction = geminiExtractor.extract(request, geminiHeaderKey);
        long geminiExtractMs = Math.max(extraction.geminiLatencyMs(), nanosToMs(extractStart));

        long validateStart = System.nanoTime();
        ValidationOutcome validation = sopValidator.validateAndBuildProposals(extraction, edge);
        long sopValidateMs = Math.max(1L, nanosToMs(validateStart));

        int workOrderVersion = erpSandbox.findWorkOrder(extraction.workOrderId())
                .map(WorkOrder::version)
                .orElse(0);

        long edgeVadMs = edge.edgeProcessingMs() != null ? edge.edgeProcessingMs() : 12L;
        long bargeInMs = edge.bargeInTurnaroundMs() != null ? edge.bargeInTurnaroundMs() : 0L;
        long draftTotalMs = edgeVadMs + geminiExtractMs + sopValidateMs;

        LatencyBreakdown latency = new LatencyBreakdown(
                edgeVadMs,
                bargeInMs,
                geminiExtractMs,
                sopValidateMs,
                draftTotalMs,
                null,
                null
        );
        UnitEconomicsBreakdown economics = telemetryService.calculateEconomics(extraction, edge);

        String draftId = "DRF-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(properties.getGateway().getTokenTtlSeconds());
        String approvalToken = signApprovalToken(draftId, idempotencyKey, expiresAt.getEpochSecond());

        DraftActionBundle bundle = new DraftActionBundle(
                draftId,
                idempotencyKey,
                approvalToken,
                validation.blockedFromCommit() ? "BLOCKED_BY_SOP" : "AWAITING_APPROVAL",
                now,
                expiresAt,
                false,
                validation.blockedFromCommit(),
                validation.blockReason(),
                workOrderVersion,
                extraction,
                validation.checks(),
                validation.proposedActions(),
                latency,
                economics
        );

        draftsById.put(draftId, bundle);
        draftIdByIdempotencyKey.put(idempotencyKey, draftId);
        payloadHashByIdempotencyKey.put(idempotencyKey, requestHash);
        telemetryService.recordDraft(latency, economics, edge, extraction.bargeInApplied());

        erpSandbox.appendAudit(
                "AGENT_ORCHESTRATOR",
                "DRAFT_PROPOSED",
                draftId,
                bundle.status(),
                idempotencyKey,
                fingerprint(approvalToken),
                "Proposed " + bundle.proposedActions().size() + " actions for " + extraction.workOrderId()
                        + " via " + extraction.providerMode()
        );

        return bundle;
    }

    public synchronized ActionExecutionReceipt approveAndCommit(String draftId, ApprovalDecisionRequest decision) {
        DraftActionBundle draft = draftsById.get(draftId);
        if (draft == null) {
            throw new GatewayApiException(404, "Unknown draftId: " + draftId);
        }

        verifyApprovalToken(draft, decision.approvalToken());

        ActionExecutionReceipt existingReceipt = receiptsByIdempotencyKey.get(draft.idempotencyKey());
        if (existingReceipt != null) {
            telemetryService.recordIdempotentReplayPrevented();
            return new ActionExecutionReceipt(
                    existingReceipt.receiptId(),
                    existingReceipt.draftId(),
                    existingReceipt.idempotencyKey(),
                    true,
                    existingReceipt.status(),
                    existingReceipt.executedAt(),
                    existingReceipt.workOrderId(),
                    existingReceipt.serviceVisitStatus(),
                    existingReceipt.skuCode(),
                    existingReceipt.inventoryRemaining(),
                    existingReceipt.invoiceId(),
                    existingReceipt.billedAmountInr(),
                    existingReceipt.calendarEventId(),
                    existingReceipt.auditId(),
                    existingReceipt.latency(),
                    existingReceipt.unitEconomics()
            );
        }

        if ("REJECTED".equals(draft.status())) {
            throw new GatewayApiException(409, "Draft " + draftId + " was rejected and cannot be committed.");
        }

        long commitStart = System.nanoTime();

        VoiceExtractionResult effectiveExtraction = applyTechnicianEdits(draft.extraction(), decision);
        ValidationOutcome revalidated = sopValidator.validateAndBuildProposals(
                effectiveExtraction,
                EdgeAudioTelemetry.defaults()
        );
        if (revalidated.blockedFromCommit()) {
            throw new GatewayApiException(422, "SOP Guardrail blocked commit: " + revalidated.blockReason());
        }

        WorkOrder currentWo = erpSandbox.findWorkOrder(effectiveExtraction.workOrderId())
                .orElseThrow(() -> new GatewayApiException(404, "Work order not found: " + effectiveExtraction.workOrderId()));
        if (currentWo.version() != draft.workOrderVersion()) {
            throw new GatewayApiException(
                    409,
                    "Work order " + currentWo.workOrderId() + " changed since draft preview. Create a fresh draft."
            );
        }

        String actor = (decision.technicianId() != null && !decision.technicianId().isBlank())
                ? decision.technicianId()
                : "Rajesh Kumar (Tech-07)";

        InventoryItem updatedItem = erpSandbox.deductStock(
                effectiveExtraction.skuCode(),
                effectiveExtraction.skuQuantity()
        );

        WorkOrder completedWo = erpSandbox.completeWorkOrder(
                effectiveExtraction.workOrderId(),
                draft.workOrderVersion(),
                actor,
                decision.editedNotes() != null && !decision.editedNotes().isBlank()
                        ? decision.editedNotes()
                        : effectiveExtraction.summary()
        );

        int finalAmount = effectiveExtraction.finalAmountInr() != null ? effectiveExtraction.finalAmountInr() : 0;
        BillingInvoice invoice = erpSandbox.createInvoice(
                completedWo.workOrderId(),
                completedWo.customerName(),
                finalAmount,
                completedWo.warrantyActive(),
                draft.idempotencyKey()
        );

        String calendarEventId = null;
        if (effectiveExtraction.followUpRequested()) {
            String followDate = effectiveExtraction.followUpDate() != null
                    ? effectiveExtraction.followUpDate()
                    : LocalDate.now(INDIA_ZONE).plusDays(1).toString();
            CalendarEvent event = erpSandbox.createCalendarEvent(
                    completedWo.workOrderId(),
                    completedWo.customerName(),
                    followDate,
                    "Follow-up inspection after " + effectiveExtraction.skuCode() + " replacement"
            );
            calendarEventId = event.eventId();
        }

        AuditLogEntry audit = erpSandbox.appendAudit(
                actor,
                "APPROVED_COMMIT",
                completedWo.workOrderId(),
                "EXECUTED",
                draft.idempotencyKey(),
                fingerprint(decision.approvalToken()),
                "Committed 4-system update: WO=" + completedWo.status()
                        + ", SKU=" + updatedItem.skuCode() + " (rem=" + updatedItem.stockOnHand() + ")"
                        + ", INV=" + invoice.invoiceId() + " (₹" + invoice.amountInr() + ")"
                        + (calendarEventId != null ? ", CAL=" + calendarEventId : "")
        );

        long commitMs = Math.max(2L, nanosToMs(commitStart));
        long endToEndMs = draft.latency().draftTotalMs() + commitMs;
        LatencyBreakdown finalLatency = new LatencyBreakdown(
                draft.latency().edgeVadMs(),
                draft.latency().bargeInTurnaroundMs(),
                draft.latency().geminiExtractMs(),
                draft.latency().sopValidateMs(),
                draft.latency().draftTotalMs(),
                commitMs,
                endToEndMs
        );

        telemetryService.recordCommit(finalLatency);

        DraftActionBundle executedBundle = new DraftActionBundle(
                draft.draftId(),
                draft.idempotencyKey(),
                draft.approvalToken(),
                "EXECUTED",
                draft.createdAt(),
                draft.expiresAt(),
                draft.idempotentReplay(),
                false,
                null,
                completedWo.version(),
                effectiveExtraction,
                revalidated.checks(),
                revalidated.proposedActions(),
                finalLatency,
                draft.unitEconomics()
        );
        draftsById.put(draftId, executedBundle);

        ActionExecutionReceipt receipt = new ActionExecutionReceipt(
                "RCP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                draftId,
                draft.idempotencyKey(),
                false,
                "EXECUTED",
                Instant.now(),
                completedWo.workOrderId(),
                completedWo.status(),
                updatedItem.skuCode(),
                updatedItem.stockOnHand(),
                invoice.invoiceId(),
                invoice.amountInr(),
                calendarEventId,
                audit.auditId(),
                finalLatency,
                draft.unitEconomics()
        );
        receiptsByIdempotencyKey.put(draft.idempotencyKey(), receipt);
        return receipt;
    }

    public synchronized DraftActionBundle rejectDraft(String draftId, RejectDecisionRequest decision) {
        DraftActionBundle draft = draftsById.get(draftId);
        if (draft == null) {
            throw new GatewayApiException(404, "Unknown draftId: " + draftId);
        }
        verifyApprovalToken(draft, decision.approvalToken());
        if ("EXECUTED".equals(draft.status())) {
            throw new GatewayApiException(409, "Committed draft cannot be rejected.");
        }

        String actor = (decision.technicianId() != null && !decision.technicianId().isBlank())
                ? decision.technicianId()
                : "Rajesh Kumar (Tech-07)";

        DraftActionBundle rejected = new DraftActionBundle(
                draft.draftId(),
                draft.idempotencyKey(),
                draft.approvalToken(),
                "REJECTED",
                draft.createdAt(),
                draft.expiresAt(),
                draft.idempotentReplay(),
                true,
                decision.reason() != null ? decision.reason() : "Rejected by technician at approval gate.",
                draft.workOrderVersion(),
                draft.extraction(),
                draft.validationChecks(),
                draft.proposedActions(),
                draft.latency(),
                draft.unitEconomics()
        );
        draftsById.put(draftId, rejected);

        erpSandbox.appendAudit(
                actor,
                "DRAFT_REJECTED",
                draftId,
                "REJECTED",
                draft.idempotencyKey(),
                fingerprint(decision.approvalToken()),
                "Technician rejected draft: " + rejected.blockReason()
        );
        return rejected;
    }

    public OfflineBatchSyncResponse syncOfflineBatch(OfflineBatchSyncRequest batchRequest, String geminiHeaderKey) {
        long start = System.nanoTime();
        List<OfflineQueueItem> items = batchRequest != null && batchRequest.items() != null
                ? batchRequest.items()
                : List.of();
        List<OfflineSyncItemResult> results = new ArrayList<>();
        int newlyProcessed = 0;
        int deduplicated = 0;

        for (OfflineQueueItem item : items) {
            VoiceParseRequest baseReq = item.request();
            EdgeAudioTelemetry edge = baseReq.edgeAudioTelemetry() != null
                    ? new EdgeAudioTelemetry(
                    baseReq.edgeAudioTelemetry().snrDb(),
                    baseReq.edgeAudioTelemetry().noiseFloorDb(),
                    baseReq.edgeAudioTelemetry().speechEnergyDb(),
                    baseReq.edgeAudioTelemetry().noiseSuppressedDb(),
                    baseReq.edgeAudioTelemetry().vadSpeechMs(),
                    baseReq.edgeAudioTelemetry().highPassCutoffHz(),
                    baseReq.edgeAudioTelemetry().noiseFilterEnabled(),
                    baseReq.edgeAudioTelemetry().bargeInCount(),
                    baseReq.edgeAudioTelemetry().bargeInTurnaroundMs(),
                    baseReq.edgeAudioTelemetry().audioDurationSec(),
                    true,
                    baseReq.edgeAudioTelemetry().queueAgeMs(),
                    baseReq.edgeAudioTelemetry().edgeProcessingMs()
            )
                    : EdgeAudioTelemetry.defaults();

            VoiceParseRequest normalizedReq = new VoiceParseRequest(
                    baseReq.workOrderHint(),
                    baseReq.transcript(),
                    baseReq.rawTranscriptBeforeBargeIn(),
                    baseReq.languageMode(),
                    item.idempotencyKey(),
                    edge,
                    baseReq.audioBase64(),
                    baseReq.audioMimeType(),
                    baseReq.preferLiveGemini()
            );

            DraftActionBundle draft = parseAndDraft(normalizedReq, geminiHeaderKey);
            ActionExecutionReceipt receipt = null;
            String msg;
            if (draft.idempotentReplay()) {
                deduplicated++;
                receipt = receiptsByIdempotencyKey.get(draft.idempotencyKey());
                msg = "Idempotency key already processed; prevented duplicate ERP write.";
            } else {
                newlyProcessed++;
                if (item.autoApproveIfValid() && !draft.blockedFromCommit()) {
                    receipt = approveAndCommit(draft.draftId(), new ApprovalDecisionRequest(
                            draft.approvalToken(),
                            item.technicianId(),
                            null, null, null, null
                    ));
                    msg = "Offline job synced and committed via approval token.";
                } else {
                    msg = draft.blockedFromCommit()
                            ? "Offline job synced; paused at SOP guardrail: " + draft.blockReason()
                            : "Offline job synced; awaiting technician approval.";
                }
            }

            results.add(new OfflineSyncItemResult(
                    item.clientQueueId(),
                    item.idempotencyKey(),
                    draft.idempotentReplay(),
                    receipt != null ? receipt.status() : draft.status(),
                    draft,
                    receipt,
                    msg
            ));
        }

        long batchMs = Math.max(1L, nanosToMs(start));
        return new OfflineBatchSyncResponse(items.size(), newlyProcessed, deduplicated, batchMs, results);
    }

    public BenchmarkRunResponse runBenchmarkSuite(String geminiHeaderKey) {
        long start = System.nanoTime();
        resetAll();
        List<String> summaries = new ArrayList<>();

        DraftActionBundle d1 = parseAndDraft(new VoiceParseRequest(
                "WO-2048",
                "Sharma Agro pump repair complete. Seal #402 replaced. Charge ₹1,450—wait, ₹1,200 warranty rate. Kal follow-up.",
                "Sharma Agro pump repair complete. Seal #402 replaced. Charge ₹1,450",
                "Hinglish",
                "BENCH-WO2048-01",
                new EdgeAudioTelemetry(21.4, -54.0, -22.0, 16.8, 3600L, 110, true, 1, 38L, 8.4, false, 0L, 11L),
                null, null, false
        ), geminiHeaderKey);
        ActionExecutionReceipt r1 = approveAndCommit(d1.draftId(), new ApprovalDecisionRequest(
                d1.approvalToken(), "Rajesh Kumar (Tech-07)", null, null, null, null
        ));
        summaries.add("1) Noisy Hinglish + Barge-In (WO-2048): draft=" + d1.latency().draftTotalMs()
                + "ms, commit=" + r1.latency().commitExecutionMs() + "ms, ₹" + r1.billedAmountInr()
                + ", cost=$" + r1.unitEconomics().totalCostUsd());

        DraftActionBundle d2 = parseAndDraft(new VoiceParseRequest(
                "WO-2049",
                "Kisan Dairy borewell motor capacitor #108 replaced. Bill ₹950.",
                null,
                "Hinglish",
                "BENCH-WO2049-02",
                new EdgeAudioTelemetry(19.2, -50.0, -23.0, 13.5, 2900L, 110, true, 0, 0L, 6.2, false, 0L, 10L),
                null, null, false
        ), geminiHeaderKey);
        ActionExecutionReceipt r2 = approveAndCommit(d2.draftId(), new ApprovalDecisionRequest(
                d2.approvalToken(), "Rajesh Kumar (Tech-07)", null, null, null, null
        ));
        summaries.add("2) Standard Capacitor Job (WO-2049): draft=" + d2.latency().draftTotalMs()
                + "ms, commit=" + r2.latency().commitExecutionMs() + "ms, ₹" + r2.billedAmountInr());

        DraftActionBundle d3 = parseAndDraft(new VoiceParseRequest(
                "WO-2051",
                "Patel Krishi pump coil #512 3 units lagaya, bill ₹2,650.",
                null,
                "Hinglish",
                "BENCH-WO2051-03",
                new EdgeAudioTelemetry(17.8, -48.0, -24.0, 12.1, 3100L, 110, true, 0, 0L, 5.8, false, 0L, 9L),
                null, null, false
        ), geminiHeaderKey);
        summaries.add("3) SOP Stock Guardrail (WO-2051): status=" + d3.status() + ", blocked=" + d3.blockedFromCommit());

        VoiceParseRequest offlineReport = new VoiceParseRequest(
                "WO-2050",
                "GreenField solar inverter impeller #305 replaced. Charge ₹1,800 warranty. Parso follow-up.",
                null,
                "Hinglish",
                "BENCH-OFFLINE-WO2050-04",
                new EdgeAudioTelemetry(20.1, -51.0, -22.5, 15.0, 3400L, 110, true, 0, 0L, 7.1, true, 18400L, 12L),
                null, null, false
        );

        OfflineBatchSyncResponse syncRes = syncOfflineBatch(new OfflineBatchSyncRequest(List.of(
                new OfflineQueueItem("OFFQ-1", "BENCH-OFFLINE-WO2050-04", offlineReport, true, "Rajesh Kumar (Tech-07)"),
                new OfflineQueueItem("OFFQ-1-RETRY", "BENCH-OFFLINE-WO2050-04", offlineReport, true, "Rajesh Kumar (Tech-07)")
        )), geminiHeaderKey);
        summaries.add("4 & 5) Offline Queue + Duplicate Retry: newlyProcessed=" + syncRes.newlyProcessed()
                + ", deduplicatedReplays=" + syncRes.deduplicatedReplays()
                + ", batchMs=" + syncRes.batchSyncLatencyMs() + "ms");

        long totalMs = Math.max(1L, nanosToMs(start));
        TelemetrySummaryResponse telemetry = telemetryService.summarize(geminiExtractor.isServerKeyConfigured());
        return new BenchmarkRunResponse(
                "RUN-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                5,
                totalMs,
                summaries,
                telemetry
        );
    }

    public TelemetrySummaryResponse getTelemetrySummary() {
        return telemetryService.summarize(geminiExtractor.isServerKeyConfigured());
    }

    public List<DraftActionBundle> listDrafts() {
        return List.copyOf(draftsById.values());
    }

    private VoiceExtractionResult applyTechnicianEdits(
            VoiceExtractionResult base,
            ApprovalDecisionRequest decision
    ) {
        Integer amt = decision.editedAmountInr() != null ? decision.editedAmountInr() : base.finalAmountInr();
        int qty = decision.editedSkuQuantity() != null ? Math.max(1, decision.editedSkuQuantity()) : base.skuQuantity();
        String followDate = (decision.editedFollowUpDate() != null && !decision.editedFollowUpDate().isBlank())
                ? decision.editedFollowUpDate()
                : base.followUpDate();
        boolean followRequested = base.followUpRequested() || (decision.editedFollowUpDate() != null && !decision.editedFollowUpDate().isBlank());
        String summary = (decision.editedNotes() != null && !decision.editedNotes().isBlank())
                ? decision.editedNotes()
                : base.summary();
        boolean stillNeedsClarification = base.needsClarification() && decision.editedAmountInr() == null && decision.editedSkuQuantity() == null;

        return new VoiceExtractionResult(
                base.workOrderId(),
                base.customerName(),
                base.skuCode(),
                qty,
                base.quotedAmountInr(),
                amt,
                base.bargeInApplied(),
                base.bargeInCorrectionNote(),
                followRequested,
                followDate,
                stillNeedsClarification,
                stillNeedsClarification ? base.clarificationReason() : "",
                base.detectedLanguage(),
                summary,
                base.confidenceScore(),
                base.providerMode(),
                base.modelName(),
                base.inputTokens(),
                base.audioTokens(),
                base.outputTokens(),
                base.geminiLatencyMs()
        );
    }

    private void verifyApprovalToken(DraftActionBundle draft, String providedToken) {
        if (providedToken == null || !MessageDigest.isEqual(
                draft.approvalToken().getBytes(StandardCharsets.UTF_8),
                providedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new GatewayApiException(403, "Invalid approvalToken rejected by Action Gateway.");
        }
        if (Instant.now().isAfter(draft.expiresAt())) {
            throw new GatewayApiException(409, "Approval token expired; regenerate draft before committing.");
        }
    }

    private String hashRequestPayload(VoiceParseRequest req) {
        try {
            String canonical = Objects.toString(req.workOrderHint(), "")
                    + "|" + Objects.toString(req.transcript(), "")
                    + "|" + Objects.toString(req.rawTranscriptBeforeBargeIn(), "")
                    + "|" + Objects.toString(req.audioMimeType(), "")
                    + "|" + (req.audioBase64() != null ? req.audioBase64().hashCode() : 0);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to hash request payload", ex);
        }
    }

    private String signApprovalToken(String draftId, String idempotencyKey, long expEpochSec) {
        try {
            String payload = draftId + "|" + idempotencyKey + "|" + expEpochSec;
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec keySpec = new SecretKeySpec(
                    properties.getGateway().getApprovalSecret().getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"
            );
            mac.init(keySpec);
            String sig = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
            return draftId + "." + expEpochSec + "." + sig.substring(0, 24);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign approval token", ex);
        }
    }

    private String fingerprint(String token) {
        if (token == null || token.length() < 10) {
            return "NONE";
        }
        return token.substring(0, 8) + "..." + token.substring(token.length() - 6);
    }

    private long nanosToMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
