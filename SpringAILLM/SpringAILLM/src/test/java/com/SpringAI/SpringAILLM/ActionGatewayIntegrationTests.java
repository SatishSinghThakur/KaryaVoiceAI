package com.SpringAI.SpringAILLM;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.SpringAI.SpringAILLM.config.GatewayApiException;
import com.SpringAI.SpringAILLM.config.KaryaVoiceProperties;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.VoiceParseRequest;
import com.SpringAI.SpringAILLM.service.FieldErpSandboxService;
import com.SpringAI.SpringAILLM.service.GeminiVoiceExtractionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {"karyavoice.gemini.api-key="})
@AutoConfigureMockMvc
class ActionGatewayIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FieldErpSandboxService erpSandbox;

    @BeforeEach
    void resetGateway() throws Exception {
        mockMvc.perform(post("/api/gateway/sandbox/reset"))
                .andExpect(status().isOk());
    }

    @Test
    void healthEndpointReportsUpWithSecurityHeaders() throws Exception {
        mockMvc.perform(get("/api/gateway/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status", is("UP")))
                .andExpect(jsonPath("$.service", containsString("KaryaVoice")));
    }

    @Test
    void bargeInHinglishFlowEnforcesApprovalTokenAndCommitsFourSystems() throws Exception {
        String parseBody = """
                {
                  "workOrderHint": "WO-2048",
                  "transcript": "Sharma Agro pump repair complete. Seal #402 replaced. Charge ₹1,450—wait, ₹1,200 warranty rate. Kal follow-up.",
                  "rawTranscriptBeforeBargeIn": "Sharma Agro pump repair complete. Seal #402 replaced. Charge ₹1,450",
                  "languageMode": "en-IN",
                  "idempotencyKey": "TEST-WO2048-BARGEIN",
                  "edgeAudioTelemetry": {
                    "snrDb": 20.5,
                    "noiseFloorDb": -52.0,
                    "speechEnergyDb": -22.0,
                    "noiseSuppressedDb": 17.2,
                    "vadSpeechMs": 3500,
                    "highPassCutoffHz": 110,
                    "noiseFilterEnabled": true,
                    "bargeInCount": 1,
                    "bargeInTurnaroundMs": 34,
                    "audioDurationSec": 8.4,
                    "offlineQueued": false,
                    "queueAgeMs": 0,
                    "edgeProcessingMs": 11
                  },
                  "preferLiveGemini": false
                }
                """;

        MvcResult parseRes = mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(parseBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("AWAITING_APPROVAL")))
                .andExpect(jsonPath("$.blockedFromCommit", is(false)))
                .andExpect(jsonPath("$.extraction.workOrderId", is("WO-2048")))
                .andExpect(jsonPath("$.extraction.skuCode", is("SKU-402")))
                .andExpect(jsonPath("$.extraction.quotedAmountInr", is(1450)))
                .andExpect(jsonPath("$.extraction.finalAmountInr", is(1200)))
                .andExpect(jsonPath("$.extraction.bargeInApplied", is(true)))
                .andExpect(jsonPath("$.extraction.followUpRequested", is(true)))
                .andReturn();

        JsonNode draftJson = objectMapper.readTree(parseRes.getResponse().getContentAsString());
        String draftId = draftJson.get("draftId").asText();
        String approvalToken = draftJson.get("approvalToken").asText();

        mockMvc.perform(post("/api/gateway/drafts/" + draftId + "/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalToken\":\"TAMPERED-TOKEN\",\"technicianId\":\"Tech-07\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/gateway/drafts/" + draftId + "/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalToken\":\"" + approvalToken + "\",\"technicianId\":\"Rajesh Kumar\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("EXECUTED")))
                .andExpect(jsonPath("$.workOrderId", is("WO-2048")))
                .andExpect(jsonPath("$.serviceVisitStatus", is("COMPLETED")))
                .andExpect(jsonPath("$.skuCode", is("SKU-402")))
                .andExpect(jsonPath("$.inventoryRemaining", is(13)))
                .andExpect(jsonPath("$.billedAmountInr", is(1200)))
                .andExpect(jsonPath("$.calendarEventId").isNotEmpty())
                .andExpect(jsonPath("$.auditId").isNotEmpty());
    }

    @Test
    void sopGuardrailsBlockWarrantyViolationInsufficientStockAndAmbiguousSpeech() throws Exception {
        MvcResult warrantyBlocked = mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2048",
                                  "transcript": "Sharma Agro seal #402 replaced. Charge ₹1,450.",
                                  "idempotencyKey": "TEST-WARRANTY-BLOCK",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("BLOCKED_BY_SOP")))
                .andExpect(jsonPath("$.blockedFromCommit", is(true)))
                .andReturn();

        JsonNode blockedJson = objectMapper.readTree(warrantyBlocked.getResponse().getContentAsString());
        String draftId = blockedJson.get("draftId").asText();
        String token = blockedJson.get("approvalToken").asText();

        mockMvc.perform(post("/api/gateway/drafts/" + draftId + "/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalToken\":\"" + token + "\",\"editedAmountInr\":1200}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.billedAmountInr", is(1200)));

        mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2051",
                                  "transcript": "Patel Krishi coil #512 3 units lagaya, bill ₹2,650.",
                                  "idempotencyKey": "TEST-STOCK-BLOCK",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("BLOCKED_BY_SOP")))
                .andExpect(jsonPath("$.blockedFromCommit", is(true)));

        // Ambiguous utterance never guesses defaults
        mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2048",
                                  "transcript": "maybe seal 402 unclear amount",
                                  "idempotencyKey": "TEST-AMBIGUOUS",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("BLOCKED_BY_SOP")))
                .andExpect(jsonPath("$.extraction.needsClarification", is(true)));
    }

    @Test
    void offlineBatchSyncDeduplicatesRetriesAndRejectsPayloadMismatch() throws Exception {
        String batchPayload = """
                {
                  "items": [
                    {
                      "clientQueueId": "Q-1",
                      "idempotencyKey": "OFFLINE-SYNC-WO2050",
                      "autoApproveIfValid": true,
                      "technicianId": "Tech-07",
                      "request": {
                        "workOrderHint": "WO-2050",
                        "transcript": "GreenField solar impeller #305 replaced. Charge ₹1,800 warranty. Parso follow-up.",
                        "preferLiveGemini": false
                      }
                    },
                    {
                      "clientQueueId": "Q-1-RETRY",
                      "idempotencyKey": "OFFLINE-SYNC-WO2050",
                      "autoApproveIfValid": true,
                      "technicianId": "Tech-07",
                      "request": {
                        "workOrderHint": "WO-2050",
                        "transcript": "GreenField solar impeller #305 replaced. Charge ₹1,800 warranty. Parso follow-up.",
                        "preferLiveGemini": false
                      }
                    }
                  ]
                }
                """;

        mockMvc.perform(post("/api/gateway/offline/sync-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalReceived", is(2)))
                .andExpect(jsonPath("$.newlyProcessed", is(1)))
                .andExpect(jsonPath("$.deduplicatedReplays", is(1)));

        mockMvc.perform(get("/api/gateway/sandbox"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.invoices.length()", is(1)));

        // Reusing same idempotencyKey with different content must return 409 Conflict
        mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2050",
                                  "transcript": "Different report content for same key ₹1,500",
                                  "idempotencyKey": "OFFLINE-SYNC-WO2050",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isConflict());
    }

    @Test
    void liveModeFailsClosedAndVersionOrStockChangeBlocksCommit() throws Exception {
        // Live mode without key must fail closed with 503
        mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2048",
                                  "transcript": "One seal #402 ₹1,200",
                                  "idempotencyKey": "TEST-NO-KEY",
                                  "preferLiveGemini": true
                                }
                                """))
                .andExpect(status().isServiceUnavailable());

        // Demo mode rejects raw audio instead of faking transcription
        mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2048",
                                  "transcript": "",
                                  "audioBase64": "UklGRg==",
                                  "audioMimeType": "audio/wav",
                                  "idempotencyKey": "TEST-DEMO-AUDIO",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isUnprocessableEntity());

        // Draft created, then work order version bumped externally -> commit fails with 409
        MvcResult draftRes = mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2049",
                                  "transcript": "Kisan Dairy capacitor #108 replaced. Charge ₹950.",
                                  "idempotencyKey": "TEST-VERSION-CONFLICT",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode draftJson = objectMapper.readTree(draftRes.getResponse().getContentAsString());
        erpSandbox.bumpWorkOrderVersion("WO-2049");

        mockMvc.perform(post("/api/gateway/drafts/" + draftJson.get("draftId").asText() + "/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalToken\":\"" + draftJson.get("approvalToken").asText() + "\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void geminiExtractorSendsHeaderKeyAndParsesAudioAndThoughtsTokens() throws Exception {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<String> capturedKeyHeader = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            var proposal = Map.ofEntries(
                    Map.entry("workOrderId", "WO-2048"),
                    Map.entry("customerName", "Sharma Agro Farms"),
                    Map.entry("skuCode", "SKU-402"),
                    Map.entry("skuQuantity", 1),
                    Map.entry("quotedAmountInr", 1450),
                    Map.entry("finalAmountInr", 1200),
                    Map.entry("bargeInApplied", true),
                    Map.entry("bargeInCorrectionNote", "Corrected 1450 to 1200"),
                    Map.entry("followUpRequested", false),
                    Map.entry("followUpDate", ""),
                    Map.entry("needsClarification", false),
                    Map.entry("clarificationReason", ""),
                    Map.entry("detectedLanguage", "Hinglish"),
                    Map.entry("summary", "Seal 402 replaced"),
                    Map.entry("confidenceScore", 0.97)
            );
            String geminiJson = objectMapper.writeValueAsString(Map.of(
                    "candidates", List.of(Map.of(
                            "content", Map.of("parts", List.of(Map.of("text", objectMapper.writeValueAsString(proposal))))
                    )),
                    "usageMetadata", Map.of(
                            "promptTokenCount", 706,
                            "candidatesTokenCount", 120,
                            "thoughtsTokenCount", 45,
                            "promptTokensDetails", List.of(Map.of("modality", "AUDIO", "tokenCount", 492))
                    )
            ));

            server.createContext("/v1beta/models/gemini-3.5-flash-lite:generateContent", ex -> {
                capturedKeyHeader.set(ex.getRequestHeaders().getFirst("x-goog-api-key"));
                capturedBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] out = geminiJson.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, out.length);
                ex.getResponseBody().write(out);
                ex.close();
            });
            server.start();

            KaryaVoiceProperties props = new KaryaVoiceProperties();
            props.getGemini().setModel("gemini-3.5-flash-lite");
            props.getGemini().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta");
            GeminiVoiceExtractionService service = new GeminiVoiceExtractionService(props, erpSandbox, objectMapper);

            byte[] wav = new byte[44];
            System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, wav, 0, 4);
            var res = service.extract(new VoiceParseRequest(
                    "WO-2048",
                    "",
                    null,
                    "en-IN",
                    "TEST-WAV",
                    null,
                    Base64.getEncoder().encodeToString(wav),
                    "audio/wav",
                    true
            ), "secret-header-key");

            assertEquals("secret-header-key", capturedKeyHeader.get());
            assertEquals("GEMINI_API_LIVE", res.providerMode());
            assertEquals(706, res.inputTokens());
            assertEquals(492, res.audioTokens());
            assertEquals(165, res.outputTokens());
            JsonNode sent = objectMapper.readTree(capturedBody.get());
            assertEquals("audio/wav", sent.at("/contents/0/parts/1/inlineData/mimeType").asText());
            assertTrue(sent.at("/generationConfig/responseSchema/required").size() >= 10);

            // Invalid WAV fails with 400
            GatewayApiException badWav = assertThrows(GatewayApiException.class, () -> service.extract(
                    new VoiceParseRequest("WO-2048", "", null, "en-IN", "BAD", null, "AAAA", "audio/wav", true),
                    "secret-header-key"
            ));
            assertEquals(400, badWav.getStatus());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void supportsGlobalWorldLanguagesAndMultilingualBargeIn() throws Exception {
        mockMvc.perform(post("/api/gateway/voice/parse-and-draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "workOrderHint": "WO-2048",
                                  "transcript": "Reparación completa de Sharma Agro WO-2048. Sello #402 cambiado. Cobrar 1450—espera, precio 1200 garantía. Visita mañana.",
                                  "languageMode": "es-ES",
                                  "idempotencyKey": "TEST-GLOBAL-ES-01",
                                  "preferLiveGemini": false
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("AWAITING_APPROVAL")))
                .andExpect(jsonPath("$.extraction.detectedLanguage", is("Spanish")))
                .andExpect(jsonPath("$.extraction.skuCode", is("SKU-402")))
                .andExpect(jsonPath("$.extraction.finalAmountInr", is(1200)))
                .andExpect(jsonPath("$.extraction.bargeInApplied", is(true)))
                .andExpect(jsonPath("$.extraction.followUpRequested", is(true)));
    }

    @Test
    void benchmarkSuiteMeasuresLatencyAndUnitEconomics() throws Exception {
        mockMvc.perform(post("/api/gateway/benchmark/run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scenariosExecuted", is(5)))
                .andExpect(jsonPath("$.telemetry.totalDraftsProcessed", is(4)))
                .andExpect(jsonPath("$.telemetry.totalJobsCommitted", is(3)))
                .andExpect(jsonPath("$.telemetry.totalOfflineSynced", is(1)))
                .andExpect(jsonPath("$.telemetry.totalIdempotentReplaysPrevented", is(1)))
                .andExpect(jsonPath("$.telemetry.jobsPer100UsdCredits", greaterThan(1000)));
    }
}
