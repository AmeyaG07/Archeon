package com.webui.backend.service;

import com.webui.backend.model.AuditEventEntity;
import com.webui.backend.model.AutomationSettingsEntity;
import com.webui.backend.model.BillApprovalEntity;
import com.webui.backend.model.ClientEntity;
import com.webui.backend.model.OperationalProjectEntity;
import com.webui.backend.model.StudioProfileEntity;
import com.webui.backend.model.UserEntity;
import com.webui.backend.repository.AuditEventRepository;
import com.webui.backend.repository.BillApprovalRepository;
import com.webui.backend.repository.ClientRepository;
import com.webui.backend.repository.StudioProfileRepository;
import com.webui.backend.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Slf4j
@Service
public class WhatsAppAutomationService {

    @Autowired
    private BillApprovalRepository billRepository;

    @Autowired
    private ClientRepository clientRepository;

    @Autowired(required = false)
    private com.webui.backend.repository.AutomationSettingsRepository automationSettingsRepository;

    @Autowired(required = false)
    private WhatsAppNotificationService whatsAppNotificationService;

    @Autowired(required = false)
    private AuditEventRepository auditEventRepository;

    @Autowired(required = false)
    private StudioProfileRepository studioProfileRepository;

    @Autowired(required = false)
    private UserRepository userRepository;

    @Autowired(required = false)
    private NotificationService notificationService;

    @Value("${app.portal.base-url:http://localhost:3000}")
    private String portalBaseUrl;

    // Trigger 1 — New Bill Notification
    public void sendNewBillAlert(ClientEntity client, String vendorName, BigDecimal amount, String billPhotoUrl) {
        String senderNumber = "+91 9876543210";
        String senderName = "MB's ArcheOn Design Studio (Ar. Mandar Bhalekar)";
        if (automationSettingsRepository != null) {
            var opt = automationSettingsRepository.findFirstByOrderByIdAsc();
            if (opt.isPresent()) {
                senderNumber = opt.get().getWhatsappSenderNumber();
                senderName = opt.get().getWhatsappSenderName();
            }
        }
        log.info("[WhatsApp Notification - Trigger 1] From {} ({}) to Client {} ({}) for ₹{} from vendor {}. Photo URL: {}",
                senderName, senderNumber, client.getFullName(), client.getPhone(), amount, vendorName, billPhotoUrl);
        // Note: Strict constraint per Section 4.2: NO in-WhatsApp payment prompting or gateway flows.
        // Pure record-keeping notification.
    }

    public record AdminBillWhatsAppAlert(
            String architectName,
            String adminPhone,
            String message,
            String whatsappLink
    ) {}

