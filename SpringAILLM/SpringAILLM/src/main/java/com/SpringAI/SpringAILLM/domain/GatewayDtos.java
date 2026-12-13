package com.SpringAI.SpringAILLM.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/**
 * Request, response, validation, latency, and unit-economics DTOs
 * for the KaryaVoice AI Approval-Gated Action Gateway.
 */
public final class GatewayDtos {

    private GatewayDtos() {
    }

    public record EdgeAudioTelemetry(
            Double snrDb,
            Double noiseFloorDb,
            Double speechEnergyDb,
            Double noiseSuppressedDb,
            Long vadSpeechMs,
            Integer highPassCutoffHz,
            Boolean noiseFilterEnabled,
            Integer bargeInCount,
            Long bargeInTurnaroundMs,
            Double audioDurationSec,
            Boolean offlineQueued,
            Long queueAgeMs,
            Long edgeProcessingMs
    ) {
        public static EdgeAudioTelemetry defaults() {
            return new EdgeAudioTelemetry(18.5, -52.0, -24.0, 14.2, 3200L, 110, true, 0, 0L, 6.5, false, 0L, 12L);
        }
    }

    public record VoiceParseRequest(
            String workOrderHint,
            @Size(max = 5000, message = "Transcript must be 5,000 characters or fewer")
            String transcript,
            String rawTranscriptBeforeBargeIn,
            String languageMode,
            String idempotencyKey,
            EdgeAudioTelemetry edgeAudioTelemetry,
            @Size(max = 14_000_000, message = "Audio payload exceeds 10MB limit")
            String audioBase64,
            String audioMimeType,
            Boolean preferLiveGemini
    ) {
    }

    public record VoiceExtractionResult(
            String workOrderId,
            String customerName,
            String skuCode,
            int skuQuantity,
            Integer quotedAmountInr,
            Integer finalAmountInr,
            boolean bargeInApplied,
            String bargeInCorrectionNote,
            boolean followUpRequested,
            String followUpDate,
            boolean needsClarification,
            String clarificationReason,
            String detectedLanguage,
            String summary,
            double confidenceScore,
            String providerMode,
            String modelName,
            int inputTokens,
            int audioTokens,
            int outputTokens,
            long geminiLatencyMs
    ) {
    }

    public record ValidationCheck(
            String code,
            String severity,
            String system,
            String message
    ) {
    }

    public record ProposedAction(
            String actionId,
            String system,
            String title,
            String description,
            String payloadPreview,
            boolean editable
    ) {
    }

    public record LatencyBreakdown(
            long edgeVadMs,
            long bargeInTurnaroundMs,
            long geminiExtractMs,
            long sopValidateMs,
            long draftTotalMs,
            Long commitExecutionMs,
            Long endToEndMs
    ) {
    }

    public record UnitEconomicsBreakdown(
            double audioSeconds,
            int inputTokens,
            int audioTokens,
            int outputTokens,
            double voiceLlmCostUsd,
            double groundingInfraCostUsd,
            double totalCostUsd,
            double totalCostInr,
            int projectedJobsPer100UsdCredits
    ) {
    }

    public record DraftActionBundle(
            String draftId,
            String idempotencyKey,
            String approvalToken,
            String status,
            Instant createdAt,
            Instant expiresAt,
            boolean idempotentReplay,
            boolean blockedFromCommit,
            String blockReason,
            int workOrderVersion,
            VoiceExtractionResult extraction,
            List<ValidationCheck> validationChecks,
            List<ProposedAction> proposedActions,
            LatencyBreakdown latency,
            UnitEconomicsBreakdown unitEconomics
    ) {
    }

    public record ApprovalDecisionRequest(
            @NotBlank(message = "approvalToken is required by the action gateway")
            String approvalToken,
            String technicianId,
            Integer editedAmountInr,
            Integer editedSkuQuantity,
            String editedFollowUpDate,
            String editedNotes
    ) {
    }

    public record RejectDecisionRequest(
            @NotBlank(message = "approvalToken is required")
            String approvalToken,
            String technicianId,
            String reason
    ) {
    }

    public record ActionExecutionReceipt(
            String receiptId,
            String draftId,
            String idempotencyKey,
            boolean idempotentReplay,
            String status,
            Instant executedAt,
            String workOrderId,
            String serviceVisitStatus,
            String skuCode,
            Integer inventoryRemaining,
            String invoiceId,
            Integer billedAmountInr,
            String calendarEventId,
            String auditId,
            LatencyBreakdown latency,
            UnitEconomicsBreakdown unitEconomics
    ) {
    }

    public record OfflineQueueItem(
            String clientQueueId,
            @NotBlank String idempotencyKey,
            VoiceParseRequest request,
            boolean autoApproveIfValid,
            String technicianId
    ) {
    }

    public record OfflineBatchSyncRequest(
            List<OfflineQueueItem> items
    ) {
    }

    public record OfflineSyncItemResult(
            String clientQueueId,
            String idempotencyKey,
            boolean idempotentReplay,
            String status,
            DraftActionBundle draft,
            ActionExecutionReceipt receipt,
            String message
    ) {
    }

    public record OfflineBatchSyncResponse(
            int totalReceived,
            int newlyProcessed,
            int deduplicatedReplays,
            long batchSyncLatencyMs,
            List<OfflineSyncItemResult> results
    ) {
    }

    public record TelemetrySummaryResponse(
            int totalDraftsProcessed,
            int totalJobsCommitted,
            int totalOfflineSynced,
            int totalIdempotentReplaysPrevented,
            int totalBargeInsHandled,
            double avgEdgeVadMs,
            double avgBargeInTurnaroundMs,
            double avgGeminiExtractMs,
            double avgSopValidateMs,
            double p50DraftLatencyMs,
            double p95DraftLatencyMs,
            double avgCommitLatencyMs,
            double avgEndToEndClosureMs,
            double avgSnrGainDb,
            double avgCostPerJobUsd,
            double avgCostPerJobInr,
            double projected90sLiveJobCostUsd,
            double projected90sLiveJobCostInr,
            int jobsPer100UsdCredits,
            boolean serverGeminiKeyConfigured,
            String activeGeminiModel,
            String activeGeminiLiveModel
    ) {
    }

    public record BenchmarkRunResponse(
            String runId,
            int scenariosExecuted,
            long totalWallClockMs,
            List<String> scenarioSummaries,
            TelemetrySummaryResponse telemetry
    ) {
    }
}
