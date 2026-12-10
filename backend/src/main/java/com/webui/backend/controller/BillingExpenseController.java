package com.webui.backend.controller;

import com.webui.backend.model.BillApprovalEntity;
import com.webui.backend.service.BillingExpenseService;
import com.webui.backend.service.BillingExpenseService.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/billing")
public class BillingExpenseController {

    @Autowired
    private BillingExpenseService billingExpenseService;

    @Autowired(required = false)
    private com.webui.backend.service.WhatsAppAutomationService whatsAppAutomationService;

    // 1. Submit Bill (Vendor -> Project/Client)
    @PostMapping("/bills")
    public ResponseEntity<?> submitBill(@RequestBody SubmitBillRequest req, Authentication auth) {
        try {
            BillApprovalEntity bill = billingExpenseService.submitBill(req, auth);
            return ResponseEntity.status(HttpStatus.CREATED).body(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 1b. My Submitted Bills (Vendor View)
    @GetMapping("/bills/me")
    public ResponseEntity<List<BillApprovalEntity>> getMyBills(Authentication auth) {
        return ResponseEntity.ok(billingExpenseService.getBillsForCurrentVendor(auth));
    }

    // 1c. All Bills (Admin / Multi-role View with filters)
    @GetMapping("/bills")
    public ResponseEntity<List<BillApprovalEntity>> getAllBills(
            @RequestParam(required = false) String clientId,
            @RequestParam(required = false) String projectId,
            Authentication auth) {
        return ResponseEntity.ok(billingExpenseService.getBills(clientId, projectId, auth));
    }

    // 2. Request Cash Payment (Vendor Action)
    @PostMapping("/bills/{billId}/request-cash")
    public ResponseEntity<?> requestCashPayment(@PathVariable String billId, Authentication auth) {
        try {
            BillApprovalEntity bill = billingExpenseService.requestCashPayment(billId, auth);
            return ResponseEntity.ok(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 3. Approve Cash Payment (Client Action)
    @PostMapping("/bills/{billId}/cash-approve")
    public ResponseEntity<?> approveCashPayment(@PathVariable String billId, Authentication auth) {
        try {
            BillApprovalEntity bill = billingExpenseService.approveCashPayment(billId, auth);
            return ResponseEntity.ok(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 4. Reject Cash Payment (Client Action)
    @PostMapping("/bills/{billId}/cash-reject")
    public ResponseEntity<?> rejectCashPayment(
            @PathVariable String billId,
            @RequestBody(required = false) CashActionRequest req,
            Authentication auth) {
        try {
            BillApprovalEntity bill = billingExpenseService.rejectCashPayment(billId, req, auth);
            return ResponseEntity.ok(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 4b. Submit Payment Proof (Online settlement with receipt screenshot)
    @PostMapping("/bills/{billId}/payment-proof")
    public ResponseEntity<?> submitPaymentProof(
            @PathVariable String billId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        try {
            String proofUrl = body != null ? body.get("paymentProofUrl") : null;
            BillApprovalEntity bill = billingExpenseService.submitPaymentProof(billId, proofUrl, auth);
            return ResponseEntity.ok(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 4b-2. Attach or Update Bill Photo (Original Invoice Document)
    @PostMapping("/bills/{billId}/photo")
    public ResponseEntity<?> attachBillPhoto(
            @PathVariable String billId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        try {
            String photoUrl = body != null ? body.get("billPhotoUrl") : null;
            BillApprovalEntity bill = billingExpenseService.attachBillPhoto(billId, photoUrl, auth);
            return ResponseEntity.ok(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 4c. Direct Cash Settlement Confirmation
    @PostMapping("/bills/{billId}/direct-cash-settle")
    public ResponseEntity<?> confirmDirectCashSettlement(
            @PathVariable String billId,
            Authentication auth) {
        try {
            BillApprovalEntity bill = billingExpenseService.confirmDirectCashSettlement(billId, auth);
            return ResponseEntity.ok(bill);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 5. Client Project Expense Breakdown
    @GetMapping("/project/{projectId}/expenses")
    public ResponseEntity<?> getProjectExpenses(@PathVariable UUID projectId) {
        try {
            ClientProjectExpenseSummaryDto summary = billingExpenseService.getClientProjectExpenses(projectId);
            return ResponseEntity.ok(summary);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
        }
    }

    // 5b. Export All Bills for a Specific Project as Excel (.xlsx)
    @GetMapping("/project/{projectId}/bills/export")
    public ResponseEntity<?> exportProjectBillsExcel(
            @PathVariable UUID projectId,
            Authentication auth) {
        try {
            ProjectBillsExportResult result = billingExpenseService.exportProjectBillsExcel(projectId, auth);
            org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
            headers.setContentDispositionFormData("attachment", result.filename());
            return ResponseEntity.ok()
                    .headers(headers)
                    .body(result.workbookBytes());
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
        }
    }

    // 5c. Export Studio-Wide Finance Reports Statement (.xlsx)
    @GetMapping("/finance-statement/export")
    public ResponseEntity<?> exportFinanceStatementExcel(Authentication auth) {
        try {
            ProjectBillsExportResult result = billingExpenseService.exportStudioFinanceStatementExcel(auth);
            org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
            headers.setContentDispositionFormData("attachment", result.filename());
            return ResponseEntity.ok()
                    .headers(headers)
                    .body(result.workbookBytes());
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    // 6. Cash Approval Queue (Client Portal)
    @GetMapping("/cash-queue")
    public ResponseEntity<List<BillApprovalEntity>> getCashQueue(
            @RequestParam(required = false) String clientId) {
        return ResponseEntity.ok(billingExpenseService.getPendingCashApprovalsForClient(clientId));
    }

    // 7. Vendors Directory Summary (Admin Portal)
    @GetMapping("/vendors-directory")
    public ResponseEntity<List<VendorDirectoryItemDto>> getVendorsDirectory() {
        return ResponseEntity.ok(billingExpenseService.getVendorDirectorySummary());
    }

    // 8. Notify Clients via WhatsApp about Bills
    @PostMapping("/notify-whatsapp")
    public ResponseEntity<?> notifyClientsViaWhatsApp(
            @RequestBody(required = false) Map<String, Object> req,
            Authentication auth
    ) {
        try {
            String clientId = req != null && req.get("clientId") != null ? req.get("clientId").toString() : null;
            String billId = req != null && req.get("billId") != null ? req.get("billId").toString() : null;
            String customTemplate = req != null && req.get("customTemplate") != null ? req.get("customTemplate").toString() : null;
            return ResponseEntity.ok(billingExpenseService.notifyClientsAboutBillsWhatsApp(clientId, billId, customTemplate, auth));
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    // 9. Read-only Preview of Pending Bills Due for 3-Day Reminder (Admin Pop-Up)
    @GetMapping("/reminders/due-3day")
    public ResponseEntity<?> previewThreeDayDueReminders(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Authentication required"));
        }
        boolean isAdminOrFinance = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_FINANCE_MANAGER"));
        if (!isAdminOrFinance) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only Studio Admin or Finance can view 3-day payment reminders"));
        }
        if (whatsAppAutomationService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "WhatsApp automation service is unavailable"));
        }
        return ResponseEntity.ok(whatsAppAutomationService.getDueThreeDayRemindersPreview());
    }

    // 10. Automated 3-Day Pending Vendor Bill WhatsApp Reminders (Scheduled daily at 9 AM + On-Demand Trigger)
    @PostMapping("/reminders/run-3day")
    public ResponseEntity<?> runThreeDayWhatsAppReminders(
            @RequestParam(defaultValue = "false") boolean force,
            @RequestBody(required = false) Map<String, Object> req,
            Authentication auth
    ) {
        if (auth == null || !auth.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Authentication required"));
        }
        boolean isAdminOrFinance = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_FINANCE_MANAGER"));
        if (!isAdminOrFinance) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only Studio Admin or Finance can trigger 3-day payment reminders"));
        }
        if (whatsAppAutomationService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "WhatsApp automation service is unavailable"));
        }
        String customTemplate = req != null && req.get("customTemplate") != null ? req.get("customTemplate").toString() : null;
        return ResponseEntity.ok(whatsAppAutomationService.runThreeDayPendingBillReminders(force, customTemplate));
    }
}