    public AdminBillWhatsAppAlert sendVendorBillAlertToAdmin(
            BillApprovalEntity bill,
            ClientEntity client,
            OperationalProjectEntity project,
            String vendorName
    ) {
        String architectName = "Ar. Mandar Bhalekar";
        String rawPhone = "+91 9834653481";

        if (studioProfileRepository != null) {
            StudioProfileEntity profile = studioProfileRepository.findAll().stream().findFirst().orElse(null);
            if (profile != null) {
                if (profile.getPrincipalName() != null && !profile.getPrincipalName().isBlank()) {
                    architectName = profile.getPrincipalName().trim();
                }
                if (profile.getPhone() != null && !profile.getPhone().isBlank()) {
                    rawPhone = profile.getPhone().trim();
                }
            }
        }

        if (userRepository != null && (rawPhone == null || rawPhone.isBlank())) {
            for (UserEntity admin : userRepository.findByRole("ROLE_ADMIN")) {
                if (admin.isEnabled() && admin.getPhone() != null && !admin.getPhone().isBlank()) {
                    rawPhone = admin.getPhone().trim();
                    break;
                }
            }
        }

        String normalizedPhone = rawPhone.replaceAll("[^0-9+]", "");
        if (!normalizedPhone.startsWith("+") && normalizedPhone.length() == 10) {
            normalizedPhone = "+91" + normalizedPhone;
        }
        if (normalizedPhone.isBlank()) {
            normalizedPhone = "+919834653481";
        }

        String clientName = client != null && client.getFullName() != null ? client.getFullName() : "Client";
        String projectName = project != null && project.getName() != null ? project.getName() : "Studio Project";
        String safeVendor = vendorName != null && !vendorName.isBlank() ? vendorName : "Vendor";
        String billRef = bill.getInvoiceNumber() != null && !bill.getInvoiceNumber().isBlank()
                ? bill.getInvoiceNumber()
                : bill.getBillId();
        String trade = bill.getTradeCategory() != null ? bill.getTradeCategory() : "Contractor";
        BigDecimal amount = bill.getAmount() != null ? bill.getAmount() : BigDecimal.ZERO;
        String cleanBaseUrl = portalBaseUrl != null ? portalBaseUrl.replaceAll("/+$", "") : "http://localhost:3000";
        String adminInvoicesUrl = cleanBaseUrl + "/admin/invoices";

        String message = String.format(
                "Studio ArcheOn · New Vendor Bill Submitted\n\nNamaste %s,\nVendor %s has added a bill for client %s (%s).\n\nBill Ref: %s\nTrade: %s\nAmount: ₹%,.2f\n\nReview in Admin Portal: %s",
                architectName,
                safeVendor,
                clientName,
                projectName,
                billRef,
                trade,
                amount,
                adminInvoicesUrl
        );

        String waLink = "https://wa.me/" + normalizedPhone.replace("+", "")
                + "?text=" + URLEncoder.encode(message, StandardCharsets.UTF_8);

        if (whatsAppNotificationService != null) {
            whatsAppNotificationService.sendBillReminder(
                    normalizedPhone,
                    true,
                    bill.getBillId(),
                    billRef,
                    amount,
                    bill.getStatus(),
                    0
            );
        }

        if (notificationService != null && userRepository != null) {
            for (UserEntity admin : userRepository.findByRole("ROLE_ADMIN")) {
                if (admin.isEnabled()) {
                    notificationService.sendNotification(
                            admin.getUsername(),
                            "New Vendor Bill Submitted",
                            String.format("%s added a bill (%s) of ₹%,.2f for %s (%s).",
                                    safeVendor, billRef, amount, clientName, projectName),
                            "BILLING",
                            "/admin/invoices"
                    );
                }
            }
        }

        if (auditEventRepository != null) {
            auditEventRepository.save(AuditEventEntity.builder()
                    .actorId(safeVendor)
                    .actorRole("ROLE_VENDOR")
                    .action("ADMIN_WHATSAPP_VENDOR_BILL_ALERT")
                    .entityName("BillApproval")
                    .entityId(bill.getBillId())
                    .detailsJson(String.format(
                            "{\"adminPhone\": \"%s\", \"architect\": \"%s\", \"vendor\": \"%s\", \"client\": \"%s\", \"amount\": %s}",
                            normalizedPhone, architectName, safeVendor, clientName, amount.toPlainString()))
                    .build());
        }

        log.info("[WhatsApp Notification - Admin Alert] Prepared/dispatched bill alert to Architect {} ({}) for bill {} (Vendor={}, Client={}, Amount=₹{})",
                architectName, normalizedPhone, billRef, safeVendor, clientName, amount);

        return new AdminBillWhatsAppAlert(architectName, normalizedPhone, message, waLink);
    }

    // Trigger 2 — 3-Day Automated Reminder
    @Scheduled(cron = "0 0 9 * * *") // Runs daily at 9:00 AM
    @Transactional
    public void checkPendingBillsAndSendReminders() {
        runThreeDayPendingBillReminders(false);
    }

