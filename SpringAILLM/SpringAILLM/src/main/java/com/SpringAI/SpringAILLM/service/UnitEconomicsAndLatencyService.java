package com.SpringAI.SpringAILLM.service;

import com.SpringAI.SpringAILLM.config.KaryaVoiceProperties;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.EdgeAudioTelemetry;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.LatencyBreakdown;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.TelemetrySummaryResponse;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.UnitEconomicsBreakdown;
import com.SpringAI.SpringAILLM.domain.GatewayDtos.VoiceExtractionResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;

/**
 * Computes real per-job unit economics (USD & INR) using reported Gemini input,
 * audio, and output/thinking tokens, and tracks measured stage-by-stage latencies.
 */
@Service
public class UnitEconomicsAndLatencyService {

    private final KaryaVoiceProperties properties;
    private final List<LatencyBreakdown> draftLatencies = new CopyOnWriteArrayList<>();
    private final List<LatencyBreakdown> commitLatencies = new CopyOnWriteArrayList<>();
    private final List<UnitEconomicsBreakdown> jobEconomics = new CopyOnWriteArrayList<>();
    private final List<Double> snrGainsDb = new CopyOnWriteArrayList<>();
    private final AtomicInteger offlineSyncedCount = new AtomicInteger(0);
    private final AtomicInteger idempotentReplaysPrevented = new AtomicInteger(0);
    private final AtomicInteger bargeInsHandled = new AtomicInteger(0);

    public UnitEconomicsAndLatencyService(KaryaVoiceProperties properties) {
        this.properties = properties;
    }

    public UnitEconomicsBreakdown calculateEconomics(
            VoiceExtractionResult extraction,
            EdgeAudioTelemetry telemetry
    ) {
        KaryaVoiceProperties.Economics econ = properties.getEconomics();
        double audioSeconds = (telemetry != null && telemetry.audioDurationSec() != null && telemetry.audioDurationSec() > 0)
                ? telemetry.audioDurationSec()
                : 8.0;

        int inputTokens = Math.max(0, extraction.inputTokens());
        int audioTokens = Math.max(0, extraction.audioTokens());
        int outputTokens = Math.max(0, extraction.outputTokens());

        double tokenCostUsd = (inputTokens / 1_000_000.0) * econ.getGeminiInputPerMillionUsd()
                + (outputTokens / 1_000_000.0) * econ.getGeminiOutputPerMillionUsd();
        // When live Gemini returns audioTokens inside promptTokenCount, tokenCostUsd already covers audio.
        // For text-only or demo turns, add the live-audio stream projection only if audioTokens == 0 and audioSeconds > 0.
        double audioStreamAllowanceUsd = (audioTokens > 0)
                ? 0.0
                : (audioSeconds / 60.0) * econ.getGeminiLiveAudioPerMinuteUsd();

        double voiceLlmCostUsd = round6(tokenCostUsd + audioStreamAllowanceUsd);
        double groundingInfraCostUsd = round6(econ.getInfraPerJobUsd());
        double totalCostUsd = round6(voiceLlmCostUsd + groundingInfraCostUsd);
        double totalCostInr = round4(totalCostUsd * econ.getUsdToInr());

        int jobsPer100 = totalCostUsd > 0 ? (int) Math.floor(100.0 / Math.max(totalCostUsd, 0.0001)) : 0;

        return new UnitEconomicsBreakdown(
                round2(audioSeconds),
                inputTokens,
                audioTokens,
                outputTokens,
                voiceLlmCostUsd,
                groundingInfraCostUsd,
                totalCostUsd,
                totalCostInr,
                jobsPer100
        );
    }

    public void recordDraft(
            LatencyBreakdown latency,
            UnitEconomicsBreakdown economics,
            EdgeAudioTelemetry telemetry,
            boolean bargeInApplied
    ) {
        draftLatencies.add(latency);
        jobEconomics.add(economics);
        if (telemetry != null) {
            if (telemetry.noiseSuppressedDb() != null) {
                snrGainsDb.add(telemetry.noiseSuppressedDb());
            }
            if (Boolean.TRUE.equals(telemetry.offlineQueued())) {
                offlineSyncedCount.incrementAndGet();
            }
        }
        if (bargeInApplied) {
            bargeInsHandled.incrementAndGet();
        }
    }

    public void recordCommit(LatencyBreakdown commitLatency) {
        commitLatencies.add(commitLatency);
    }

