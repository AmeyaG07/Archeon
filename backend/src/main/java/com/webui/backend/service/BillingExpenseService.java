package com.webui.backend.service;

import com.webui.backend.model.*;
import com.webui.backend.repository.*;
import lombok.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BillingExpenseService {

    @Autowired
    private BillApprovalRepository billRepository;

    @Autowired
    private OperationalProjectRepository projectRepository;

    @Autowired
    private ClientRepository clientRepository;

    @Autowired
    private VendorRepository vendorRepository;

    @Autowired
    private ProjectVendorAssignmentRepository vendorAssignmentRepository;

    @Autowired
    private VendorPaymentMethodRepository paymentMethodRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired(required = false)
    private InvoiceRepository invoiceRepository;

    @Autowired(required = false)
    private CashSettlementRepository cashSettlementRepository;

    @Autowired
    private ProjectBillsExcelExporter projectBillsExcelExporter;

    @Autowired
    private WhatsAppAutomationService whatsAppService;

    @org.springframework.beans.factory.annotation.Value("${app.portal.base-url:http://localhost:3000}")
    private String portalBaseUrl;

    // ==========================================
    // DTOs
    // ==========================================

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SubmitBillRequest {
        private UUID projectId;
        private UUID clientId;
        private String vendorId; // Optional if resolved from auth
        private BigDecimal amount;
        private String billPhotoUrl;
        private String tradeCategory;
        private String invoiceNumber;
        private String description;
        private String billType;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class CashActionRequest {
        private String notes;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class VendorExpenseBreakdownDto {
        private String vendorId;
        private String vendorBusinessName;
        private String tradeCategory;
        private VendorPaymentMethodEntity paymentMethods;
        private int settledBillsCount;
        private BigDecimal settledBillsAmount;
        private int pendingBillsCount;
        private BigDecimal pendingBillsAmount;
        private BigDecimal totalSpending;
        private List<BillApprovalEntity> bills;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ClientProjectExpenseSummaryDto {
        private UUID projectId;
        private String projectName;
        private String projectReference;
        private LocalDate lastVisitDate;
        private UUID clientId;
        private String clientName;
        private BigDecimal totalProjectExpenses;
        private BigDecimal totalSettledExpenses;
        private BigDecimal totalPendingExpenses;
        private List<VendorExpenseBreakdownDto> vendors;

        public BigDecimal getTotalBilled() { return totalProjectExpenses; }
        public BigDecimal getTotalSettled() { return totalSettledExpenses; }
        public BigDecimal getTotalPending() { return totalPendingExpenses; }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class VendorDirectoryItemDto {
        private UUID vendorId;
        private String vendorReference;
        private String businessName;
        private String category;
        private String contactPerson;
        private String email;
        private String phone;
        private BigDecimal totalBilledAmount;
        private int totalBillsCount;
        private List<String> associatedClientNames;
        private List<VendorProjectItemDto> linkedProjects;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class VendorProjectItemDto {
        private String id;
        private String reference;
        private String name;
        private String status;
        private String scopeOfWork;
        private BigDecimal contractAmount;
    }

    // ==========================================
    // 1. Bill Submission (Vendor -> Client/Project)
    // ==========================================

    @Transactional
    public BillApprovalEntity submitBill(SubmitBillRequest req, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        if (req.getAmount() == null || req.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Bill amount must be greater than zero");
        }
        if (req.getAmount().compareTo(new BigDecimal("999999999999.99")) > 0) {
            throw new IllegalArgumentException("Bill amount is too large. Maximum allowed is ₹999,999,999,999.99");
        }

        OperationalProjectEntity project = null;
        if (req.getProjectId() != null) {
            project = projectRepository.findById(req.getProjectId()).orElse(null);
        }
        if (project == null && req.getClientId() != null) {
            List<OperationalProjectEntity> clientProjects = projectRepository.findByClientIdOrderByCreatedAtDesc(req.getClientId());
            if (!clientProjects.isEmpty()) {
                project = clientProjects.get(0);
            }
        }
        if (project == null && req.getClientId() == null) {
            boolean hasExplicitVendor = req.getVendorId() != null && !req.getVendorId().isBlank();
            if (!hasExplicitVendor) {
                List<OperationalProjectEntity> all = projectRepository.findAll();
                if (!all.isEmpty()) {
                    project = all.get(0);
                } else {
                    throw new IllegalArgumentException("Client, Project, or Vendor is required to record a bill.");
                }
            }
        }

        UUID resolvedClientId = req.getClientId() != null
                ? req.getClientId()
                : (project != null ? project.getClientId() : null);
        String resolvedProjectId = project != null
                ? project.getId().toString()
                : "GENERAL";

        String username = auth.getName();
        UserEntity user = userRepository.findByUsername(username).orElse(null);

        // Resolve vendor
        String vendorIdStr = req.getVendorId();
        VendorEntity vendor = null;
        if (user != null && user.getVendorId() != null) {
            vendor = vendorRepository.findById(user.getVendorId()).orElse(null);
            if (vendor != null) {
                vendorIdStr = vendor.getVendorReference();
            }
        } else if (vendorIdStr != null && !vendorIdStr.isBlank()) {
            vendor = vendorRepository.findByVendorReference(vendorIdStr).orElse(null);
            if (vendor == null) {
                try {
                    vendor = vendorRepository.findById(UUID.fromString(vendorIdStr)).orElse(null);
                } catch (Exception ignored) {}
            }
        }

        if (vendorIdStr == null || vendorIdStr.isBlank()) {
            vendorIdStr = vendor != null ? vendor.getVendorReference() : username;
        }

        String tradeCategory = req.getTradeCategory();
        if ((tradeCategory == null || tradeCategory.isBlank()) && vendor != null) {
            tradeCategory = vendor.getCategory();
        }

        String billId = "BILL-" + System.currentTimeMillis() + "-" + (100 + new Random().nextInt(900));

        BillApprovalEntity bill = BillApprovalEntity.builder()
                .billId(billId)
                .invoiceNumber(req.getInvoiceNumber() != null ? req.getInvoiceNumber() : billId)
                .billType(req.getBillType() != null && !req.getBillType().isBlank()
                        ? req.getBillType().trim().toUpperCase(Locale.ROOT)
                        : "VENDOR_TO_STUDIO")
                .amount(req.getAmount())
                .paidAmount(BigDecimal.ZERO)
                .currency("INR")
                .vendorId(vendorIdStr)
                .clientId(resolvedClientId != null ? resolvedClientId.toString() : null)
                .projectId(resolvedProjectId)
                .initiatorId(username)
                .billPhotoUrl(req.getBillPhotoUrl())
                .tradeCategory(tradeCategory != null ? tradeCategory : "Contractor")
                .disputeReason(req.getDescription() != null ? req.getDescription() : "")
                .status("PENDING") // Initial lifecycle status per PDF
                .createdAt(LocalDateTime.now())
                .build();

        BillApprovalEntity saved = billRepository.save(bill);

        // Trigger 1 — New Bill WhatsApp Notification to client & admin (architect) when vendor submits a bill
        ClientEntity client = resolvedClientId != null ? clientRepository.findById(resolvedClientId).orElse(null) : null;
        String vendorName = vendor != null ? vendor.getBusinessName() : vendorIdStr;
        if (client != null) {
            whatsAppService.sendNewBillAlert(client, vendorName, saved.getAmount(), saved.getBillPhotoUrl());
        }

        boolean submittedByVendor = auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_VENDOR".equals(a.getAuthority()))
                || (user != null && user.getVendorId() != null);
        if (submittedByVendor) {
            WhatsAppAutomationService.AdminBillWhatsAppAlert adminAlert =
                    whatsAppService.sendVendorBillAlertToAdmin(saved, client, project, vendorName);
            saved.setAdminWhatsappPhone(adminAlert.adminPhone());
            saved.setAdminWhatsappMessage(adminAlert.message());
            saved.setAdminWhatsappLink(adminAlert.whatsappLink());
        }

        return saved;
    }

    // ==========================================
    // 2. Cash Payment Request Workflow
    // ==========================================

    private BillApprovalEntity findBillByIdOrBillId(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new IllegalArgumentException("Bill identifier cannot be null or empty");
        }
        Optional<BillApprovalEntity> opt = billRepository.findByBillId(identifier);
        if (opt.isPresent()) return opt.get();
        try {
            Long id = Long.parseLong(identifier);
            return billRepository.findById(id)
                    .orElseThrow(() -> new IllegalArgumentException("Bill not found: " + identifier));
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException("Bill not found: " + identifier);
    }

    @Transactional
    public BillApprovalEntity requestCashPayment(String billId, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        BillApprovalEntity bill = findBillByIdOrBillId(billId);

        if (!"PENDING".equalsIgnoreCase(bill.getStatus())) {
            throw new IllegalStateException("Cash payment can only be requested on PENDING bills. Current status: " + bill.getStatus());
        }

        bill.setStatus("CASH_REQUESTED");
        bill.setUpdatedAt(LocalDateTime.now());
        return billRepository.save(bill);
    }

    @Transactional
    public BillApprovalEntity approveCashPayment(String billId, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        BillApprovalEntity bill = findBillByIdOrBillId(billId);

        if (!"CASH_REQUESTED".equalsIgnoreCase(bill.getStatus())) {
            throw new IllegalStateException("Only bills in CASH_REQUESTED status can be approved. Current status: " + bill.getStatus());
        }

        bill.setStatus("PAID_CASH");
        bill.setPaidAmount(bill.getAmount());
        bill.setPaidAt(LocalDateTime.now());
        bill.setUpdatedAt(LocalDateTime.now());
        return billRepository.save(bill);
    }

    @Transactional
    public BillApprovalEntity rejectCashPayment(String billId, CashActionRequest req, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        BillApprovalEntity bill = findBillByIdOrBillId(billId);

        if (!"CASH_REQUESTED".equalsIgnoreCase(bill.getStatus())) {
            throw new IllegalStateException("Only bills in CASH_REQUESTED status can be rejected. Current status: " + bill.getStatus());
        }

        bill.setStatus("PENDING"); // Reverts to PENDING per PDF rule 4.1
        if (req != null && req.getNotes() != null) {
            bill.setRejectionReason(req.getNotes());
        }
        bill.setUpdatedAt(LocalDateTime.now());
        return billRepository.save(bill);
    }

    @Transactional
    public BillApprovalEntity submitPaymentProof(String billId, String paymentProofUrl, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        try {
            BillApprovalEntity bill = findBillByIdOrBillId(billId);
            if (paymentProofUrl != null && !paymentProofUrl.isBlank()) {
                bill.setPaymentProofUrl(paymentProofUrl);
            }
            bill.setStatus("PAID_ONLINE");
            bill.setPaidAmount(bill.getAmount());
            bill.setPaidAt(LocalDateTime.now());
            bill.setUpdatedAt(LocalDateTime.now());
            return billRepository.save(bill);
        } catch (IllegalArgumentException notFoundInBills) {
            if (invoiceRepository != null) {
                Optional<InvoiceEntity> invOpt = Optional.empty();
                try {
                    invOpt = invoiceRepository.findById(UUID.fromString(billId));
                } catch (IllegalArgumentException ignored) {
                    // Not a UUID; try invoice number lookup below
                }
                if (invOpt.isEmpty()) {
                    invOpt = invoiceRepository.findByInvoiceNumber(billId);
                }
                if (invOpt.isPresent()) {
                    InvoiceEntity inv = invOpt.get();
                    inv.setPaidAmount(inv.getTotalAmount());
                    inv.setStatus("PAID");
                    inv.setUpdatedAt(LocalDateTime.now());
                    invoiceRepository.save(inv);

                    return BillApprovalEntity.builder()
                            .billId(inv.getInvoiceNumber())
                            .invoiceNumber(inv.getInvoiceNumber())
                            .amount(inv.getTotalAmount())
                            .paidAmount(inv.getTotalAmount())
                            .currency("INR")
                            .vendorId("STUDIO")
                            .clientId(inv.getClient() != null && inv.getClient().getId() != null ? inv.getClient().getId().toString() : null)
                            .projectId(inv.getProjectId() != null ? inv.getProjectId() : "STUDIO")
                            .initiatorId(auth.getName())
                            .status("PAID_ONLINE")
                            .paymentProofUrl(paymentProofUrl)
                            .paidAt(LocalDateTime.now())
                            .build();
                }
            }
            throw notFoundInBills;
        }
    }

    @Transactional
    public BillApprovalEntity attachBillPhoto(String billId, String billPhotoUrl, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        BillApprovalEntity bill = findBillByIdOrBillId(billId);
        if (billPhotoUrl != null && !billPhotoUrl.isBlank()) {
            bill.setBillPhotoUrl(billPhotoUrl);
        }
        bill.setUpdatedAt(LocalDateTime.now());
        return billRepository.save(bill);
    }

    @Transactional
    public BillApprovalEntity confirmDirectCashSettlement(String billId, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        BillApprovalEntity bill = findBillByIdOrBillId(billId);
        bill.setStatus("PAID_CASH");
        bill.setPaidAmount(bill.getAmount());
        bill.setPaidAt(LocalDateTime.now());
        bill.setUpdatedAt(LocalDateTime.now());
        return billRepository.save(bill);
    }

    // ==========================================
    // 3. Client Project Expenses Breakdown
    // ==========================================

    @Transactional(readOnly = true)
    public ClientProjectExpenseSummaryDto getClientProjectExpenses(UUID projectId) {
        OperationalProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + projectId));

        ClientEntity client = clientRepository.findById(project.getClientId()).orElse(null);

        List<BillApprovalEntity> projectBills = billRepository.findByProjectIdOrderByCreatedAtDesc(projectId.toString());

        // Group bills by vendorId
        Map<String, List<BillApprovalEntity>> billsByVendor = projectBills.stream()
                .collect(Collectors.groupingBy(BillApprovalEntity::getVendorId));

        // Get assigned vendors
        List<ProjectVendorAssignmentEntity> assignments = vendorAssignmentRepository.findByProjectId(projectId);
        Set<UUID> assignedVendorIds = assignments.stream().map(ProjectVendorAssignmentEntity::getVendorId).collect(Collectors.toSet());
        Map<UUID, VendorEntity> assignedVendorMap = vendorRepository.findAllById(assignedVendorIds).stream()
                .collect(Collectors.toMap(VendorEntity::getId, v -> v));

        List<VendorExpenseBreakdownDto> vendorBreakdowns = new ArrayList<>();
        Set<String> processedVendorKeys = new HashSet<>();
        BigDecimal totalExpenses = BigDecimal.ZERO;
        BigDecimal totalSettled = BigDecimal.ZERO;
        BigDecimal totalPending = BigDecimal.ZERO;

        for (ProjectVendorAssignmentEntity a : assignments) {
            VendorEntity v = assignedVendorMap.get(a.getVendorId());
            if (v == null || !processedVendorKeys.add(v.getId().toString().toLowerCase())) continue;

            if (v.getVendorReference() != null) processedVendorKeys.add(v.getVendorReference().toLowerCase());
            if (v.getBusinessName() != null) processedVendorKeys.add(v.getBusinessName().toLowerCase());

            List<BillApprovalEntity> vBills = new ArrayList<>();
            if (v.getVendorReference() != null && billsByVendor.containsKey(v.getVendorReference())) {
                vBills.addAll(billsByVendor.get(v.getVendorReference()));
            }
            if (billsByVendor.containsKey(v.getId().toString())) {
                vBills.addAll(billsByVendor.get(v.getId().toString()));
            }

            VendorPaymentMethodEntity vpm = paymentMethodRepository.findByVendorId(v.getId()).orElse(null);
            String categoryLabel = a.getScopeOfWork() != null ? a.getScopeOfWork() : v.getCategory();
            VendorExpenseBreakdownDto dto = buildVendorBreakdown(
                    v.getId().toString(),
                    v.getBusinessName(),
                    categoryLabel,
                    vpm,
                    vBills
            );
            vendorBreakdowns.add(dto);
            totalExpenses = totalExpenses.add(dto.getTotalSpending());
            totalSettled = totalSettled.add(dto.getSettledBillsAmount());
            totalPending = totalPending.add(dto.getPendingBillsAmount());
        }

        // Also include any un-assigned vendors who submitted bills for this project
        for (Map.Entry<String, List<BillApprovalEntity>> entry : billsByVendor.entrySet()) {
            String vKey = entry.getKey();
            if (vKey == null || processedVendorKeys.contains(vKey.toLowerCase())) {
                continue;
            }
            VendorEntity v = vendorRepository.findByVendorReference(vKey).orElse(null);
            if (v == null) {
                try {
                    v = vendorRepository.findById(UUID.fromString(vKey)).orElse(null);
                } catch (Exception ignored) {}
            }
            if (v != null && (processedVendorKeys.contains(v.getId().toString().toLowerCase())
                    || (v.getVendorReference() != null && processedVendorKeys.contains(v.getVendorReference().toLowerCase())))) {
                continue;
            }

            processedVendorKeys.add(vKey.toLowerCase());
            if (v != null) {
                processedVendorKeys.add(v.getId().toString().toLowerCase());
                if (v.getVendorReference() != null) processedVendorKeys.add(v.getVendorReference().toLowerCase());
            }

            List<BillApprovalEntity> vBills = entry.getValue();
            VendorPaymentMethodEntity vpm = (v != null) ? paymentMethodRepository.findByVendorId(v.getId()).orElse(null) : null;
            VendorExpenseBreakdownDto dto = buildVendorBreakdown(
                    v != null ? v.getId().toString() : vKey,
                    v != null ? v.getBusinessName() : vKey,
                    v != null ? v.getCategory() : (vBills.isEmpty() ? "Contractor" : vBills.get(0).getTradeCategory()),
                    vpm,
                    vBills
            );
            vendorBreakdowns.add(dto);
            totalExpenses = totalExpenses.add(dto.getTotalSpending());
            totalSettled = totalSettled.add(dto.getSettledBillsAmount());
            totalPending = totalPending.add(dto.getPendingBillsAmount());
        }

        return ClientProjectExpenseSummaryDto.builder()
                .projectId(project.getId())
                .projectName(project.getName())
                .projectReference(project.getProjectReference())
                .lastVisitDate(project.getLastVisitDate())
                .clientId(project.getClientId())
                .clientName(client != null ? client.getFullName() : "Client")
                .totalProjectExpenses(totalExpenses)
                .totalSettledExpenses(totalSettled)
                .totalPendingExpenses(totalPending)
                .vendors(vendorBreakdowns)
                .build();
    }

    private VendorExpenseBreakdownDto buildVendorBreakdown(
            String vendorId,
            String vendorBusinessName,
            String tradeCategory,
            VendorPaymentMethodEntity paymentMethods,
            List<BillApprovalEntity> bills
    ) {
        int settledCount = 0;
        BigDecimal settledAmt = BigDecimal.ZERO;
        int pendingCount = 0;
        BigDecimal pendingAmt = BigDecimal.ZERO;

        for (BillApprovalEntity b : bills) {
            String st = b.getStatus() != null ? b.getStatus().toUpperCase(Locale.ROOT) : "";
            if ("PAID".equals(st) || "PAID_CASH".equals(st) || "PAID_ONLINE".equals(st) || "APPROVED".equals(st) || "SETTLED".equals(st)) {
                settledCount++;
                settledAmt = settledAmt.add(b.getAmount());
            } else {
                pendingCount++;
                pendingAmt = pendingAmt.add(b.getAmount());
            }
        }

        return VendorExpenseBreakdownDto.builder()
                .vendorId(vendorId)
                .vendorBusinessName(vendorBusinessName)
                .tradeCategory(tradeCategory)
                .paymentMethods(paymentMethods)
                .settledBillsCount(settledCount)
                .settledBillsAmount(settledAmt)
                .pendingBillsCount(pendingCount)
                .pendingBillsAmount(pendingAmt)
                .totalSpending(settledAmt.add(pendingAmt))
                .bills(bills)
                .build();
    }

    // ==========================================
    // 4. Vendors Directory Summary (Admin View)
    // ==========================================

    @Transactional(readOnly = true)
    public List<VendorDirectoryItemDto> getVendorDirectorySummary() {
        List<VendorEntity> vendors = vendorRepository.findAll();
        List<BillApprovalEntity> allBills = billRepository.findAll();
        List<OperationalProjectEntity> allProjects = projectRepository.findAll();
        Map<UUID, OperationalProjectEntity> projectMap = allProjects.stream().collect(Collectors.toMap(OperationalProjectEntity::getId, p -> p));
        List<ClientEntity> allClients = clientRepository.findAll();
        Map<UUID, ClientEntity> clientMap = allClients.stream().collect(Collectors.toMap(ClientEntity::getId, c -> c));

        List<ProjectVendorAssignmentEntity> allAssignments = vendorAssignmentRepository.findAll();

        return vendors.stream().map(v -> {
            List<BillApprovalEntity> vBills = allBills.stream()
                    .filter(b -> v.getVendorReference().equalsIgnoreCase(b.getVendorId()) || v.getId().toString().equalsIgnoreCase(b.getVendorId()))
                    .collect(Collectors.toList());

            BigDecimal totalBilled = vBills.stream().map(BillApprovalEntity::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);

            // Find client names assigned to this vendor
            Set<String> clientNames = allAssignments.stream()
                    .filter(a -> a.getVendorId().equals(v.getId()))
                    .map(a -> projectMap.get(a.getProjectId()))
                    .filter(Objects::nonNull)
                    .map(p -> clientMap.get(p.getClientId()))
                    .filter(Objects::nonNull)
                    .map(ClientEntity::getFullName)
                    .collect(Collectors.toSet());

            List<VendorProjectItemDto> vProjects = allAssignments.stream()
                    .filter(a -> a.getVendorId().equals(v.getId()))
                    .map(a -> {
                        OperationalProjectEntity p = projectMap.get(a.getProjectId());
                        if (p == null) return null;
                        String status = "Under Execution";
                        if ("PLANNING".equalsIgnoreCase(p.getStatus())) status = "Planning";
                        else if ("COMPLETED".equalsIgnoreCase(p.getStatus())) status = "Completed";
                        else if ("ON_HOLD".equalsIgnoreCase(p.getStatus())) status = "On Hold";
                        else if ("IN_PROGRESS".equalsIgnoreCase(p.getStatus())) status = "Under Execution";
                        return VendorProjectItemDto.builder()
                                .id(p.getId().toString())
                                .reference(p.getProjectReference())
                                .name(p.getName())
                                .status(status)
                                .scopeOfWork(a.getScopeOfWork())
                                .contractAmount(a.getContractAmount())
                                .build();
                    })
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());

            return VendorDirectoryItemDto.builder()
                    .vendorId(v.getId())
                    .vendorReference(v.getVendorReference())
                    .businessName(v.getBusinessName())
                    .category(v.getCategory())
                    .contactPerson(v.getContactPerson())
                    .email(v.getEmail())
                    .phone(v.getPhone())
                    .totalBilledAmount(totalBilled)
                    .totalBillsCount(vBills.size())
                    .associatedClientNames(new ArrayList<>(clientNames))
                    .linkedProjects(vProjects)
                    .build();
        }).collect(Collectors.toList());
    }

    // ==========================================
    // 5. Cash Approval Queue (Client View)
    // ==========================================

    @Transactional(readOnly = true)
    public List<BillApprovalEntity> getPendingCashApprovalsForClient(String clientId) {
        return billRepository.findAll().stream()
                .filter(b -> "CASH_REQUESTED".equalsIgnoreCase(b.getStatus()))
                .filter(b -> clientId == null || clientId.equalsIgnoreCase(b.getClientId()))
                .sorted(Comparator.comparing(BillApprovalEntity::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    // ==========================================
    // 6. Vendor My Bills
    // ==========================================

    @Transactional(readOnly = true)
    public List<BillApprovalEntity> getBillsForCurrentVendor(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }
        String username = auth.getName();
        UserEntity user = userRepository.findByUsername(username).orElse(null);
        String vRef = username;
        if (user != null && user.getVendorId() != null) {
            VendorEntity v = vendorRepository.findById(user.getVendorId()).orElse(null);
            if (v != null) {
                vRef = v.getVendorReference();
            }
        }
        List<BillApprovalEntity> bills = billRepository.findByVendorIdOrderByCreatedAtDesc(vRef);
        if (bills.isEmpty() && !vRef.equals(username)) {
            bills = billRepository.findByVendorIdOrderByCreatedAtDesc(username);
        }
        if (bills.isEmpty() && user != null && ("ROLE_ADMIN".equals(user.getRole()) || "ROLE_FINANCE_MANAGER".equals(user.getRole()))) {
            bills = billRepository.findAll();
        }
        return bills;
    }

    // ==========================================
    // 7. General Bills Query (Admin & Multi-role)
    // ==========================================

    @Transactional(readOnly = true)
    public List<BillApprovalEntity> getBills(String clientId, String projectId, Authentication auth) {
        List<BillApprovalEntity> all = billRepository.findAll();
        return all.stream()
                .filter(b -> clientId == null || clientId.isBlank() || clientId.equalsIgnoreCase(b.getClientId()))
                .filter(b -> projectId == null || projectId.isBlank() || projectId.equalsIgnoreCase(b.getProjectId()))
                .sorted(Comparator.comparing(BillApprovalEntity::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    // ==========================================
    // 8. WhatsApp Notification for Client Bills
    // ==========================================

    @Transactional
    public List<Map<String, Object>> notifyClientsAboutBillsWhatsApp(String targetClientId, Authentication auth) {
        return notifyClientsAboutBillsWhatsApp(targetClientId, null, null, auth);
    }

    @Transactional
    public List<Map<String, Object>> notifyClientsAboutBillsWhatsApp(String targetClientId, String customTemplate, Authentication auth) {
        return notifyClientsAboutBillsWhatsApp(targetClientId, null, customTemplate, auth);
    }

    @Transactional
    public List<Map<String, Object>> notifyClientsAboutBillsWhatsApp(
            String targetClientId,
            String targetBillId,
            String customTemplate,
            Authentication auth
    ) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required");
        }

        List<ClientEntity> clients;
        if (targetClientId != null && !targetClientId.isBlank()) {
            try {
                UUID cUuid = UUID.fromString(targetClientId);
                clients = clientRepository.findById(cUuid).map(List::of).orElse(Collections.emptyList());
            } catch (Exception e) {
                clients = clientRepository.findByClientReference(targetClientId).map(List::of).orElse(Collections.emptyList());
            }
        } else {
            clients = clientRepository.findAll();
        }

        List<BillApprovalEntity> allBills = billRepository.findAll();
        List<OperationalProjectEntity> allProjects = projectRepository.findAll();
        List<Map<String, Object>> results = new ArrayList<>();

        for (ClientEntity client : clients) {
            String cIdStr = client.getId() != null ? client.getId().toString() : "";
            String cRef = client.getClientReference() != null ? client.getClientReference() : "";

            Set<String> clientProjectKeys = new HashSet<>();
            for (OperationalProjectEntity p : allProjects) {
                if (client.getId() != null && client.getId().equals(p.getClientId())) {
                    if (p.getId() != null) clientProjectKeys.add(p.getId().toString().toLowerCase(Locale.ROOT));
                    if (p.getProjectReference() != null) clientProjectKeys.add(p.getProjectReference().toLowerCase(Locale.ROOT));
                }
            }

            List<BillApprovalEntity> clientBills = allBills.stream()
                    .filter(b -> {
                        boolean matchesClient = b.getClientId() != null
                                && (b.getClientId().equalsIgnoreCase(cIdStr) || b.getClientId().equalsIgnoreCase(cRef));
                        boolean matchesProject = b.getProjectId() != null
                                && clientProjectKeys.contains(b.getProjectId().trim().toLowerCase(Locale.ROOT));
                        return matchesClient || matchesProject;
                    })
                    .filter(b -> !isBillSettledStatus(b.getStatus()))
                    .filter(b -> {
                        BigDecimal amt = b.getAmount() != null ? b.getAmount() : BigDecimal.ZERO;
                        BigDecimal paid = b.getPaidAmount() != null ? b.getPaidAmount() : BigDecimal.ZERO;
                        return amt.subtract(paid).compareTo(BigDecimal.ZERO) > 0;
                    })
                    .filter(b -> targetBillId == null || targetBillId.isBlank()
                            || targetBillId.equalsIgnoreCase(b.getBillId())
                            || targetBillId.equals(String.valueOf(b.getId())))
                    .collect(Collectors.toList());

            if (clientBills.isEmpty()) {
                continue;
            }

            BigDecimal totalOutstanding = BigDecimal.ZERO;
            List<String> billSummaries = new ArrayList<>();
            for (BillApprovalEntity b : clientBills) {
                BigDecimal amt = b.getAmount() != null ? b.getAmount() : BigDecimal.ZERO;
                BigDecimal paid = b.getPaidAmount() != null ? b.getPaidAmount() : BigDecimal.ZERO;
                BigDecimal bal = amt.subtract(paid).max(BigDecimal.ZERO);
                totalOutstanding = totalOutstanding.add(bal);
                b.setLastReminderSentAt(LocalDateTime.now());
                billRepository.save(b);
                String ref = b.getInvoiceNumber() != null ? b.getInvoiceNumber() : b.getBillId();
                billSummaries.add(ref + " (₹" + bal + ")");
            }

            String phone = client.getPhone() != null ? client.getPhone().replaceAll("[^0-9+]", "") : "+919876543210";
            if (!phone.startsWith("+") && phone.length() == 10) {
                phone = "+91" + phone;
            }

            String cleanBaseUrl = portalBaseUrl != null ? portalBaseUrl.replaceAll("/+$", "") : "http://localhost:3000";
            String portalLink = cleanBaseUrl + "/client/invoices";
            String organization = client.getOrganization() != null ? client.getOrganization() : client.getFullName();
            String billsSummary = String.join(", ", billSummaries);

            String msg = (customTemplate != null && !customTemplate.isBlank())
                    ? WhatsAppAutomationService.renderTemplate(
                            customTemplate,
                            client.getFullName(),
                            organization,
                            clientBills.size(),
                            totalOutstanding,
                            billsSummary,
                            portalLink,
                            3
                    )
                    : String.format(
                            "Studio ArcheOn · Billing Update for %s\n\nDear %s,\nYour project account has %d bill(s) on record with a total outstanding balance of ₹%,.2f.\n\nBills: %s\n\nPlease review your itemized tax vouchers and records in the Client Portal: %s\n\n— MB's ArcheOn Design Studio",
                            organization,
                            client.getFullName(),
                            clientBills.size(),
                            totalOutstanding,
                            billsSummary,
                            portalLink
                    );

            String encodedMsg = java.net.URLEncoder.encode(msg, java.nio.charset.StandardCharsets.UTF_8);
            String waLink = "https://wa.me/" + phone.replace("+", "") + "?text=" + encodedMsg;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clientId", client.getId());
            item.put("clientName", client.getFullName());
            item.put("phone", phone);
            item.put("billCount", clientBills.size());
            item.put("totalOutstanding", totalOutstanding);
            item.put("whatsappMessage", msg);
            item.put("whatsappLink", waLink);
            item.put("status", "DISPATCHED");
            results.add(item);
        }

        return results;
    }

    // ==========================================
    // 9. Project Bills Excel (.xlsx) Export
    // ==========================================

    public record ProjectBillsExportResult(String filename, byte[] workbookBytes) {}

    private boolean canExportProjectBills(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) return false;
        return auth.getAuthorities().stream().anyMatch(a -> {
            String r = a.getAuthority();
            return "ROLE_ADMIN".equals(r)
                    || "ROLE_STAFF".equals(r)
                    || "ROLE_PROJECT_MANAGER".equals(r)
                    || "ROLE_PRINCIPAL_ARCHITECT".equals(r)
                    || r.startsWith("ROLE_FINANCE_");
        });
    }

    private boolean isBillSettledStatus(String status) {
        if (status == null) return false;
        String st = status.toUpperCase(Locale.ROOT);
        return "PAID".equals(st) || "PAID_CASH".equals(st) || "PAID_ONLINE".equals(st)
                || "APPROVED".equals(st) || "SETTLED".equals(st);
    }

    @Transactional(readOnly = true)
    public ProjectBillsExportResult exportProjectBillsExcel(UUID projectId, Authentication auth) {
        if (!canExportProjectBills(auth)) {
            throw new AccessDeniedException("Only studio administrators, project managers, or finance staff can export project bills");
        }

        OperationalProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + projectId));

        ClientEntity client = project.getClientId() != null
                ? clientRepository.findById(project.getClientId()).orElse(null)
                : null;
        String clientName = client != null ? client.getFullName() : "Direct Studio Client";

        // Collect all bills matched by project UUID or project reference
        Map<Long, BillApprovalEntity> mergedBills = new LinkedHashMap<>();
        for (BillApprovalEntity b : billRepository.findByProjectIdOrderByCreatedAtDesc(projectId.toString())) {
            mergedBills.put(b.getId(), b);
        }
        if (project.getProjectReference() != null && !project.getProjectReference().isBlank()) {
            for (BillApprovalEntity b : billRepository.findByProjectIdOrderByCreatedAtDesc(project.getProjectReference())) {
                mergedBills.putIfAbsent(b.getId(), b);
            }
        }
        List<BillApprovalEntity> bills = new ArrayList<>(mergedBills.values());

        Map<String, VendorEntity> vendorByKey = new HashMap<>();
        for (VendorEntity v : vendorRepository.findAll()) {
            if (v.getId() != null) vendorByKey.put(v.getId().toString().toLowerCase(Locale.ROOT), v);
            if (v.getVendorReference() != null) vendorByKey.put(v.getVendorReference().toLowerCase(Locale.ROOT), v);
        }

        BigDecimal totalAmount = BigDecimal.ZERO;
        BigDecimal totalPaid = BigDecimal.ZERO;
        BigDecimal totalBalance = BigDecimal.ZERO;

        List<List<ProjectBillsExcelExporter.ExcelCell>> billDataRows = new ArrayList<>();
        // Aggregate per-vendor totals across matched bills
        Map<String, BigDecimal[]> vendorAgg = new LinkedHashMap<>();
        Map<String, String> vendorTrade = new LinkedHashMap<>();

        java.time.format.DateTimeFormatter dateFmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd");

        for (BillApprovalEntity b : bills) {
            VendorEntity vendor = b.getVendorId() != null
                    ? vendorByKey.get(b.getVendorId().trim().toLowerCase(Locale.ROOT))
                    : null;
            String vendorName = vendor != null ? vendor.getBusinessName() : (b.getVendorId() != null ? b.getVendorId() : "Vendor");
            String trade = (b.getTradeCategory() != null && !b.getTradeCategory().isBlank())
                    ? b.getTradeCategory()
                    : (vendor != null && vendor.getCategory() != null ? vendor.getCategory() : "Contractor");

            BigDecimal amount = b.getAmount() != null ? b.getAmount() : BigDecimal.ZERO;
            boolean settled = isBillSettledStatus(b.getStatus());
            BigDecimal paid = (b.getPaidAmount() != null && b.getPaidAmount().compareTo(BigDecimal.ZERO) > 0)
                    ? b.getPaidAmount()
                    : (settled ? amount : BigDecimal.ZERO);
            BigDecimal balance = amount.subtract(paid).max(BigDecimal.ZERO);

            totalAmount = totalAmount.add(amount);
            totalPaid = totalPaid.add(paid);
            totalBalance = totalBalance.add(balance);

            vendorTrade.putIfAbsent(vendorName, trade);
            BigDecimal[] agg = vendorAgg.computeIfAbsent(vendorName, k -> new BigDecimal[]{
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO
            });
            if (settled) {
                agg[0] = agg[0].add(BigDecimal.ONE);
                agg[1] = agg[1].add(amount);
            } else {
                agg[2] = agg[2].add(BigDecimal.ONE);
                agg[3] = agg[3].add(amount);
            }
            agg[4] = agg[4].add(amount);

            billDataRows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.str(b.getBillId()),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getInvoiceNumber() != null ? b.getInvoiceNumber() : b.getBillId()),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getCreatedAt() != null ? b.getCreatedAt().format(dateFmt) : ""),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getBillType() != null ? b.getBillType() : "VENDOR_TO_STUDIO"),
                    ProjectBillsExcelExporter.ExcelCell.str(vendorName),
                    ProjectBillsExcelExporter.ExcelCell.str(trade),
                    ProjectBillsExcelExporter.ExcelCell.currency(amount),
                    ProjectBillsExcelExporter.ExcelCell.currency(paid),
                    ProjectBillsExcelExporter.ExcelCell.currency(balance),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getStatus()),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getPaymentProofUtr() != null && !b.getPaymentProofUtr().isBlank() ? b.getPaymentProofUtr() : "-"),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getPaidAt() != null ? b.getPaidAt().format(dateFmt) : "-"),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getDisputeReason() != null && !b.getDisputeReason().isBlank() ? b.getDisputeReason() : "-"),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getInitiatorId() != null ? b.getInitiatorId() : "-")
            ));
        }

        // Build Sheet 1: Project Bills
        List<List<ProjectBillsExcelExporter.ExcelCell>> sheet1Rows = new ArrayList<>();
        sheet1Rows.add(List.of(ProjectBillsExcelExporter.ExcelCell.title("ArcheOn Design Studio — Project Bills Statement")));
        sheet1Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.label("Project Name"),
                ProjectBillsExcelExporter.ExcelCell.str(project.getName()),
                ProjectBillsExcelExporter.ExcelCell.label("Project Reference"),
                ProjectBillsExcelExporter.ExcelCell.str(project.getProjectReference())
        ));
        sheet1Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.label("Client"),
                ProjectBillsExcelExporter.ExcelCell.str(clientName),
                ProjectBillsExcelExporter.ExcelCell.label("Status"),
                ProjectBillsExcelExporter.ExcelCell.str(project.getStatus())
        ));
        sheet1Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.label("Contract Value (INR)"),
                ProjectBillsExcelExporter.ExcelCell.currency(project.getContractValue() != null ? project.getContractValue() : BigDecimal.ZERO),
                ProjectBillsExcelExporter.ExcelCell.label("Generated By"),
                ProjectBillsExcelExporter.ExcelCell.str(auth.getName() + " (" + LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + ")")
        ));
        sheet1Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.label("Total Bills"),
                ProjectBillsExcelExporter.ExcelCell.num(bills.size()),
                ProjectBillsExcelExporter.ExcelCell.label("Total Billed / Settled / Pending (INR)"),
                ProjectBillsExcelExporter.ExcelCell.currency(totalAmount),
                ProjectBillsExcelExporter.ExcelCell.currency(totalPaid),
                ProjectBillsExcelExporter.ExcelCell.currency(totalBalance)
        ));
        sheet1Rows.add(List.of());
        sheet1Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Bill ID"),
                ProjectBillsExcelExporter.ExcelCell.header("Invoice No."),
                ProjectBillsExcelExporter.ExcelCell.header("Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Bill Type"),
                ProjectBillsExcelExporter.ExcelCell.header("Vendor / Contractor"),
                ProjectBillsExcelExporter.ExcelCell.header("Trade / Category"),
                ProjectBillsExcelExporter.ExcelCell.header("Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Paid Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Balance (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Status"),
                ProjectBillsExcelExporter.ExcelCell.header("Payment UTR / Ref"),
                ProjectBillsExcelExporter.ExcelCell.header("Paid Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Description / Notes"),
                ProjectBillsExcelExporter.ExcelCell.header("Submitted By")
        ));
        if (billDataRows.isEmpty()) {
            sheet1Rows.add(List.of(ProjectBillsExcelExporter.ExcelCell.str("No bills recorded for this project yet.")));
        } else {
            sheet1Rows.addAll(billDataRows);
            sheet1Rows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.bold("TOTAL"),
                    ProjectBillsExcelExporter.ExcelCell.bold(bills.size() + " bill(s)"),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(totalAmount),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(totalPaid),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(totalBalance)
            ));
        }

        // Build Sheet 2: Vendor Summary
        List<List<ProjectBillsExcelExporter.ExcelCell>> sheet2Rows = new ArrayList<>();
        sheet2Rows.add(List.of(ProjectBillsExcelExporter.ExcelCell.title(project.getName() + " — Vendor Billing Summary")));
        sheet2Rows.add(List.of());
        sheet2Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Vendor / Contractor"),
                ProjectBillsExcelExporter.ExcelCell.header("Trade / Scope"),
                ProjectBillsExcelExporter.ExcelCell.header("Settled Bills"),
                ProjectBillsExcelExporter.ExcelCell.header("Settled Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Pending Bills"),
                ProjectBillsExcelExporter.ExcelCell.header("Pending Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Total Billed (INR)")
        ));
        BigDecimal sumVendorSettled = BigDecimal.ZERO;
        BigDecimal sumVendorPending = BigDecimal.ZERO;
        BigDecimal sumVendorTotal = BigDecimal.ZERO;
        if (vendorAgg.isEmpty()) {
            sheet2Rows.add(List.of(ProjectBillsExcelExporter.ExcelCell.str("No vendor bills recorded for this project yet.")));
        } else {
            for (Map.Entry<String, BigDecimal[]> entry : vendorAgg.entrySet()) {
                BigDecimal[] a = entry.getValue();
                sumVendorSettled = sumVendorSettled.add(a[1]);
                sumVendorPending = sumVendorPending.add(a[3]);
                sumVendorTotal = sumVendorTotal.add(a[4]);
                sheet2Rows.add(List.of(
                        ProjectBillsExcelExporter.ExcelCell.str(entry.getKey()),
                        ProjectBillsExcelExporter.ExcelCell.str(vendorTrade.getOrDefault(entry.getKey(), "Contractor")),
                        ProjectBillsExcelExporter.ExcelCell.num(a[0].longValue()),
                        ProjectBillsExcelExporter.ExcelCell.currency(a[1]),
                        ProjectBillsExcelExporter.ExcelCell.num(a[2].longValue()),
                        ProjectBillsExcelExporter.ExcelCell.currency(a[3]),
                        ProjectBillsExcelExporter.ExcelCell.currency(a[4])
                ));
            }
            sheet2Rows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.bold("TOTAL"),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(sumVendorSettled),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(sumVendorPending),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(sumVendorTotal)
            ));
        }

        // Build Sheet 3: Client GST Invoices (if any linked)
        List<List<ProjectBillsExcelExporter.ExcelCell>> sheet3Rows = new ArrayList<>();
        sheet3Rows.add(List.of(ProjectBillsExcelExporter.ExcelCell.title(project.getName() + " — Client GST Invoices")));
        sheet3Rows.add(List.of());
        sheet3Rows.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Invoice Number"),
                ProjectBillsExcelExporter.ExcelCell.header("Issue Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Due Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Subtotal (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("CGST (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("SGST (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("IGST (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Total Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Paid Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Outstanding (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Status")
        ));

        List<InvoiceEntity> projectInvoices = new ArrayList<>();
        if (invoiceRepository != null) {
            Map<UUID, InvoiceEntity> mergedInv = new LinkedHashMap<>();
            for (InvoiceEntity inv : invoiceRepository.findByProjectId(projectId.toString(), org.springframework.data.domain.Pageable.unpaged())) {
                mergedInv.put(inv.getId(), inv);
            }
            if (project.getProjectReference() != null && !project.getProjectReference().isBlank()) {
                for (InvoiceEntity inv : invoiceRepository.findByProjectId(project.getProjectReference(), org.springframework.data.domain.Pageable.unpaged())) {
                    mergedInv.putIfAbsent(inv.getId(), inv);
                }
            }
            projectInvoices.addAll(mergedInv.values());
        }

        if (projectInvoices.isEmpty()) {
            sheet3Rows.add(List.of(ProjectBillsExcelExporter.ExcelCell.str("No client GST invoices linked to this project.")));
        } else {
            BigDecimal invTotal = BigDecimal.ZERO;
            BigDecimal invPaid = BigDecimal.ZERO;
            BigDecimal invOut = BigDecimal.ZERO;
            for (InvoiceEntity inv : projectInvoices) {
                BigDecimal tot = inv.getTotalAmount() != null ? inv.getTotalAmount() : BigDecimal.ZERO;
                BigDecimal paid = inv.getPaidAmount() != null ? inv.getPaidAmount() : BigDecimal.ZERO;
                BigDecimal out = tot.subtract(paid).max(BigDecimal.ZERO);
                invTotal = invTotal.add(tot);
                invPaid = invPaid.add(paid);
                invOut = invOut.add(out);
                sheet3Rows.add(List.of(
                        ProjectBillsExcelExporter.ExcelCell.str(inv.getInvoiceNumber()),
                        ProjectBillsExcelExporter.ExcelCell.str(inv.getIssueDate() != null ? inv.getIssueDate().toString() : ""),
                        ProjectBillsExcelExporter.ExcelCell.str(inv.getDueDate() != null ? inv.getDueDate().toString() : ""),
                        ProjectBillsExcelExporter.ExcelCell.currency(inv.getSubtotal()),
                        ProjectBillsExcelExporter.ExcelCell.currency(inv.getCgstAmount()),
                        ProjectBillsExcelExporter.ExcelCell.currency(inv.getSgstAmount()),
                        ProjectBillsExcelExporter.ExcelCell.currency(inv.getIgstAmount()),
                        ProjectBillsExcelExporter.ExcelCell.currency(tot),
                        ProjectBillsExcelExporter.ExcelCell.currency(paid),
                        ProjectBillsExcelExporter.ExcelCell.currency(out),
                        ProjectBillsExcelExporter.ExcelCell.str(inv.getStatus())
                ));
            }
            sheet3Rows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.bold("TOTAL"),
                    ProjectBillsExcelExporter.ExcelCell.bold(projectInvoices.size() + " invoice(s)"),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invTotal),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invPaid),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invOut)
            ));
        }

        byte[] workbookBytes = projectBillsExcelExporter.buildWorkbook(List.of(
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Project Bills",
                        List.of(22.0, 20.0, 14.0, 20.0, 28.0, 20.0, 16.0, 16.0, 16.0, 18.0, 20.0, 14.0, 32.0, 18.0),
                        sheet1Rows
                ),
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Vendor Summary",
                        List.of(28.0, 22.0, 14.0, 18.0, 14.0, 18.0, 18.0),
                        sheet2Rows
                ),
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Client GST Invoices",
                        List.of(20.0, 14.0, 14.0, 16.0, 14.0, 14.0, 14.0, 18.0, 16.0, 16.0, 16.0),
                        sheet3Rows
                )
        ));

        String safeBase = (project.getProjectReference() != null && !project.getProjectReference().isBlank()
                ? project.getProjectReference()
                : project.getName())
                .replaceAll("[^a-zA-Z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
        if (safeBase.isEmpty()) safeBase = "Project";
        String filename = safeBase + "_Bills.xlsx";

        return new ProjectBillsExportResult(filename, workbookBytes);
    }

    // ==========================================
    // 10. Studio-Wide Finance Statement Excel (.xlsx) Export
    // ==========================================

    @Transactional(readOnly = true)
    public ProjectBillsExportResult exportStudioFinanceStatementExcel(Authentication auth) {
        if (!canExportProjectBills(auth)) {
            throw new AccessDeniedException("Only studio administrators, project managers, or finance staff can export finance statements");
        }

        List<BillApprovalEntity> allBills = billRepository.findAll().stream()
                .sorted(Comparator.comparing(BillApprovalEntity::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toList());
        List<CashSettlementEntity> allCash = cashSettlementRepository != null
                ? cashSettlementRepository.findAllByOrderByCreatedAtDesc()
                : List.of();
        List<InvoiceEntity> allInvoices = invoiceRepository != null
                ? invoiceRepository.findAll().stream()
                        .sorted(Comparator.comparing(InvoiceEntity::getIssueDate, Comparator.nullsLast(Comparator.reverseOrder())))
                        .collect(Collectors.toList())
                : List.of();

        Map<String, String> clientNameByKey = new HashMap<>();
        for (ClientEntity c : clientRepository.findAll()) {
            String nm = c.getFullName() != null ? c.getFullName() : c.getClientReference();
            if (c.getId() != null) clientNameByKey.put(c.getId().toString().toLowerCase(Locale.ROOT), nm);
            if (c.getClientReference() != null) clientNameByKey.put(c.getClientReference().toLowerCase(Locale.ROOT), nm);
        }

        Map<String, String> vendorNameByKey = new HashMap<>();
        for (VendorEntity v : vendorRepository.findAll()) {
            String nm = v.getBusinessName() != null ? v.getBusinessName() : v.getVendorReference();
            if (v.getId() != null) vendorNameByKey.put(v.getId().toString().toLowerCase(Locale.ROOT), nm);
            if (v.getVendorReference() != null) vendorNameByKey.put(v.getVendorReference().toLowerCase(Locale.ROOT), nm);
        }

        Map<String, String> projectNameByKey = new HashMap<>();
        for (OperationalProjectEntity p : projectRepository.findAll()) {
            String nm = p.getName() != null ? p.getName() : p.getProjectReference();
            if (p.getId() != null) projectNameByKey.put(p.getId().toString().toLowerCase(Locale.ROOT), nm);
            if (p.getProjectReference() != null) projectNameByKey.put(p.getProjectReference().toLowerCase(Locale.ROOT), nm);
        }

        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();
        int year = today.getYear();
        String fyLabel = "FY " + year + "-" + String.format("%02d", (year + 1) % 100);

        BigDecimal settledTotal = BigDecimal.ZERO;
        BigDecimal pendingVendorTotal = BigDecimal.ZERO;
        BigDecimal overdueVendorTotal = BigDecimal.ZERO;
        BigDecimal pendingClientFundingTotal = BigDecimal.ZERO;

        // 12-month aggregates: [receivables, payables, collections, payments]
        BigDecimal[][] monthly = new BigDecimal[12][4];
        for (int m = 0; m < 12; m++) {
            for (int k = 0; k < 4; k++) monthly[m][k] = BigDecimal.ZERO;
        }

        // Ageing buckets: 0: 0-7d, 1: 8-30d, 2: 31-60d, 3: >60d -> [payAmt, payCount, recAmt, recCount]
        BigDecimal[] payableBucketAmt = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        long[] payableBucketCnt = {0, 0, 0, 0};
        BigDecimal[] recBucketAmt = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        long[] recBucketCnt = {0, 0, 0, 0};

        java.time.format.DateTimeFormatter dateFmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd");
        java.time.format.DateTimeFormatter tsFmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

        List<List<ProjectBillsExcelExporter.ExcelCell>> billRegisterRows = new ArrayList<>();
        BigDecimal billsSumAmount = BigDecimal.ZERO;
        BigDecimal billsSumPaid = BigDecimal.ZERO;
        BigDecimal billsSumBal = BigDecimal.ZERO;

        for (BillApprovalEntity b : allBills) {
            BigDecimal amt = b.getAmount() != null ? b.getAmount() : BigDecimal.ZERO;
            boolean settled = isBillSettledStatus(b.getStatus());
            BigDecimal paid = (b.getPaidAmount() != null && b.getPaidAmount().compareTo(BigDecimal.ZERO) > 0)
                    ? b.getPaidAmount()
                    : (settled ? amt : BigDecimal.ZERO);
            BigDecimal bal = amt.subtract(paid).max(BigDecimal.ZERO);

            billsSumAmount = billsSumAmount.add(amt);
            billsSumPaid = billsSumPaid.add(paid);
            billsSumBal = billsSumBal.add(bal);

            LocalDate billDate = b.getCreatedAt() != null ? b.getCreatedAt().toLocalDate() : today;
            int monthIdx = (billDate.getYear() == year) ? (billDate.getMonthValue() - 1) : -1;
            long ageDays = Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(billDate, today));

            if (settled) {
                settledTotal = settledTotal.add(paid);
                if (monthIdx >= 0) {
                    monthly[monthIdx][2] = monthly[monthIdx][2].add(paid);
                    monthly[monthIdx][3] = monthly[monthIdx][3].add(paid);
                }
            } else {
                pendingVendorTotal = pendingVendorTotal.add(amt);
                if (ageDays > 30) overdueVendorTotal = overdueVendorTotal.add(amt);
                if (monthIdx >= 0) monthly[monthIdx][1] = monthly[monthIdx][1].add(amt);
                int bIdx = ageDays <= 7 ? 0 : (ageDays <= 30 ? 1 : (ageDays <= 60 ? 2 : 3));
                payableBucketAmt[bIdx] = payableBucketAmt[bIdx].add(amt);
                payableBucketCnt[bIdx]++;

                if (b.getClientId() != null && !b.getClientId().isBlank()) {
                    pendingClientFundingTotal = pendingClientFundingTotal.add(amt);
                    if (monthIdx >= 0) monthly[monthIdx][0] = monthly[monthIdx][0].add(amt);
                    recBucketAmt[bIdx] = recBucketAmt[bIdx].add(amt);
                    recBucketCnt[bIdx]++;
                }
            }

            String cName = b.getClientId() != null
                    ? clientNameByKey.getOrDefault(b.getClientId().toLowerCase(Locale.ROOT), b.getClientId())
                    : "Direct / General";
            String pName = b.getProjectId() != null
                    ? projectNameByKey.getOrDefault(b.getProjectId().toLowerCase(Locale.ROOT), b.getProjectId())
                    : "GENERAL";
            String vName = b.getVendorId() != null
                    ? vendorNameByKey.getOrDefault(b.getVendorId().toLowerCase(Locale.ROOT), b.getVendorId())
                    : "Vendor";

            billRegisterRows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.str(b.getBillId()),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getInvoiceNumber() != null ? b.getInvoiceNumber() : b.getBillId()),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getCreatedAt() != null ? b.getCreatedAt().format(dateFmt) : ""),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getBillType() != null ? b.getBillType() : "VENDOR_TO_STUDIO"),
                    ProjectBillsExcelExporter.ExcelCell.str(cName),
                    ProjectBillsExcelExporter.ExcelCell.str(pName),
                    ProjectBillsExcelExporter.ExcelCell.str(vName),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getTradeCategory() != null ? b.getTradeCategory() : "-"),
                    ProjectBillsExcelExporter.ExcelCell.currency(amt),
                    ProjectBillsExcelExporter.ExcelCell.currency(paid),
                    ProjectBillsExcelExporter.ExcelCell.currency(bal),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getStatus()),
                    ProjectBillsExcelExporter.ExcelCell.num(ageDays),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getPaymentProofUtr() != null && !b.getPaymentProofUtr().isBlank() ? b.getPaymentProofUtr() : "-"),
                    ProjectBillsExcelExporter.ExcelCell.str(b.getDisputeReason() != null && !b.getDisputeReason().isBlank() ? b.getDisputeReason() : "-")
            ));
        }

        // Open Client GST Invoices reconciliation
        BigDecimal invoiceReceivables = BigDecimal.ZERO;
        BigDecimal overdueInvoiceReceivables = BigDecimal.ZERO;
        List<List<ProjectBillsExcelExporter.ExcelCell>> invoiceRows = new ArrayList<>();
        BigDecimal invSubSum = BigDecimal.ZERO;
        BigDecimal invGstSum = BigDecimal.ZERO;
        BigDecimal invTotSum = BigDecimal.ZERO;
        BigDecimal invPaidSum = BigDecimal.ZERO;
        BigDecimal invOutSum = BigDecimal.ZERO;

        for (InvoiceEntity inv : allInvoices) {
            BigDecimal tot = inv.getTotalAmount() != null ? inv.getTotalAmount() : BigDecimal.ZERO;
            BigDecimal paid = inv.getPaidAmount() != null ? inv.getPaidAmount() : BigDecimal.ZERO;
            BigDecimal out = tot.subtract(paid).max(BigDecimal.ZERO);
            BigDecimal cgst = inv.getCgstAmount() != null ? inv.getCgstAmount() : BigDecimal.ZERO;
            BigDecimal sgst = inv.getSgstAmount() != null ? inv.getSgstAmount() : BigDecimal.ZERO;
            BigDecimal igst = inv.getIgstAmount() != null ? inv.getIgstAmount() : BigDecimal.ZERO;
            BigDecimal gst = cgst.add(sgst).add(igst);
            BigDecimal sub = inv.getSubtotal() != null ? inv.getSubtotal() : BigDecimal.ZERO;

            invSubSum = invSubSum.add(sub);
            invGstSum = invGstSum.add(gst);
            invTotSum = invTotSum.add(tot);
            invPaidSum = invPaidSum.add(paid);
            invOutSum = invOutSum.add(out);

            if ("ISSUED".equalsIgnoreCase(inv.getStatus()) || "PARTIALLY_PAID".equalsIgnoreCase(inv.getStatus())) {
                invoiceReceivables = invoiceReceivables.add(out);
                if (inv.getDueDate() != null && inv.getDueDate().isBefore(today)) {
                    overdueInvoiceReceivables = overdueInvoiceReceivables.add(out);
                }
            }

            String cName = inv.getClient() != null && inv.getClient().getFullName() != null
                    ? inv.getClient().getFullName()
                    : "-";
            String pName = inv.getProjectId() != null
                    ? projectNameByKey.getOrDefault(inv.getProjectId().toLowerCase(Locale.ROOT), inv.getProjectId())
                    : "General";

            invoiceRows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.str(inv.getInvoiceNumber()),
                    ProjectBillsExcelExporter.ExcelCell.str(inv.getIssueDate() != null ? inv.getIssueDate().toString() : ""),
                    ProjectBillsExcelExporter.ExcelCell.str(inv.getDueDate() != null ? inv.getDueDate().toString() : ""),
                    ProjectBillsExcelExporter.ExcelCell.str(cName),
                    ProjectBillsExcelExporter.ExcelCell.str(pName),
                    ProjectBillsExcelExporter.ExcelCell.currency(sub),
                    ProjectBillsExcelExporter.ExcelCell.currency(cgst),
                    ProjectBillsExcelExporter.ExcelCell.currency(sgst),
                    ProjectBillsExcelExporter.ExcelCell.currency(igst),
                    ProjectBillsExcelExporter.ExcelCell.currency(tot),
                    ProjectBillsExcelExporter.ExcelCell.currency(paid),
                    ProjectBillsExcelExporter.ExcelCell.currency(out),
                    ProjectBillsExcelExporter.ExcelCell.str(inv.getStatus())
            ));
        }

        // Cash Settlements reconciliation
        long verifiedCashCount = 0;
        long disputedCashCount = 0;
        BigDecimal cashCollections = BigDecimal.ZERO;
        BigDecimal cashTotalAll = BigDecimal.ZERO;
        List<List<ProjectBillsExcelExporter.ExcelCell>> cashRows = new ArrayList<>();

        for (CashSettlementEntity cs : allCash) {
            BigDecimal amt = cs.getAmount() != null ? cs.getAmount() : BigDecimal.ZERO;
            cashTotalAll = cashTotalAll.add(amt);
            String st = cs.getFinanceApprovalStatus() != null ? cs.getFinanceApprovalStatus().toUpperCase(Locale.ROOT) : "";
            String cpSt = cs.getCounterpartyStatus() != null ? cs.getCounterpartyStatus().toUpperCase(Locale.ROOT) : "";
            int mIdx = (cs.getCreatedAt() != null && cs.getCreatedAt().getYear() == year)
                    ? (cs.getCreatedAt().getMonthValue() - 1) : -1;

            if (st.contains("VERIFIED") || st.contains("SETTLED") || "APPROVED".equals(st)) {
                verifiedCashCount++;
                cashCollections = cashCollections.add(amt);
                if (mIdx >= 0) monthly[mIdx][3] = monthly[mIdx][3].add(amt);
            } else if (st.contains("DISPUT") || st.contains("REJECT") || cpSt.contains("DISPUT") || cpSt.contains("REJECT")) {
                disputedCashCount++;
            } else if (mIdx >= 0) {
                monthly[mIdx][1] = monthly[mIdx][1].add(amt);
            }

            String cpKey = cs.getCounterpartyId() != null ? cs.getCounterpartyId().toLowerCase(Locale.ROOT) : "";
            String cpName = vendorNameByKey.getOrDefault(cpKey, clientNameByKey.getOrDefault(cpKey, cs.getCounterpartyId()));
            String pName = cs.getProjectId() != null
                    ? projectNameByKey.getOrDefault(cs.getProjectId().toLowerCase(Locale.ROOT), cs.getProjectId())
                    : "-";

            cashRows.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getSettlementRef()),
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getCreatedAt() != null ? cs.getCreatedAt().format(dateFmt) : ""),
                    ProjectBillsExcelExporter.ExcelCell.str(cpName),
                    ProjectBillsExcelExporter.ExcelCell.str(pName),
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getSitePurpose() != null ? cs.getSitePurpose() : "-"),
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getReceiptReference() != null ? cs.getReceiptReference() : "-"),
                    ProjectBillsExcelExporter.ExcelCell.currency(amt),
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getCounterpartyStatus()),
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getFinanceApprovalStatus()),
                    ProjectBillsExcelExporter.ExcelCell.str(cs.getFinanceApprovedAt() != null ? cs.getFinanceApprovedAt().format(dateFmt) : "-")
            ));
        }

        BigDecimal totalReceivables = invoiceReceivables.compareTo(BigDecimal.ZERO) > 0
                ? invoiceReceivables
                : pendingClientFundingTotal;
        BigDecimal totalDisbursed = settledTotal.add(cashCollections);
        BigDecimal netPosition = totalReceivables.subtract(pendingVendorTotal);

        // Build Sheet 1: Financial Summary (matching and improving upon CA Audit Summary layout)
        List<List<ProjectBillsExcelExporter.ExcelCell>> s1 = new ArrayList<>();
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.title("ArcheOn Design Studio — Studio Financial Reconciliation Statement")));
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.subtitle("Management Receivables, Contractor Payables, Verified Payouts & Ageing Audit")));
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.label("Reporting Period"), ProjectBillsExcelExporter.ExcelCell.str(fyLabel)));
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.label("Generated By"), ProjectBillsExcelExporter.ExcelCell.str(auth.getName())));
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.label("Generated Timestamp"), ProjectBillsExcelExporter.ExcelCell.str(now.format(tsFmt))));
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.label("Statement Year"), ProjectBillsExcelExporter.ExcelCell.num(year)));
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.label("Currency"), ProjectBillsExcelExporter.ExcelCell.str("INR (₹)")));
        s1.add(List.of());

        // Section 1: Financial Position Summary
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.section("Section 1 · Executive Financial Position")));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Financial Position Metric"),
                ProjectBillsExcelExporter.ExcelCell.header("Amount / Count (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Category"),
                ProjectBillsExcelExporter.ExcelCell.header("Operational Context")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.str("Total Client Receivables"),
                ProjectBillsExcelExporter.ExcelCell.currency(totalReceivables),
                ProjectBillsExcelExporter.ExcelCell.str("Receivable"),
                ProjectBillsExcelExporter.ExcelCell.str("Open client invoices & pending client-funded project bills")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.str("Overdue Receivables"),
                ProjectBillsExcelExporter.ExcelCell.currency(overdueInvoiceReceivables),
                ProjectBillsExcelExporter.ExcelCell.str("Risk Alert"),
                ProjectBillsExcelExporter.ExcelCell.str("Client invoices past due date")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.str("Total Vendor Payables (Pending Bills)"),
                ProjectBillsExcelExporter.ExcelCell.currency(pendingVendorTotal),
                ProjectBillsExcelExporter.ExcelCell.str("Payable"),
                ProjectBillsExcelExporter.ExcelCell.str("Unsettled trade partner / contractor bills")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.str("Overdue Vendor Payables (>30 Days)"),
                ProjectBillsExcelExporter.ExcelCell.currency(overdueVendorTotal),
                ProjectBillsExcelExporter.ExcelCell.str("Risk Alert"),
                ProjectBillsExcelExporter.ExcelCell.str("Pending contractor bills older than 30 days")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.str("Settled Project Bills & Collections"),
                ProjectBillsExcelExporter.ExcelCell.currency(settledTotal),
                ProjectBillsExcelExporter.ExcelCell.str("Settled"),
                ProjectBillsExcelExporter.ExcelCell.str("Online / Cash settled project bills")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.str("Verified Two-Party Cash Settlements"),
                ProjectBillsExcelExporter.ExcelCell.currency(cashCollections),
                ProjectBillsExcelExporter.ExcelCell.str("Settled Cash"),
                ProjectBillsExcelExporter.ExcelCell.str(verifiedCashCount + " verified / " + disputedCashCount + " disputed")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.bold("TOTAL DISBURSED PAYMENTS (ONLINE + CASH)"),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(totalDisbursed),
                ProjectBillsExcelExporter.ExcelCell.bold("Outflow Total"),
                ProjectBillsExcelExporter.ExcelCell.bold("Settled bills + verified cash disbursements")
        ));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.bold("NET POSITION (RECEIVABLES - PAYABLES)"),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(netPosition),
                ProjectBillsExcelExporter.ExcelCell.bold("Net Balance"),
                ProjectBillsExcelExporter.ExcelCell.bold("Client receivables minus pending vendor payables")
        ));
        s1.add(List.of());

        // Section 2: Monthly Financial Trends
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.section("Section 2 · Monthly Cash-Flow & Settlement Trends (" + year + ")")));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Month"),
                ProjectBillsExcelExporter.ExcelCell.header("Client Receivables (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Pending Payables (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Settled Collections (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Verified Payouts (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Net Settled Flow (INR)")
        ));
        BigDecimal[] mTot = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (int m = 0; m < 12; m++) {
            String mName = java.time.Month.of(m + 1).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);
            for (int k = 0; k < 4; k++) mTot[k] = mTot[k].add(monthly[m][k]);
            s1.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.str(mName),
                    ProjectBillsExcelExporter.ExcelCell.currency(monthly[m][0]),
                    ProjectBillsExcelExporter.ExcelCell.currency(monthly[m][1]),
                    ProjectBillsExcelExporter.ExcelCell.currency(monthly[m][2]),
                    ProjectBillsExcelExporter.ExcelCell.currency(monthly[m][3]),
                    ProjectBillsExcelExporter.ExcelCell.currency(monthly[m][0].subtract(monthly[m][1]))
            ));
        }
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.bold("TOTAL (" + year + ")"),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(mTot[0]),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(mTot[1]),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(mTot[2]),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(mTot[3]),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(mTot[0].subtract(mTot[1]))
        ));
        s1.add(List.of());

        // Section 3: Ageing Risk Buckets
        s1.add(List.of(ProjectBillsExcelExporter.ExcelCell.section("Section 3 · Pending Bills Ageing Breakdown")));
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Ageing Bucket"),
                ProjectBillsExcelExporter.ExcelCell.header("Vendor Payables (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Payable Bills"),
                ProjectBillsExcelExporter.ExcelCell.header("Client-Funded Receivables (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Receivable Bills")
        ));
        String[] bucketLabels = {"Current (0 - 7 Days)", "8 - 30 Days", "31 - 60 Days", "Over 60 Days"};
        BigDecimal payBucketSum = BigDecimal.ZERO;
        BigDecimal recBucketSum = BigDecimal.ZERO;
        long payCntSum = 0;
        long recCntSum = 0;
        for (int i = 0; i < 4; i++) {
            payBucketSum = payBucketSum.add(payableBucketAmt[i]);
            recBucketSum = recBucketSum.add(recBucketAmt[i]);
            payCntSum += payableBucketCnt[i];
            recCntSum += recBucketCnt[i];
            s1.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.str(bucketLabels[i]),
                    ProjectBillsExcelExporter.ExcelCell.currency(payableBucketAmt[i]),
                    ProjectBillsExcelExporter.ExcelCell.num(payableBucketCnt[i]),
                    ProjectBillsExcelExporter.ExcelCell.currency(recBucketAmt[i]),
                    ProjectBillsExcelExporter.ExcelCell.num(recBucketCnt[i])
            ));
        }
        s1.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.bold("TOTAL PENDING"),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(payBucketSum),
                ProjectBillsExcelExporter.ExcelCell.bold(payCntSum + " bill(s)"),
                ProjectBillsExcelExporter.ExcelCell.boldCurrency(recBucketSum),
                ProjectBillsExcelExporter.ExcelCell.bold(recCntSum + " bill(s)")
        ));

        // Build Sheet 2: Project Bills Register
        List<List<ProjectBillsExcelExporter.ExcelCell>> s2 = new ArrayList<>();
        s2.add(List.of(ProjectBillsExcelExporter.ExcelCell.title("ArcheOn Design Studio — Project Bills Register")));
        s2.add(List.of(ProjectBillsExcelExporter.ExcelCell.subtitle("All recorded project & contractor bills across clients and vendors")));
        s2.add(List.of());
        s2.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Bill ID"),
                ProjectBillsExcelExporter.ExcelCell.header("Invoice No."),
                ProjectBillsExcelExporter.ExcelCell.header("Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Bill Type"),
                ProjectBillsExcelExporter.ExcelCell.header("Client Name"),
                ProjectBillsExcelExporter.ExcelCell.header("Project Name"),
                ProjectBillsExcelExporter.ExcelCell.header("Vendor / Trade Partner"),
                ProjectBillsExcelExporter.ExcelCell.header("Trade Category"),
                ProjectBillsExcelExporter.ExcelCell.header("Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Paid Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Balance (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Status"),
                ProjectBillsExcelExporter.ExcelCell.header("Age (Days)"),
                ProjectBillsExcelExporter.ExcelCell.header("UTR / Proof Ref"),
                ProjectBillsExcelExporter.ExcelCell.header("Description / Notes")
        ));
        if (billRegisterRows.isEmpty()) {
            s2.add(List.of(ProjectBillsExcelExporter.ExcelCell.str("No project bills recorded yet.")));
        } else {
            s2.addAll(billRegisterRows);
            s2.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.bold("TOTAL"),
                    ProjectBillsExcelExporter.ExcelCell.bold(allBills.size() + " bill(s)"),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(billsSumAmount),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(billsSumPaid),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(billsSumBal)
            ));
        }

        // Build Sheet 3: Client GST Invoices
        List<List<ProjectBillsExcelExporter.ExcelCell>> s3 = new ArrayList<>();
        s3.add(List.of(ProjectBillsExcelExporter.ExcelCell.title("ArcheOn Design Studio — Client GST Invoices")));
        s3.add(List.of(ProjectBillsExcelExporter.ExcelCell.subtitle("Tax invoices issued to clients with CGST / SGST / IGST breakdown")));
        s3.add(List.of());
        s3.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Invoice Number"),
                ProjectBillsExcelExporter.ExcelCell.header("Issue Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Due Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Client Name"),
                ProjectBillsExcelExporter.ExcelCell.header("Project"),
                ProjectBillsExcelExporter.ExcelCell.header("Subtotal (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("CGST (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("SGST (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("IGST (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Total Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Paid Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Outstanding (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Status")
        ));
        if (invoiceRows.isEmpty()) {
            s3.add(List.of(ProjectBillsExcelExporter.ExcelCell.str("No client GST invoices recorded yet.")));
        } else {
            s3.addAll(invoiceRows);
            s3.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.bold("TOTAL"),
                    ProjectBillsExcelExporter.ExcelCell.bold(allInvoices.size() + " invoice(s)"),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invSubSum),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invTotSum),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invPaidSum),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(invOutSum)
            ));
        }

        // Build Sheet 4: Cash Settlements
        List<List<ProjectBillsExcelExporter.ExcelCell>> s4 = new ArrayList<>();
        s4.add(List.of(ProjectBillsExcelExporter.ExcelCell.title("ArcheOn Design Studio — Two-Party Cash Settlements")));
        s4.add(List.of(ProjectBillsExcelExporter.ExcelCell.subtitle("Dual-acknowledged on-site cash payments and finance approvals")));
        s4.add(List.of());
        s4.add(List.of(
                ProjectBillsExcelExporter.ExcelCell.header("Settlement Ref"),
                ProjectBillsExcelExporter.ExcelCell.header("Date"),
                ProjectBillsExcelExporter.ExcelCell.header("Counterparty"),
                ProjectBillsExcelExporter.ExcelCell.header("Project"),
                ProjectBillsExcelExporter.ExcelCell.header("Site / Purpose"),
                ProjectBillsExcelExporter.ExcelCell.header("Receipt Ref"),
                ProjectBillsExcelExporter.ExcelCell.header("Amount (INR)"),
                ProjectBillsExcelExporter.ExcelCell.header("Counterparty Status"),
                ProjectBillsExcelExporter.ExcelCell.header("Finance Approval"),
                ProjectBillsExcelExporter.ExcelCell.header("Approved Date")
        ));
        if (cashRows.isEmpty()) {
            s4.add(List.of(ProjectBillsExcelExporter.ExcelCell.str("No cash settlements recorded yet.")));
        } else {
            s4.addAll(cashRows);
            s4.add(List.of(
                    ProjectBillsExcelExporter.ExcelCell.bold("TOTAL"),
                    ProjectBillsExcelExporter.ExcelCell.bold(allCash.size() + " record(s)"),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.bold(""),
                    ProjectBillsExcelExporter.ExcelCell.boldCurrency(cashTotalAll)
            ));
        }

        byte[] workbookBytes = projectBillsExcelExporter.buildWorkbook(List.of(
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Financial Summary",
                        List.of(38.0, 22.0, 20.0, 24.0, 22.0, 22.0),
                        s1
                ),
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Project Bills Register",
                        List.of(22.0, 18.0, 13.0, 18.0, 24.0, 24.0, 26.0, 18.0, 16.0, 16.0, 16.0, 18.0, 12.0, 18.0, 32.0),
                        s2
                ),
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Client GST Invoices",
                        List.of(20.0, 13.0, 13.0, 24.0, 24.0, 16.0, 14.0, 14.0, 14.0, 18.0, 16.0, 16.0, 16.0),
                        s3
                ),
                new ProjectBillsExcelExporter.ExcelSheet(
                        "Cash Settlements",
                        List.of(20.0, 13.0, 24.0, 24.0, 28.0, 18.0, 16.0, 24.0, 24.0, 14.0),
                        s4
                )
        ));

        String filename = "ArcheOn_Studio_Finance_Statement_" + today + ".xlsx";
        return new ProjectBillsExportResult(filename, workbookBytes);
    }
}
