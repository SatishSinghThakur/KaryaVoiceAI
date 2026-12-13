package com.SpringAI.SpringAILLM.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration for Google Gemini integration, approval-gate token security,
 * and per-job unit-economics cost calculation.
 */
@ConfigurationProperties(prefix = "karyavoice")
public class KaryaVoiceProperties {

    private Gemini gemini = new Gemini();
    private Gateway gateway = new Gateway();
    private Economics economics = new Economics();

    public Gemini getGemini() {
        return gemini;
    }

    public void setGemini(Gemini gemini) {
        this.gemini = gemini;
    }

    public Gateway getGateway() {
        return gateway;
    }

    public void setGateway(Gateway gateway) {
        this.gateway = gateway;
    }

    public Economics getEconomics() {
        return economics;
    }

    public void setEconomics(Economics economics) {
        this.economics = economics;
    }

    public static class Gemini {
        private String apiKey = "";
        private String model = "gemini-3.5-flash-lite";
        private String liveModel = "gemini-3.5-flash";
        private String baseUrl = "https://generativelanguage.googleapis.com/v1beta";

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public String getLiveModel() {
            return liveModel;
        }

        public void setLiveModel(String liveModel) {
            this.liveModel = liveModel;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }
    }

    public static class Gateway {
        private String approvalSecret = "karyavoice-dev-approval-gate-secret-2026";
        private long tokenTtlSeconds = 900;

        public String getApprovalSecret() {
            return approvalSecret;
        }

        public void setApprovalSecret(String approvalSecret) {
            this.approvalSecret = approvalSecret;
        }

        public long getTokenTtlSeconds() {
            return tokenTtlSeconds;
        }

        public void setTokenTtlSeconds(long tokenTtlSeconds) {
            this.tokenTtlSeconds = tokenTtlSeconds;
        }
    }

    public static class Economics {
        private double usdToInr = 84.50;
        private double geminiInputPerMillionUsd = 0.30;
        private double geminiOutputPerMillionUsd = 2.50;
        private double geminiLiveAudioPerMinuteUsd = 0.012;
        private double infraPerJobUsd = 0.006;

        public double getUsdToInr() {
            return usdToInr;
        }

        public void setUsdToInr(double usdToInr) {
            this.usdToInr = usdToInr;
        }

        public double getGeminiInputPerMillionUsd() {
            return geminiInputPerMillionUsd;
        }

        public void setGeminiInputPerMillionUsd(double geminiInputPerMillionUsd) {
            this.geminiInputPerMillionUsd = geminiInputPerMillionUsd;
        }

        public double getGeminiOutputPerMillionUsd() {
            return geminiOutputPerMillionUsd;
        }

        public void setGeminiOutputPerMillionUsd(double geminiOutputPerMillionUsd) {
            this.geminiOutputPerMillionUsd = geminiOutputPerMillionUsd;
        }

        public double getGeminiLiveAudioPerMinuteUsd() {
            return geminiLiveAudioPerMinuteUsd;
        }

        public void setGeminiLiveAudioPerMinuteUsd(double geminiLiveAudioPerMinuteUsd) {
            this.geminiLiveAudioPerMinuteUsd = geminiLiveAudioPerMinuteUsd;
        }

        public double getInfraPerJobUsd() {
            return infraPerJobUsd;
        }

        public void setInfraPerJobUsd(double infraPerJobUsd) {
            this.infraPerJobUsd = infraPerJobUsd;
        }
    }
}