    public void recordIdempotentReplayPrevented() {
        idempotentReplaysPrevented.incrementAndGet();
    }

    public synchronized void reset() {
        draftLatencies.clear();
        commitLatencies.clear();
        jobEconomics.clear();
        snrGainsDb.clear();
        offlineSyncedCount.set(0);
        idempotentReplaysPrevented.set(0);
        bargeInsHandled.set(0);
    }

    public TelemetrySummaryResponse summarize(boolean serverGeminiKeyConfigured) {
        List<LatencyBreakdown> drafts = List.copyOf(draftLatencies);
        List<LatencyBreakdown> commits = List.copyOf(commitLatencies);
        List<UnitEconomicsBreakdown> econList = List.copyOf(jobEconomics);

        double avgEdgeVad = drafts.stream().mapToLong(LatencyBreakdown::edgeVadMs).average().orElse(0.0);
        double avgBargeIn = drafts.stream()
                .filter(l -> l.bargeInTurnaroundMs() > 0)
                .mapToLong(LatencyBreakdown::bargeInTurnaroundMs)
                .average()
                .orElse(0.0);
        double avgGemini = drafts.stream().mapToLong(LatencyBreakdown::geminiExtractMs).average().orElse(0.0);
        double avgSop = drafts.stream().mapToLong(LatencyBreakdown::sopValidateMs).average().orElse(0.0);

        List<Long> draftTotals = new ArrayList<>(drafts.stream().map(LatencyBreakdown::draftTotalMs).toList());
        Collections.sort(draftTotals);
        double p50Draft = percentile(draftTotals, 0.50);
        double p95Draft = percentile(draftTotals, 0.95);

        double avgCommit = commits.stream()
                .filter(l -> l.commitExecutionMs() != null)
                .mapToLong(LatencyBreakdown::commitExecutionMs)
                .average()
                .orElse(0.0);
        double avgEndToEnd = commits.stream()
                .filter(l -> l.endToEndMs() != null)
                .mapToLong(LatencyBreakdown::endToEndMs)
                .average()
                .orElse(0.0);

        double avgSnrGain = snrGainsDb.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double avgCostUsd = econList.stream().mapToDouble(UnitEconomicsBreakdown::totalCostUsd).average().orElse(0.0);
        double avgCostInr = econList.stream().mapToDouble(UnitEconomicsBreakdown::totalCostInr).average().orElse(0.0);

        KaryaVoiceProperties.Economics econ = properties.getEconomics();
        // Illustrative 90s job planning model: 2,880 audio tokens + 1,000 text input tokens + 400 output tokens + $0.006 infra
        double avgTokensCost = econList.stream()
                .mapToDouble(e -> (e.inputTokens() / 1_000_000.0) * econ.getGeminiInputPerMillionUsd()
                        + (e.outputTokens() / 1_000_000.0) * econ.getGeminiOutputPerMillionUsd())
                .average()
                .orElse(0.002164);
        double projected90sUsd = round6(Math.max(0.008164, (1.5 * econ.getGeminiLiveAudioPerMinuteUsd()) + avgTokensCost + econ.getInfraPerJobUsd()));
        double projected90sInr = round4(projected90sUsd * econ.getUsdToInr());
        int jobsPer100 = projected90sUsd > 0 ? (int) Math.floor(100.0 / projected90sUsd) : 0;

        return new TelemetrySummaryResponse(
                drafts.size(),
                commits.size(),
                offlineSyncedCount.get(),
                idempotentReplaysPrevented.get(),
                bargeInsHandled.get(),
                round2(avgEdgeVad),
                round2(avgBargeIn),
                round2(avgGemini),
                round2(avgSop),
                round2(p50Draft),
                round2(p95Draft),
                round2(avgCommit),
                round2(avgEndToEnd),
                round2(avgSnrGain),
                round6(avgCostUsd),
                round4(avgCostInr),
                projected90sUsd,
                projected90sInr,
                jobsPer100,
                serverGeminiKeyConfigured,
                properties.getGemini().getModel(),
                properties.getGemini().getLiveModel()
        );
    }

    private double percentile(List<Long> sorted, double pct) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        int idx = (int) Math.ceil(pct * sorted.size()) - 1;
        idx = Math.max(0, Math.min(idx, sorted.size() - 1));
        return sorted.get(idx);
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private double round6(double v) {
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }
}
