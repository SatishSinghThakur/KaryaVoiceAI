package com.SpringAI.SpringAILLM.service;

import com.SpringAI.SpringAILLM.domain.ErpModels.AuditLogEntry;
import com.SpringAI.SpringAILLM.domain.ErpModels.BillingInvoice;
import com.SpringAI.SpringAILLM.domain.ErpModels.CalendarEvent;
import com.SpringAI.SpringAILLM.domain.ErpModels.InventoryItem;
import com.SpringAI.SpringAILLM.domain.ErpModels.SopRule;
import com.SpringAI.SpringAILLM.domain.ErpModels.WorkOrder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;

/**
 * Thread-safe Field-Service ERP Sandbox representing CRM Work Orders (with optimistic version),
 * Inventory SKUs, SOP Rate Cards, Billing Invoices, Calendar Follow-Ups, and an append-only Audit Trail.
 */
@Service
public class FieldErpSandboxService {

    private final Map<String, WorkOrder> workOrders = new ConcurrentHashMap<>();
    private final Map<String, InventoryItem> inventory = new ConcurrentHashMap<>();
    private final List<SopRule> sopRules = new CopyOnWriteArrayList<>();
    private final List<BillingInvoice> invoices = new CopyOnWriteArrayList<>();
    private final List<CalendarEvent> calendarEvents = new CopyOnWriteArrayList<>();
    private final List<AuditLogEntry> auditLog = new CopyOnWriteArrayList<>();
    private final AtomicInteger sequenceCounter = new AtomicInteger(100);

    public FieldErpSandboxService() {
        resetSandbox();
    }

    public synchronized void resetSandbox() {
        workOrders.clear();
        inventory.clear();
        sopRules.clear();
        invoices.clear();
        calendarEvents.clear();
        auditLog.clear();
        sequenceCounter.set(100);

        Instant now = Instant.now();

        workOrders.put("WO-2048", new WorkOrder(
                "WO-2048",
                "Sharma Agro Farms",
                "Karnal Sector 4, Haryana",
                "5HP Kirloskar Submersible Pump",
                true,
                1200,
                1450,
                "OPEN",
                0,
                "Rajesh Kumar (Tech-07)",
                now,
                "Active 12-month warranty. Standard seal replacement capped at ₹1,200."
        ));
        workOrders.put("WO-2049", new WorkOrder(
                "WO-2049",
                "Kisan Dairy Cooperative",
                "Meerut Rural Block B",
                "3HP Borewell Motor Starter",
                false,
                850,
                950,
                "OPEN",
                0,
                "Rajesh Kumar (Tech-07)",
                now,
                "Out-of-warranty job. Standard capacitor & starter inspection."
        ));
        workOrders.put("WO-2050", new WorkOrder(
                "WO-2050",
                "GreenField Solar Cold Storage",
                "Sonipat Industrial Estate",
                "10kVA Solar Hybrid Inverter",
                true,
                1800,
                2400,
                "OPEN",
                0,
                "Rajesh Kumar (Tech-07)",
                now,
                "Warranty covers brass impeller / thermal relay assembly."
        ));
        workOrders.put("WO-2051", new WorkOrder(
                "WO-2051",
                "Patel Krishi Kendra",
                "Anand Agro Zone, Gujarat",
                "7.5HP Monoblock Irrigation Pump",
                false,
                2100,
                2650,
                "OPEN",
                0,
                "Rajesh Kumar (Tech-07)",
                now,
                "Heavy vibration reported; check copper winding coil stock."
        ));

        inventory.put("SKU-402", new InventoryItem("SKU-402", "Mechanical Seal #402 (Heavy Duty)", 1450, 1200, 14, 3));
        inventory.put("SKU-108", new InventoryItem("SKU-108", "Start Capacitor 50uF", 950, 850, 9, 2));
        inventory.put("SKU-305", new InventoryItem("SKU-305", "Brass Impeller Kit #305", 2400, 1800, 5, 2));
        inventory.put("SKU-512", new InventoryItem("SKU-512", "Copper Winding Coil 7.5HP", 2650, 2100, 1, 2));

        sopRules.add(new SopRule(
                "SOP-WARRANTY-01",
                "Warranty Rate Cap Enforcement",
                "BILLING",
                "Active-warranty work orders must bill at or below warrantyRateCapInr (e.g., ₹1,200 for SKU-402 on WO-2048).",
                "HARD_BLOCK"
        ));
        sopRules.add(new SopRule(
                "SOP-STOCK-02",
                "Real-Time Van Stock Check",
                "INVENTORY",
                "Cannot commit part usage when requested quantity exceeds van stockOnHand (re-verified at commit).",
                "HARD_BLOCK"
        ));
        sopRules.add(new SopRule(
                "SOP-APPROVAL-03",
                "Human Approval Gate & Zero Direct Model-to-DB Writes",
                "SECURITY",
                "LLM outputs only unprivileged drafts. Commit requires a valid single-use HMAC approvalToken and matching job version.",
                "HARD_BLOCK"
        ));
        sopRules.add(new SopRule(
                "SOP-IDEMPOTENCY-04",
                "Offline Store-and-Forward Deduplication",
                "RESILIENCE",
                "Every offline-queued or retried report carries an idempotencyKey + payload hash to prevent duplicate billing or key collisions.",
                "AUTO_APPLY"
        ));

        auditLog.add(new AuditLogEntry(
                "AUD-0001",
                now,
                "SYSTEM",
                "SANDBOX_INITIALIZED",
                "ERP-SANDBOX",
                "READY",
                "INIT",
                "N/A",
                "Seeded 4 Work Orders, 4 Inventory SKUs, and 4 Enterprise SOP Guardrails."
        ));
    }

