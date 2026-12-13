package com.SpringAI.SpringAILLM.Controller;

import com.SpringAI.SpringAILLM.config.GatewayApiException;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.ActionExecutionReceipt;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.ApprovalDecisionRequest;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.BenchmarkRunResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.DraftActionBundle;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.OfflineBatchSyncRequest;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.OfflineBatchSyncResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.RejectDecisionRequest;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.TelemetrySummaryResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.VoiceParseRequest;
import com.SpringAI.SpringAILLM.service.ActionGatewayService;
import com.SpringAI.SpringAILLM.service.FieldErpSandboxService;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST Action Gateway for KaryaVoice AI.
 * Separates unprivileged voice draft extraction from approval-gated,
 * idempotent multi-system ERP commits.
 */
@RestController
@RequestMapping("/api/gateway")
@CrossOrigin("*")
public class GatewayController {

    private final ActionGatewayService gatewayService;
    private final FieldErpSandboxService erpSandbox;

    public GatewayController(ActionGatewayService gatewayService, FieldErpSandboxService erpSandbox) {
        this.gatewayService = gatewayService;
        this.erpSandbox = erpSandbox;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        TelemetrySummaryResponse telemetry = gatewayService.getTelemetrySummary();
        return ResponseEntity.ok(Map.of(
                "status", "UP",
                "service", "KaryaVoice AI Action Gateway",
                "timestamp", Instant.now().toString(),
                "serverGeminiKeyConfigured", telemetry.serverGeminiKeyConfigured(),
                "geminiModel", telemetry.activeGeminiModel(),
                "geminiLiveModel", telemetry.activeGeminiLiveModel()
        ));
    }

    @GetMapping("/sandbox")
    public ResponseEntity<Map<String, Object>> getSandboxState() {
        return ResponseEntity.ok(erpSandbox.snapshot());
    }

    @PostMapping("/sandbox/reset")
    public ResponseEntity<Map<String, Object>> resetSandbox() {
        gatewayService.resetAll();
        return ResponseEntity.ok(erpSandbox.snapshot());
    }

    @GetMapping("/drafts")
    public ResponseEntity<List<DraftActionBundle>> listDrafts() {
        return ResponseEntity.ok(gatewayService.listDrafts());
    }

    @PostMapping("/voice/parse-and-draft")
    public ResponseEntity<DraftActionBundle> parseAndDraft(
            @Valid @RequestBody VoiceParseRequest request,
            @RequestHeader(value = "X-Gemini-Api-Key", required = false) String geminiApiKey
    ) {
        return ResponseEntity.ok(gatewayService.parseAndDraft(request, geminiApiKey));
    }

    @PostMapping("/drafts/{draftId}/approve")
    public ResponseEntity<ActionExecutionReceipt> approveAndCommit(
            @PathVariable String draftId,
            @Valid @RequestBody ApprovalDecisionRequest request
    ) {
        return ResponseEntity.ok(gatewayService.approveAndCommit(draftId, request));
    }

    @PostMapping("/drafts/{draftId}/reject")
    public ResponseEntity<DraftActionBundle> rejectDraft(
            @PathVariable String draftId,
            @Valid @RequestBody RejectDecisionRequest request
    ) {
        return ResponseEntity.ok(gatewayService.rejectDraft(draftId, request));
    }

    @PostMapping("/offline/sync-batch")
    public ResponseEntity<OfflineBatchSyncResponse> syncOfflineBatch(
            @RequestBody OfflineBatchSyncRequest request,
            @RequestHeader(value = "X-Gemini-Api-Key", required = false) String geminiApiKey
    ) {
        return ResponseEntity.ok(gatewayService.syncOfflineBatch(request, geminiApiKey));
    }

    @GetMapping("/telemetry")
    public ResponseEntity<TelemetrySummaryResponse> getTelemetry() {
        return ResponseEntity.ok(gatewayService.getTelemetrySummary());
    }

    @PostMapping("/benchmark/run")
    public ResponseEntity<BenchmarkRunResponse> runBenchmark(
            @RequestHeader(value = "X-Gemini-Api-Key", required = false) String geminiApiKey
    ) {
        return ResponseEntity.ok(gatewayService.runBenchmarkSuite(geminiHeaderSafe(geminiApiKey)));
    }

    private String geminiHeaderSafe(String key) {
        return key != null ? key.trim() : null;
    }

    @ExceptionHandler(GatewayApiException.class)
    public ResponseEntity<Map<String, String>> handleGatewayApi(GatewayApiException ex) {
        return ResponseEntity.status(ex.getStatus()).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Map<String, String>> handleSecurity(SecurityException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String, String>> handleBadRequest(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
    }
}
