package com.SpringAI.SpringAILLM.config;

/**
 * Domain-specific HTTP status exception for the Action Gateway
 * (403 forbidden token, 409 conflict/version mismatch, 422 SOP block, 502/503 upstream Gemini error).
 */
public class GatewayApiException extends RuntimeException {

    private final int status;

    public GatewayApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }
}