    /**
     * Read-only preview of clients with unpaid vendor bills that have reached the
     * configured 3-day (or N-day) reminder threshold, used for the Admin Portal pop-up.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getDueThreeDayRemindersPreview() {
        AutomationSettingsEntity settings = automationSettingsRepository != null
                ? automationSettingsRepository.findFirstByOrderByIdAsc().orElse(null)
                : null;
        int reminderIntervalDays = (settings != null && settings.getWhatsappReminderDays() != null && settings.getWhatsappReminderDays() > 0)
                ? settings.getWhatsappReminderDays()
                : 3;

        LocalDateTime now = LocalDateTime.now();
        Map<String, List<BillApprovalEntity>> dueBillsByClient = collectDueBillsByClient(now, reminderIntervalDays, false);
        List<Map<String, Object>> dispatches = new ArrayList<>();
        int dueBillCount = 0;

        for (Map.Entry<String, List<BillApprovalEntity>> entry : dueBillsByClient.entrySet()) {
            List<BillApprovalEntity> clientBills = entry.getValue();
            dueBillCount += clientBills.size();
            long maxDaysOverdue = 0;
            for (BillApprovalEntity b : clientBills) {
                LocalDateTime refTime = b.getLastReminderSentAt() != null ? b.getLastReminderSentAt() : b.getCreatedAt();
                if (refTime != null) {
                    maxDaysOverdue = Math.max(maxDaysOverdue, ChronoUnit.DAYS.between(refTime, now));
                }
            }
            Map<String, Object> item = buildClientReminderPayload(entry.getKey(), clientBills, reminderIntervalDays, "DUE_FOR_REMINDER");
            item.put("daysPending", maxDaysOverdue);
            dispatches.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reminderIntervalDays", reminderIntervalDays);
        result.put("dueBillCount", dueBillCount);
        result.put("dueClientCount", dispatches.size());
        result.put("dispatches", dispatches);
        return result;
    }

    private Map<String, List<BillApprovalEntity>> collectDueBillsByClient(
            LocalDateTime now,
            int reminderIntervalDays,
            boolean forceAllPending) {
        Set<String> settledOrCancelled = Set.of("PAID", "PAID_CASH", "PAID_ONLINE", "REJECTED", "CANCELLED");
        List<BillApprovalEntity> allBills = billRepository.findAll();

        Map<String, List<BillApprovalEntity>> dueBillsByClient = new LinkedHashMap<>();
        for (BillApprovalEntity bill : allBills) {
            if (bill.isDisputed()) continue;
            String st = bill.getStatus() != null ? bill.getStatus().toUpperCase() : "PENDING";
            if (settledOrCancelled.contains(st)) continue;

            BigDecimal paid = bill.getPaidAmount() != null ? bill.getPaidAmount() : BigDecimal.ZERO;
            BigDecimal amount = bill.getAmount() != null ? bill.getAmount() : BigDecimal.ZERO;
            if (amount.subtract(paid).compareTo(BigDecimal.ZERO) <= 0) continue;

            LocalDateTime referenceTime = bill.getLastReminderSentAt() != null
                    ? bill.getLastReminderSentAt()
                    : bill.getCreatedAt();

            boolean isDue = forceAllPending
                    || (referenceTime != null && ChronoUnit.DAYS.between(referenceTime, now) >= reminderIntervalDays);
            if (!isDue) continue;

            String clientKey = bill.getClientId() != null && !bill.getClientId().isBlank()
                    ? bill.getClientId()
                    : "UNASSIGNED";
            dueBillsByClient.computeIfAbsent(clientKey, k -> new ArrayList<>()).add(bill);
        }
        return dueBillsByClient;
    }

    private Map<String, Object> buildClientReminderPayload(
            String clientKey,
            List<BillApprovalEntity> clientBills,
            int reminderIntervalDays,
            String status) {
        return buildClientReminderPayload(clientKey, clientBills, reminderIntervalDays, status, null);
    }

    private Map<String, Object> buildClientReminderPayload(
            String clientKey,
            List<BillApprovalEntity> clientBills,
            int reminderIntervalDays,
            String status,
            String customTemplate) {
        ClientEntity client = resolveClient(clientKey);
        String clientName = client != null ? client.getFullName() : "Client";
        String organization = client != null && client.getOrganization() != null && !client.getOrganization().isBlank()
                ? client.getOrganization()
                : clientName;
        String rawPhone = client != null && client.getPhone() != null ? client.getPhone() : "+919876543210";
        String phone = rawPhone.replaceAll("[^0-9+]", "");
        if (!phone.startsWith("+") && phone.length() == 10) {
            phone = "+91" + phone;
        }

        BigDecimal totalOutstanding = BigDecimal.ZERO;
        List<String> billRefs = new ArrayList<>();
        for (BillApprovalEntity bill : clientBills) {
            BigDecimal paid = bill.getPaidAmount() != null ? bill.getPaidAmount() : BigDecimal.ZERO;
            BigDecimal bal = bill.getAmount().subtract(paid);
            totalOutstanding = totalOutstanding.add(bal);
            String ref = bill.getInvoiceNumber() != null ? bill.getInvoiceNumber() : bill.getBillId();
            billRefs.add(ref + " (₹" + bal.toPlainString() + ")");
        }

        String cleanBaseUrl = portalBaseUrl != null ? portalBaseUrl.replaceAll("/+$", "") : "http://localhost:3000";
        String portalLink = cleanBaseUrl + "/client/invoices";
        String billsSummary = String.join(", ", billRefs);
        String message = (customTemplate != null && !customTemplate.isBlank())
                ? renderTemplate(customTemplate, clientName, organization, clientBills.size(), totalOutstanding, billsSummary, portalLink, reminderIntervalDays)
                : String.format(
                        "Studio ArcheOn · %d-Day Payment Reminder\n\nNamaste %s,\nThis is an automated reminder that %d pending vendor bill(s) totaling ₹%,.2f are awaiting payment.\n\nPending Bills: %s\n\nPlease review and settle in the Client Portal: %s\n\n— MB's ArcheOn Design Studio",
                        reminderIntervalDays,
                        clientName,
                        clientBills.size(),
                        totalOutstanding,
                        billsSummary,
                        portalLink
                );
        String waLink = "https://wa.me/" + phone.replace("+", "") + "?text=" + URLEncoder.encode(message, StandardCharsets.UTF_8);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("clientId", client != null ? client.getId() : clientKey);
        item.put("clientName", clientName);
        item.put("phone", phone);
        item.put("billCount", clientBills.size());
        item.put("totalOutstanding", totalOutstanding);
        item.put("whatsappMessage", message);
        item.put("whatsappLink", waLink);
        item.put("status", status);
        return item;
    }

    public static String renderTemplate(
            String template,
            String clientName,
            String organization,
            int billCount,
            BigDecimal totalOutstanding,
            String billsSummary,
            String portalLink,
            int days) {
        String safeName = clientName != null && !clientName.isBlank() ? clientName : "Client";
        String safeOrg = organization != null && !organization.isBlank() ? organization : safeName;
        BigDecimal safeAmount = totalOutstanding != null ? totalOutstanding : BigDecimal.ZERO;
        String formattedAmount = String.format("₹%,.2f", safeAmount);
        String safeBills = billsSummary != null && !billsSummary.isBlank() ? billsSummary : "Pending Studio Vouchers";
        String safeLink = portalLink != null ? portalLink : "http://localhost:3000/client/invoices";

        return template
                .replace("{{name}}", safeName)
                .replace("{{clientName}}", safeName)
                .replace("{{organization}}", safeOrg)
                .replace("{{billCount}}", String.valueOf(billCount))
                .replace("{{amount}}", formattedAmount)
                .replace("{{bills}}", safeBills)
                .replace("{{link}}", safeLink)
                .replace("{{days}}", String.valueOf(days));
    }

    /**
     * Scans all unpaid vendor bills and dispatches an automated WhatsApp payment reminder
     * to each client every N days (default: 3 days, configurable in AutomationSettingsEntity).
     */
    @Transactional
    public Map<String, Object> runThreeDayPendingBillReminders(boolean forceAllPending) {
        return runThreeDayPendingBillReminders(forceAllPending, null);
    }

