package com.webui.backend.service;

import com.webui.backend.model.BillApprovalEntity;
import com.webui.backend.model.ClientEntity;
import com.webui.backend.model.InvoiceEntity;
import com.webui.backend.model.InvoiceItemEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class InvoicePdfGeneratorServiceTest {

    private final InvoicePdfGeneratorService service = new InvoicePdfGeneratorService();

    @Test
    @DisplayName("Generate single-page A4 Tax Invoice PDF with letterhead background and verify exact details")
    void testGenerateInvoicePdf() throws Exception {
        ClientEntity client = ClientEntity.builder()
                .id(UUID.randomUUID())
                .fullName("Mr. Aarav Mehta")
                .location("Flat 402, Signature Heights, Civil Lines, Nagpur, Maharashtra")
                .email("aarav.mehta@example.com")
                .build();

        InvoiceEntity invoice = InvoiceEntity.builder()
                .id(UUID.randomUUID())
                .invoiceNumber("INV-2026-0004")
                .client(client)
                .issueDate(LocalDate.of(2026, 11, 30))
                .dueDate(LocalDate.of(2026, 12, 15))
                .subtotal(new BigDecimal("300000.00"))
                .cgstRate(new BigDecimal("9.00"))
                .cgstAmount(new BigDecimal("27000.00"))
                .sgstRate(new BigDecimal("9.00"))
                .sgstAmount(new BigDecimal("27000.00"))
                .totalAmount(new BigDecimal("354000.00"))
                .paidAmount(new BigDecimal("150000.00"))
                .status("PARTIALLY_PAID")
                .sacCode("998321")
                .studioGstin("27DKEPB7908B1ZH")
                .notes("Concept Design & Turnkey Mobilisation Retainer")
                .items(List.of(
                        InvoiceItemEntity.builder()
                                .description("Concept Design & Turnkey Mobilisation Retainer")
                                .quantity(BigDecimal.ONE)
                                .unitRate(new BigDecimal("300000.00"))
                                .taxableAmount(new BigDecimal("300000.00"))
                                .build()
                ))
                .build();

        byte[] pdf = service.generateInvoicePdf(invoice);
        assertNotNull(pdf);
        assertTrue(pdf.length > 5000, "PDF should contain letterhead image and be substantial");

        String pdfString = new String(pdf, StandardCharsets.ISO_8859_1);
        assertTrue(pdfString.startsWith("%PDF-1.4"), "Must have standard PDF header");
        assertTrue(pdfString.contains("/Count 1"), "Must strictly be a single page");

        // Verify Firm details
        assertTrue(pdfString.contains("ARCHEON DESIGN STUDIO"));
        assertTrue(pdfString.contains("Ar. Mandar Bhalekar"));
        assertTrue(pdfString.contains("Plot No. 90, Krishna-Kunj, Opposite Aaji-Aajoba Park"));
        assertTrue(pdfString.contains("+91-9834653481"));
        assertTrue(pdfString.contains("mbs.archeonds@gmail.com"));
        assertTrue(pdfString.contains("27DKEPB7908B1ZH"));

        // Verify Firm Bank Details
        assertTrue(pdfString.contains("50200120750011"));
        assertTrue(pdfString.contains("HDFC BANK"));
        assertTrue(pdfString.contains("HDFC0000102"));
        assertTrue(pdfString.contains("SHIVAJI NAGAR"));

        // Verify Client Details
        assertTrue(pdfString.contains("Mr. Aarav Mehta"));
        assertTrue(pdfString.contains("Civil Lines, Nagpur"));

        // Verify Bill calculations
        assertTrue(pdfString.contains("3,00,000.00"));
        assertTrue(pdfString.contains("3,54,000.00"));
        assertTrue(pdfString.contains("1,50,000.00"));
        assertTrue(pdfString.contains("2,04,000.00"));

        // Save to target for manual verification
        File out = new File("target/sample_tax_invoice.pdf");
        out.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(pdf);
        }
        assertTrue(out.exists());
    }

    @Test
    @DisplayName("When client address is absent, display only client name without null or undefined")
    void testClientWithoutAddress() {
        ClientEntity client = ClientEntity.builder()
                .id(UUID.randomUUID())
                .fullName("Priya Sharma")
                .location(null)
                .build();

        InvoiceEntity invoice = InvoiceEntity.builder()
                .id(UUID.randomUUID())
                .invoiceNumber("INV-2026-0005")
                .client(client)
                .subtotal(new BigDecimal("50000.00"))
                .totalAmount(new BigDecimal("59000.00"))
                .paidAmount(BigDecimal.ZERO)
                .status("ISSUED")
                .build();

        byte[] pdf = service.generateInvoicePdf(invoice);
        String pdfString = new String(pdf, StandardCharsets.ISO_8859_1);

        assertTrue(pdfString.contains("Priya Sharma"));
        assertFalse(pdfString.contains("null"));
        assertFalse(pdfString.contains("undefined"));
    }

    @Test
    @DisplayName("Generate single-page A4 PDF for contractor/studio bill voucher with dynamic client address")
    void testGenerateBillPdf() {
        BillApprovalEntity bill = BillApprovalEntity.builder()
                .id(42L)
                .billId("BILL-2026-0042")
                .invoiceNumber("INV-BILL-0042")
                .tradeCategory("Carpentry & Millwork")
                .disputeReason("Master bedroom wardrobe carcass installation")
                .amount(new BigDecimal("125000.00"))
                .paidAmount(new BigDecimal("50000.00"))
                .status("APPROVED")
                .build();

        byte[] pdf = service.generateBillPdf(bill, "Stellar Joinery", "Rohan Kulkarni", "14 Residency Road, Sadar, Nagpur");
        String pdfString = new String(pdf, StandardCharsets.ISO_8859_1);

        assertTrue(pdfString.startsWith("%PDF-1.4"));
        assertTrue(pdfString.contains("/Count 1"));
        assertTrue(pdfString.contains("Rohan Kulkarni"));
        assertTrue(pdfString.contains("14 Residency Road, Sadar, Nagpur"));
        assertTrue(pdfString.contains("50200120750011"));
        assertTrue(pdfString.contains("HDFC0000102"));
        assertTrue(pdfString.contains("1,25,000.00"));
        assertTrue(pdfString.contains("75,000.00"));
    }
}