    public Optional<WorkOrder> findWorkOrder(String workOrderId) {
        if (workOrderId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(workOrders.get(workOrderId.trim().toUpperCase()));
    }

    public Optional<WorkOrder> findWorkOrderByCustomerHint(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String lower = text.toLowerCase();
        for (WorkOrder wo : workOrders.values()) {
            if (lower.contains(wo.workOrderId().toLowerCase())) {
                return Optional.of(wo);
            }
            String firstToken = wo.customerName().split("\\s+")[0].toLowerCase();
            if (lower.contains(firstToken) || lower.contains(wo.customerName().toLowerCase())) {
                return Optional.of(wo);
            }
        }
        return Optional.empty();
    }

    public Optional<InventoryItem> findInventoryItem(String skuCode) {
        if (skuCode == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(inventory.get(skuCode.trim().toUpperCase()));
    }

    public synchronized WorkOrder completeWorkOrder(String workOrderId, int expectedVersion, String technician, String notes) {
        WorkOrder existing = workOrders.get(workOrderId);
        if (existing == null) {
            throw new IllegalArgumentException("Unknown work order: " + workOrderId);
        }
        if (existing.version() != expectedVersion) {
            throw new IllegalStateException("Work order " + workOrderId + " changed since draft preview (expected v"
                    + expectedVersion + ", actual v" + existing.version() + "). Refresh draft.");
        }
        WorkOrder updated = new WorkOrder(
                existing.workOrderId(),
                existing.customerName(),
                existing.siteLocation(),
                existing.equipmentName(),
                existing.warrantyActive(),
                existing.warrantyRateCapInr(),
                existing.standardRateInr(),
                "COMPLETED",
                existing.version() + 1,
                technician != null && !technician.isBlank() ? technician : existing.assignedTechnician(),
                Instant.now(),
                notes != null && !notes.isBlank() ? notes : existing.notes()
        );
        workOrders.put(workOrderId, updated);
        return updated;
    }

    public synchronized WorkOrder bumpWorkOrderVersion(String workOrderId) {
        WorkOrder existing = workOrders.get(workOrderId);
        if (existing == null) {
            throw new IllegalArgumentException("Unknown work order: " + workOrderId);
        }
        WorkOrder updated = new WorkOrder(
                existing.workOrderId(),
                existing.customerName(),
                existing.siteLocation(),
                existing.equipmentName(),
                existing.warrantyActive(),
                existing.warrantyRateCapInr(),
                existing.standardRateInr(),
                existing.status(),
                existing.version() + 1,
                existing.assignedTechnician(),
                Instant.now(),
                existing.notes()
        );
        workOrders.put(workOrderId, updated);
        return updated;
    }

    public synchronized InventoryItem deductStock(String skuCode, int quantity) {
        InventoryItem item = inventory.get(skuCode);
        if (item == null) {
            throw new IllegalArgumentException("Unknown SKU: " + skuCode);
        }
        if (quantity > item.stockOnHand()) {
            throw new IllegalStateException("Insufficient stock for " + skuCode + ": requested " + quantity + ", available " + item.stockOnHand());
        }
        InventoryItem updated = new InventoryItem(
                item.skuCode(),
                item.name(),
                item.standardPriceInr(),
                item.warrantyPriceInr(),
                item.stockOnHand() - quantity,
                item.minSafetyStock()
        );
        inventory.put(skuCode, updated);
        return updated;
    }

    public synchronized InventoryItem setStockForTest(String skuCode, int newStock) {
        InventoryItem item = inventory.get(skuCode);
        if (item == null) {
            throw new IllegalArgumentException("Unknown SKU: " + skuCode);
        }
        InventoryItem updated = new InventoryItem(
                item.skuCode(),
                item.name(),
                item.standardPriceInr(),
                item.warrantyPriceInr(),
                newStock,
                item.minSafetyStock()
        );
        inventory.put(skuCode, updated);
        return updated;
    }

    public synchronized BillingInvoice createInvoice(
            String workOrderId,
            String customerName,
            int amountInr,
            boolean warrantyApplied,
            String idempotencyKey
    ) {
        String invoiceId = "INV-" + sequenceCounter.incrementAndGet();
        BillingInvoice invoice = new BillingInvoice(
                invoiceId,
                workOrderId,
                customerName,
                amountInr,
                warrantyApplied,
                "ISSUED",
                idempotencyKey,
                Instant.now()
        );
        invoices.add(0, invoice);
        return invoice;
    }

    public synchronized CalendarEvent createCalendarEvent(
            String workOrderId,
            String customerName,
            String scheduledDate,
            String summary
    ) {
        String eventId = "CAL-" + sequenceCounter.incrementAndGet();
        CalendarEvent event = new CalendarEvent(
                eventId,
                workOrderId,
                customerName,
                scheduledDate,
                summary,
                "SCHEDULED",
                Instant.now()
        );
        calendarEvents.add(0, event);
        return event;
    }

    public synchronized AuditLogEntry appendAudit(
            String actor,
            String action,
            String targetId,
            String status,
            String idempotencyKey,
            String approvalTokenFingerprint,
            String details
    ) {
        String auditId = "AUD-" + String.format("%04d", auditLog.size() + 1);
        AuditLogEntry entry = new AuditLogEntry(
                auditId,
                Instant.now(),
                actor,
                action,
                targetId,
                status,
                idempotencyKey,
                approvalTokenFingerprint,
                details
        );
        auditLog.add(0, entry);
        return entry;
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<WorkOrder> sortedOrders = new ArrayList<>(workOrders.values());
        sortedOrders.sort(Comparator.comparing(WorkOrder::workOrderId));

        List<InventoryItem> sortedInventory = new ArrayList<>(inventory.values());
        sortedInventory.sort(Comparator.comparing(InventoryItem::skuCode));

        result.put("workOrders", sortedOrders);
        result.put("inventory", sortedInventory);
        result.put("sopRules", List.copyOf(sopRules));
        result.put("invoices", List.copyOf(invoices));
        result.put("calendarEvents", List.copyOf(calendarEvents));
        result.put("auditLog", List.copyOf(auditLog));
        return result;
    }
}
