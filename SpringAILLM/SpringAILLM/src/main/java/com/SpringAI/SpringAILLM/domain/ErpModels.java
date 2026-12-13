package com.SpringAI.SpringAILLM.domain;

import java.time.Instant;

/**
 * Domain entities representing the grounded Field-Service ERP sandbox
 * (Service CRM, Inventory, SOP Rate Cards, Billing, Calendar, and Audit Trail).
 */
public final class ErpModels {

    private ErpModels() {
    }

    public record WorkOrder(
            String workOrderId,
            String customerName,
            String siteLocation,
            String equipmentName,
            boolean warrantyActive,
            int warrantyRateCapInr,
            int standardRateInr,
            String status,
            int version,
            String assignedTechnician,
            Instant lastUpdatedAt,
            String notes
    ) {
    }

    public record InventoryItem(
            String skuCode,
            String name,
            int standardPriceInr,
            int warrantyPriceInr,
            int stockOnHand,
            int minSafetyStock
    ) {
    }

    public record SopRule(
            String ruleId,
            String title,
            String category,
            String description,
            String enforcement
    ) {
    }

    public record BillingInvoice(
            String invoiceId,
            String workOrderId,
            String customerName,
            int amountInr,
            boolean warrantyApplied,
            String status,
            String idempotencyKey,
            Instant createdAt
    ) {
    }

    public record CalendarEvent(
            String eventId,
            String workOrderId,
            String customerName,
            String scheduledDate,
            String summary,
            String status,
            Instant createdAt
    ) {
    }

    public record AuditLogEntry(
            String auditId,
            Instant timestamp,
            String actor,
            String action,
            String targetId,
            String status,
            String idempotencyKey,
            String approvalTokenFingerprint,
            String details
    ) {
    }
}
