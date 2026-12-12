package com.webui.backend.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.webui.backend.model.BillApprovalEntity;
import com.webui.backend.model.ClientEntity;
import com.webui.backend.model.OperationalProjectEntity;
import com.webui.backend.model.VendorEntity;
import com.webui.backend.repository.AuditEventRepository;
import com.webui.backend.repository.BillApprovalRepository;
import com.webui.backend.repository.ClientRepository;
import com.webui.backend.repository.OperationalProjectRepository;
import com.webui.backend.repository.VendorPaymentMethodRepository;
import com.webui.backend.repository.VendorRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public class BillUploadAndPaymentMethodRegressionTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClientRepository clientRepository;

    @Autowired
    private VendorRepository vendorRepository;

    @Autowired
    private OperationalProjectRepository projectRepository;

    @Autowired
    private BillApprovalRepository billApprovalRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private VendorPaymentMethodRepository paymentMethodRepository;

    private String createdBillId;
    private UUID createdProjectId;
    private UUID createdClientId;
    private UUID createdVendorId;

    @AfterEach
    void cleanup() {
        if (createdBillId != null) {
            billApprovalRepository.findByBillId(createdBillId).ifPresent(billApprovalRepository::delete);
            createdBillId = null;
        }
        if (createdProjectId != null) {
            projectRepository.findById(createdProjectId).ifPresent(projectRepository::delete);
            createdProjectId = null;
        }
        if (createdVendorId != null) {
            paymentMethodRepository.findByVendorId(createdVendorId).ifPresent(paymentMethodRepository::delete);
            vendorRepository.findById(createdVendorId).ifPresent(vendorRepository::delete);
            createdVendorId = null;
        }
        if (createdClientId != null) {
            clientRepository.findById(createdClientId).ifPresent(clientRepository::delete);
            createdClientId = null;
        }
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void submitBillWithLargeBase64PhotoAndPaymentProofSucceeds() throws Exception {
        ClientEntity client = clientRepository.save(ClientEntity.builder()
                .clientReference("CLI-REG-" + System.currentTimeMillis())
                .fullName("Regression Client")
                .email("reg-cli@example.com")
                .phone("+919999999901")
                .build());
        createdClientId = client.getId();

        VendorEntity vendor = vendorRepository.save(VendorEntity.builder()
                .vendorReference("VEN-REG-" + System.currentTimeMillis())
                .businessName("Regression Plumbing")
                .contactPerson("Plumber")
                .email("reg-ven@example.com")
                .phone("+919999999902")
                .category("PLUMBING")
                .build());
        createdVendorId = vendor.getId();

        OperationalProjectEntity project = projectRepository.save(OperationalProjectEntity.builder()
                .projectReference("OPR-REG-" + System.currentTimeMillis())
                .name("INDIA Gate 2")
                .clientId(client.getId())
                .projectType("RESIDENTIAL_ARCHITECTURE")
                .status("EXECUTION")
                .contractValue(new BigDecimal("1000000.00"))
                .build());
        createdProjectId = project.getId();

        String largeBillPhotoDataUrl = "data:image/jpeg;base64," + "A".repeat(320_000);

        MvcResult createResult = mockMvc.perform(post("/api/billing/bills")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "clientId", client.getId().toString(),
                                "projectId", project.getId().toString(),
                                "vendorId", vendor.getVendorReference(),
                                "amount", 50000,
                                "tradeCategory", "PLUMBING",
                                "invoiceNumber", "INV-REG-500",
                                "billPhotoUrl", largeBillPhotoDataUrl
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.billId").exists())
                .andReturn();

        createdBillId = objectMapper.readTree(createResult.getResponse().getContentAsString())
                .get("billId").asText();

        String largeProofDataUrl = "data:image/png;base64," + "B".repeat(120_000);
        mockMvc.perform(post("/api/billing/bills/" + createdBillId + "/payment-proof")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "paymentProofUrl", largeProofDataUrl
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID_ONLINE"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void saveVendorPaymentMethodWithNullBankNameAndLargeQrCodeSucceeds() throws Exception {
        VendorEntity vendor = vendorRepository.save(VendorEntity.builder()
                .vendorReference("VEN-VPM-" + System.currentTimeMillis())
                .businessName("UPI Only Vendor")
                .contactPerson("Payee")
                .email("upi-ven@example.com")
                .phone("+919999999903")
                .category("OTHER")
                .build());
        createdVendorId = vendor.getId();

        String qrDataUrl = "data:image/png;base64," + "Q".repeat(60_000);

        mockMvc.perform(put("/api/vendor-payment-methods/vendor/" + vendor.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "accountHolderName", "UPI Only Vendor",
                                "upiId", "vendor@okaxis",
                                "qrCodeUrl", qrDataUrl
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.upiId").value("vendor@okaxis"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void exportProjectBillsExcelGeneratesValidXlsxScopedToProject() throws Exception {
        ClientEntity client = clientRepository.save(ClientEntity.builder()
                .clientReference("CLI-XLS-" + System.currentTimeMillis())
                .fullName("Excel Test Client")
                .email("xls-cli-" + System.currentTimeMillis() + "@example.com")
                .phone("+919999999911")
                .build());
        createdClientId = client.getId();

        VendorEntity vendor = vendorRepository.save(VendorEntity.builder()
                .vendorReference("VEN-XLS-" + System.currentTimeMillis())
                .businessName("Monolith Millwork Studio")
                .contactPerson("Artisan Lead")
                .email("xls-ven-" + System.currentTimeMillis() + "@example.com")
                .phone("+919999999912")
                .category("CARPENTRY")
                .build());
        createdVendorId = vendor.getId();

        OperationalProjectEntity project = projectRepository.save(OperationalProjectEntity.builder()
                .projectReference("OPR-XLS-" + System.currentTimeMillis())
                .name("Monolith Pavilion")
                .projectType("RESIDENTIAL_ARCHITECTURE")
                .clientId(client.getId())
                .status("IN_PROGRESS")
                .contractValue(new BigDecimal("2500000.00"))
                .build());
        createdProjectId = project.getId();

        String targetBillId = "BILL-XLS-IN-" + System.currentTimeMillis();
        String otherBillId = "BILL-XLS-OUT-" + System.currentTimeMillis();
        try {
            billApprovalRepository.save(BillApprovalEntity.builder()
                    .billId(targetBillId)
                    .invoiceNumber("INV-PAV-01")
                    .amount(new BigDecimal("75000.00"))
                    .paidAmount(new BigDecimal("25000.00"))
                    .currency("INR")
                    .vendorId(vendor.getVendorReference())
                    .clientId(client.getId().toString())
                    .projectId(project.getId().toString())
                    .initiatorId("admin")
                    .tradeCategory("CARPENTRY")
                    .status("PENDING")
                    .build());

            billApprovalRepository.save(BillApprovalEntity.builder()
                    .billId(otherBillId)
                    .invoiceNumber("INV-OTHER-99")
                    .amount(new BigDecimal("99000.00"))
                    .currency("INR")
                    .vendorId(vendor.getVendorReference())
                    .clientId(client.getId().toString())
                    .projectId(UUID.randomUUID().toString())
                    .initiatorId("admin")
                    .tradeCategory("ELECTRICAL")
                    .status("PAID_ONLINE")
                    .build());

            MvcResult res = mockMvc.perform(get("/api/billing/project/" + project.getId() + "/bills/export"))
                    .andExpect(status().isOk())
                    .andReturn();

            assertTrue(res.getResponse().getContentType().contains("spreadsheetml.sheet"));
            String disposition = res.getResponse().getHeader("Content-Disposition");
            assertNotNull(disposition);
            assertTrue(disposition.contains(".xlsx"));

            byte[] bytes = res.getResponse().getContentAsByteArray();
            assertTrue(bytes.length > 0);

            Map<String, String> entries = new HashMap<>();
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    entries.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
                }
            }

            assertTrue(entries.containsKey("[Content_Types].xml"));
            assertTrue(entries.containsKey("xl/workbook.xml"));
            assertTrue(entries.containsKey("xl/styles.xml"));
            assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"));
            assertTrue(entries.containsKey("xl/worksheets/sheet2.xml"));
            assertTrue(entries.containsKey("xl/worksheets/sheet3.xml"));

            String sheet1 = entries.get("xl/worksheets/sheet1.xml");
            assertTrue(sheet1.contains("Monolith Pavilion"));
            assertTrue(sheet1.contains("INV-PAV-01"));
            assertTrue(sheet1.contains("Monolith Millwork Studio"));
            assertTrue(sheet1.contains("75000.00"));
            assertFalse(sheet1.contains("INV-OTHER-99"));

            // Client role must be forbidden from admin Excel export
            mockMvc.perform(get("/api/billing/project/" + project.getId() + "/bills/export")
                            .with(SecurityMockMvcRequestPostProcessors.user("client_user").roles("CLIENT")))
                    .andExpect(status().isForbidden());
        } finally {
            billApprovalRepository.findByBillId(targetBillId).ifPresent(billApprovalRepository::delete);
            billApprovalRepository.findByBillId(otherBillId).ifPresent(billApprovalRepository::delete);
        }
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void adminSubmitDirectVendorBillWithoutClientSucceeds() throws Exception {
        VendorEntity vendor = vendorRepository.save(VendorEntity.builder()
                .vendorReference("VEN-BILL-" + System.currentTimeMillis())
                .businessName("Direct Billed Vendor")
                .contactPerson("Contact")
                .email("direct-ven-" + System.currentTimeMillis() + "@example.com")
                .phone("+919999999922")
                .category("ELECTRICAL")
                .build());
        createdVendorId = vendor.getId();

        MvcResult result = mockMvc.perform(post("/api/billing/bills")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "vendorId", vendor.getVendorReference(),
                                "billType", "STUDIO_TO_VENDOR",
                                "amount", 12500,
                                "tradeCategory", "ELECTRICAL",
                                "invoiceNumber", "VEN-BILL-01"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.vendorId").value(vendor.getVendorReference()))
                .andExpect(jsonPath("$.billType").value("STUDIO_TO_VENDOR"))
                .andExpect(jsonPath("$.projectId").value("GENERAL"))
                .andReturn();

        createdBillId = objectMapper.readTree(result.getResponse().getContentAsString()).get("billId").asText();
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void notifyClientBillsViaWhatsAppIncludesOnlyPendingBillsAndSupportsBillId() throws Exception {
        ClientEntity client = clientRepository.save(ClientEntity.builder()
                .clientReference("CLI-WA-" + System.currentTimeMillis())
                .fullName("WhatsApp Notify Client")
                .email("wa-cli-" + System.currentTimeMillis() + "@example.com")
                .phone("+919820012345")
                .build());
        createdClientId = client.getId();

        OperationalProjectEntity project = projectRepository.save(OperationalProjectEntity.builder()
                .projectReference("OPR-WA-" + System.currentTimeMillis())
                .name("WA Courtyard")
                .projectType("RESIDENTIAL_ARCHITECTURE")
                .clientId(client.getId())
                .status("IN_PROGRESS")
                .build());
        createdProjectId = project.getId();

        String pendingBillId = "BILL-WA-PEND-" + System.currentTimeMillis();
        String paidBillId = "BILL-WA-PAID-" + System.currentTimeMillis();
        try {
            billApprovalRepository.save(BillApprovalEntity.builder()
                    .billId(pendingBillId)
                    .invoiceNumber("INV-WA-PENDING")
                    .amount(new BigDecimal("40000.00"))
                    .paidAmount(new BigDecimal("10000.00"))
                    .currency("INR")
                    .vendorId("VND-WA")
                    .clientId(client.getId().toString())
                    .projectId(project.getId().toString())
                    .initiatorId("admin")
                    .status("PENDING")
                    .build());

            billApprovalRepository.save(BillApprovalEntity.builder()
                    .billId(paidBillId)
                    .invoiceNumber("INV-WA-PAID")
                    .amount(new BigDecimal("25000.00"))
                    .paidAmount(new BigDecimal("25000.00"))
                    .currency("INR")
                    .vendorId("VND-WA")
                    .clientId(client.getId().toString())
                    .projectId(project.getId().toString())
                    .initiatorId("admin")
                    .status("PAID_ONLINE")
                    .build());

            MvcResult res = mockMvc.perform(post("/api/billing/notify-whatsapp")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "clientId", client.getId().toString(),
                                    "billId", pendingBillId
                            ))))
                    .andExpect(status().isOk())
                    .andReturn();

            var arr = objectMapper.readTree(res.getResponse().getContentAsString());
            assertEquals(1, arr.size());
            var item = arr.get(0);
            assertEquals(1, item.get("billCount").asInt());
            assertEquals(0, new BigDecimal("30000.00").compareTo(item.get("totalOutstanding").decimalValue()));
            assertTrue(item.get("whatsappMessage").asText().contains("INV-WA-PENDING"));
            assertFalse(item.get("whatsappMessage").asText().contains("INV-WA-PAID"));
            assertTrue(item.get("whatsappLink").asText().startsWith("https://wa.me/919820012345?text="));
        } finally {
            billApprovalRepository.findByBillId(pendingBillId).ifPresent(billApprovalRepository::delete);
            billApprovalRepository.findByBillId(paidBillId).ifPresent(billApprovalRepository::delete);
        }
    }

    @Test
    @WithMockUser(username = "vendor_submitter", roles = {"VENDOR"})
    void vendorSubmittingBillForClientGeneratesAdminWhatsAppNotificationAndAudit() throws Exception {
        ClientEntity client = clientRepository.save(ClientEntity.builder()
                .clientReference("CLI-VW-" + System.currentTimeMillis())
                .fullName("Rohan Verma")
                .email("vw-cli-" + System.currentTimeMillis() + "@example.com")
                .phone("+919820055555")
                .build());
        createdClientId = client.getId();

        VendorEntity vendor = vendorRepository.save(VendorEntity.builder()
                .vendorReference("VEN-VW-" + System.currentTimeMillis())
                .businessName("Apex Stonecraft")
                .contactPerson("Suresh")
                .email("vw-ven-" + System.currentTimeMillis() + "@example.com")
                .phone("+919820066666")
                .category("MASONRY")
                .build());
        createdVendorId = vendor.getId();

        OperationalProjectEntity project = projectRepository.save(OperationalProjectEntity.builder()
                .projectReference("OPR-VW-" + System.currentTimeMillis())
                .name("Verma Courtyard Residence")
                .projectType("RESIDENTIAL_ARCHITECTURE")
                .clientId(client.getId())
                .status("IN_PROGRESS")
                .build());
        createdProjectId = project.getId();

        MvcResult res = mockMvc.perform(post("/api/billing/bills")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", project.getId().toString(),
                                "clientId", client.getId().toString(),
                                "vendorId", vendor.getVendorReference(),
                                "amount", 54000,
                                "tradeCategory", "MASONRY",
                                "invoiceNumber", "VEN-STONE-09"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();

        var json = objectMapper.readTree(res.getResponse().getContentAsString());
        createdBillId = json.get("billId").asText();

        assertFalse(json.path("adminWhatsappPhone").asText().isBlank());
        assertTrue(json.path("adminWhatsappLink").asText().startsWith("https://wa.me/"));
        String adminMsg = json.path("adminWhatsappMessage").asText();
        assertTrue(adminMsg.contains("Apex Stonecraft"));
        assertTrue(adminMsg.contains("Rohan Verma"));
        assertTrue(adminMsg.contains("Verma Courtyard Residence"));
        assertTrue(adminMsg.contains("VEN-STONE-09"));

        assertTrue(auditEventRepository.findAll().stream()
                .anyMatch(a -> "ADMIN_WHATSAPP_VENDOR_BILL_ALERT".equals(a.getAction())
                        && createdBillId.equals(a.getEntityId())));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void exportStudioFinanceStatementExcelGeneratesFourFormattedSheets() throws Exception {
        MvcResult res = mockMvc.perform(get("/api/billing/finance-statement/export"))
                .andExpect(status().isOk())
                .andReturn();

        assertTrue(res.getResponse().getContentType().contains("spreadsheetml.sheet"));
        String disposition = res.getResponse().getHeader("Content-Disposition");
        assertNotNull(disposition);
        assertTrue(disposition.contains(".xlsx"));

        byte[] bytes = res.getResponse().getContentAsByteArray();
        Map<String, String> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }

        assertTrue(entries.containsKey("xl/workbook.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet2.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet3.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet4.xml"));

        String workbook = entries.get("xl/workbook.xml");
        assertTrue(workbook.contains("Financial Summary"));
        assertTrue(workbook.contains("Project Bills Register"));
        assertTrue(workbook.contains("Client GST Invoices"));
        assertTrue(workbook.contains("Cash Settlements"));

        String sheet1 = entries.get("xl/worksheets/sheet1.xml");
        assertTrue(sheet1.contains("Studio Financial Reconciliation Statement"));
        assertTrue(sheet1.contains("Section 1"));
        assertTrue(sheet1.contains("Section 2"));
        assertTrue(sheet1.contains("Section 3"));

        mockMvc.perform(get("/api/billing/finance-statement/export")
                        .with(SecurityMockMvcRequestPostProcessors.user("client_user").roles("CLIENT")))
                .andExpect(status().isForbidden());
    }
}