    @Transactional
    public Map<String, Object> runThreeDayPendingBillReminders(boolean forceAllPending, String customTemplate) {
        AutomationSettingsEntity settings = automationSettingsRepository != null
                ? automationSettingsRepository.findFirstByOrderByIdAsc().orElse(null)
                : null;
        boolean enabled = settings == null || !Boolean.FALSE.equals(settings.getWhatsappEnabled());
        int reminderIntervalDays = (settings != null && settings.getWhatsappReminderDays() != null && settings.getWhatsappReminderDays() > 0)
                ? settings.getWhatsappReminderDays()
                : 3;

        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("whatsappEnabled", enabled);
        summary.put("reminderIntervalDays", reminderIntervalDays);
        summary.put("executedAt", now.toString());

        if (!enabled && !forceAllPending) {
            log.info("[WhatsApp Reminders - Trigger 2] Automated WhatsApp reminders are disabled in settings.");
            summary.put("remindersDispatched", 0);
            summary.put("clientsNotified", 0);
            summary.put("dispatches", List.of());
            return summary;
        }

        log.info("[WhatsApp Reminders - Trigger 2] Scanning unpaid vendor bills (interval >= {} days, force={})...",
                reminderIntervalDays, forceAllPending);

        Map<String, List<BillApprovalEntity>> dueBillsByClient = collectDueBillsByClient(now, reminderIntervalDays, forceAllPending);

        List<Map<String, Object>> dispatches = new ArrayList<>();
        int billsReminded = 0;

        for (Map.Entry<String, List<BillApprovalEntity>> entry : dueBillsByClient.entrySet()) {
            String clientKey = entry.getKey();
            List<BillApprovalEntity> clientBills = entry.getValue();
            Map<String, Object> item = buildClientReminderPayload(clientKey, clientBills, reminderIntervalDays, "REMINDER_DISPATCHED", customTemplate);
            String phone = String.valueOf(item.get("phone"));
            String clientName = String.valueOf(item.get("clientName"));
            BigDecimal totalOutstanding = (BigDecimal) item.get("totalOutstanding");

            for (BillApprovalEntity bill : clientBills) {
                BigDecimal paid = bill.getPaidAmount() != null ? bill.getPaidAmount() : BigDecimal.ZERO;
                BigDecimal bal = bill.getAmount().subtract(paid);
                String ref = bill.getInvoiceNumber() != null ? bill.getInvoiceNumber() : bill.getBillId();

                if (whatsAppNotificationService != null) {
                    whatsAppNotificationService.sendBillReminder(
                            phone,
                            true,
                            bill.getBillId(),
                            ref,
                            bal,
                            bill.getStatus(),
                            0
                    );
                }

                bill.setLastReminderSentAt(now);
                billRepository.save(bill);
                billsReminded++;
            }

            if (auditEventRepository != null) {
                auditEventRepository.save(AuditEventEntity.builder()
                        .actorId("SYSTEM_SCHEDULER")
                        .actorRole("SYSTEM_WHATSAPP")
                        .action("WHATSAPP_3DAY_REMINDER_DISPATCHED")
                        .entityName("ClientBillingReminder")
                        .entityId(clientKey)
                        .detailsJson(String.format("{\"client\": \"%s\", \"phone\": \"%s\", \"billCount\": %d, \"outstanding\": %s}",
                                clientName, phone, clientBills.size(), totalOutstanding.toPlainString()))
                        .build());
            }

            log.info("[WhatsApp Reminders - Trigger 2] Dispatched {}-day reminder to {} ({}) for {} bill(s), total ₹{}",
                    reminderIntervalDays, clientName, phone, clientBills.size(), totalOutstanding);

            dispatches.add(item);
        }

        log.info("[WhatsApp Reminders - Trigger 2] Scan complete. Clients notified: {}, bills reminded: {}",
                dispatches.size(), billsReminded);

        summary.put("remindersDispatched", billsReminded);
        summary.put("clientsNotified", dispatches.size());
        summary.put("dispatches", dispatches);
        return summary;
    }

    private ClientEntity resolveClient(String clientKey) {
        if (clientKey == null || clientKey.isBlank() || "UNASSIGNED".equals(clientKey)) return null;
        try {
            return clientRepository.findById(UUID.fromString(clientKey)).orElse(null);
        } catch (Exception ignored) {
            return clientRepository.findByClientReference(clientKey).orElse(null);
        }
    }

    // Trigger 3 — Payment Screenshot Reconciliation
    @Transactional
    public BillApprovalEntity reconcilePaymentScreenshot(String billId, String screenshotUrl) {
        BillApprovalEntity bill = billRepository.findByBillId(billId).orElse(null);
        if (bill == null) {
            try {
                Long id = Long.parseLong(billId);
                bill = billRepository.findById(id).orElse(null);
            } catch (NumberFormatException ignored) {}
        }
        if (bill == null) {
            throw new IllegalArgumentException("Bill not found: " + billId);
        }

        log.info("[WhatsApp Webhook - Trigger 3] Reconciling payment screenshot for bill {}: {}", billId, screenshotUrl);
        bill.setPaymentProofUrl(screenshotUrl);
        bill.setStatus("PAID_ONLINE");
        bill.setPaidAmount(bill.getAmount());
        bill.setPaidAt(LocalDateTime.now());
        bill.setUpdatedAt(LocalDateTime.now());

        return billRepository.save(bill);
    }
}
