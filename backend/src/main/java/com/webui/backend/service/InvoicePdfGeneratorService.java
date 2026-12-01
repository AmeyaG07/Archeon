package com.webui.backend.service;

import com.webui.backend.model.BillApprovalEntity;
import com.webui.backend.model.ClientEntity;
import com.webui.backend.model.InvoiceEntity;
import com.webui.backend.model.InvoiceItemEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Slf4j
@Service
public class InvoicePdfGeneratorService {

    // Exact Firm Details
    private static final String FIRM_NAME = "ARCHEON DESIGN STUDIO";
    private static final String PRINCIPAL_ARCHITECT = "Ar. Mandar Bhalekar";
    private static final String FIRM_ADDRESS = "Plot No. 90, Krishna-Kunj, Opposite Aaji-Aajoba Park, Deendayal Nagar, Nagpur, Maharashtra - 440022.";
    private static final String FIRM_CONTACT = "+91-9834653481";
    private static final String FIRM_EMAIL = "mbs.archeonds@gmail.com";
    private static final String FIRM_GSTIN = "27DKEPB7908B1ZH";

    // Exact Firm Bank Details
    private static final String BANK_ACCOUNT_NAME = "ARCHEON DESIGN STUDIO";
    private static final String BANK_NAME = "HDFC BANK";
    private static final String BANK_ACCOUNT_NUMBER = "50200120750011";
    private static final String BANK_IFSC = "HDFC0000102";
    private static final String BANK_BRANCH = "SHIVAJI NAGAR";

    // A4 Portrait Dimensions (points) & Safe Layout Bounds
    private static final float PAGE_WIDTH = 595f;
    private static final float PAGE_HEIGHT = 842f;
    private static final float MARGIN_LEFT = 48f;
    private static final float MARGIN_RIGHT = 547f;
    private static final float CONTENT_WIDTH = MARGIN_RIGHT - MARGIN_LEFT;
    // Start safely below curved top letterhead banner (which ends by y ~ 665 on left)
    private static final float CONTENT_START_Y = 648f;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final Charset WIN_ANSI = Charset.forName("windows-1252");

    private final byte[] letterheadBytes;
    private final int letterheadWidth;
    private final int letterheadHeight;

    public InvoicePdfGeneratorService() {
        byte[] loadedBytes = null;
        int w = 723;
        int h = 1024;
        try {
            ClassPathResource resource = new ClassPathResource("assets/archeon-letterhead.jpg");
            if (resource.exists()) {
                try (InputStream is = resource.getInputStream()) {
                    loadedBytes = is.readAllBytes();
                }
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(loadedBytes));
                if (img != null) {
                    w = img.getWidth();
                    h = img.getHeight();
                }
            } else {
                log.warn("Letterhead asset assets/archeon-letterhead.jpg not found on classpath; falling back to vector styling.");
            }
        } catch (Exception e) {
            log.warn("Failed to load assets/archeon-letterhead.jpg: {}", e.getMessage());
            loadedBytes = null;
        }
        this.letterheadBytes = loadedBytes;
        this.letterheadWidth = w;
        this.letterheadHeight = h;
    }

    /**
     * Generates a single-page A4 Tax Invoice PDF on the official ArcheOn Design Studio letterhead.
     */
    public byte[] generateInvoicePdf(InvoiceEntity invoice) {
        ClientEntity client = invoice.getClient();
        String clientName = client != null && isValidText(client.getFullName())
                ? client.getFullName().trim()
                : "Valued Client";
        String clientAddress = client != null ? sanitizeOptionalText(client.getLocation()) : null;
        String clientGstin = sanitizeOptionalText(invoice.getClientGstin());

        // Consolidate line items into a single compact entry while preserving all calculations
        List<InvoiceItemEntity> items = invoice.getItems();
        String description = buildSingleInvoiceDescription(invoice, items);
        BigDecimal subtotal = safeMoney(invoice.getSubtotal());
        BigDecimal cgst = safeMoney(invoice.getCgstAmount());
        BigDecimal sgst = safeMoney(invoice.getSgstAmount());
        BigDecimal igst = safeMoney(invoice.getIgstAmount());
        BigDecimal cgstRate = safeMoney(invoice.getCgstRate());
        BigDecimal sgstRate = safeMoney(invoice.getSgstRate());
        BigDecimal igstRate = safeMoney(invoice.getIgstRate());
        BigDecimal grandTotal = safeMoney(invoice.getTotalAmount());
        BigDecimal paidAmount = safeMoney(invoice.getPaidAmount());
        BigDecimal outstanding = invoice.getOutstandingAmount() != null
                ? safeMoney(invoice.getOutstandingAmount())
                : grandTotal.subtract(paidAmount).max(BigDecimal.ZERO);

        String qtyPct = buildQtyAndPctText(items, cgstRate.add(sgstRate).add(igstRate));
        BigDecimal singleRate = (items != null && items.size() == 1 && items.get(0).getUnitRate() != null)
                ? items.get(0).getUnitRate()
                : subtotal;

        String docNumber = isValidText(invoice.getInvoiceNumber()) ? invoice.getInvoiceNumber() : String.valueOf(invoice.getId());
        String issueDate = invoice.getIssueDate() != null ? invoice.getIssueDate().format(DATE_FMT) : LocalDate.now().format(DATE_FMT);
        String dueDate = invoice.getDueDate() != null ? invoice.getDueDate().format(DATE_FMT) : null;
        String status = formatStatus(invoice.getStatus());
        String sacCode = isValidText(invoice.getSacCode()) ? invoice.getSacCode().trim() : "998321";

        return renderSinglePageInvoicePdf(
                "TAX INVOICE",
                "Invoice No: " + docNumber,
                issueDate,
                dueDate,
                status,
                sacCode,
                clientName,
                clientAddress,
                clientGstin,
                description,
                qtyPct,
                singleRate,
                subtotal,
                cgstRate,
                cgst,
                sgstRate,
                sgst,
                igstRate,
                igst,
                grandTotal,
                paidAmount,
                outstanding
        );
    }

    /**
     * Generates a single-page A4 Tax Invoice / Bill PDF for a contractor or studio bill voucher.
     */
    public byte[] generateBillPdf(BillApprovalEntity bill, String vendorName, String clientName) {
        return generateBillPdf(bill, vendorName, clientName, null);
    }

    /**
     * Generates a single-page A4 Tax Invoice / Bill PDF with dynamically retrieved client address.
     */
    public byte[] generateBillPdf(BillApprovalEntity bill, String vendorName, String clientName, String clientAddress) {
        String safeClientName = isValidText(clientName) ? clientName.trim() : "Valued Client";
        String safeClientAddress = sanitizeOptionalText(clientAddress);

        String cleanVendor = isValidText(vendorName)
                ? ("ARCHEON_DESIGN_STUDIO".equalsIgnoreCase(vendorName) ? "ArcheOn Design Studio" : vendorName.trim())
                : "Studio Partner";
        String trade = isValidText(bill.getTradeCategory()) ? bill.getTradeCategory().trim() : "Architectural & Design Services";
        String notes = sanitizeOptionalText(bill.getDisputeReason());

        StringBuilder descBuilder = new StringBuilder();
        descBuilder.append(cleanVendor).append(" - ").append(trade);
        if (notes != null) {
            descBuilder.append(" (").append(notes).append(")");
        }

        BigDecimal gross = safeMoney(bill.getAmount());
        BigDecimal paid = safeMoney(bill.getPaidAmount());
        BigDecimal outstanding = gross.subtract(paid).max(BigDecimal.ZERO);

        String docNumber = isValidText(bill.getInvoiceNumber())
                ? bill.getInvoiceNumber()
                : (isValidText(bill.getBillId()) ? bill.getBillId() : String.valueOf(bill.getId()));
        String issueDate = bill.getCreatedAt() != null
                ? bill.getCreatedAt().toLocalDate().format(DATE_FMT)
                : LocalDate.now().format(DATE_FMT);
        String status = formatStatus(bill.getStatus());

        return renderSinglePageInvoicePdf(
                "TAX INVOICE",
                "Bill No: " + docNumber,
                issueDate,
                null,
                status,
                "998321",
                safeClientName,
                safeClientAddress,
                null,
                descBuilder.toString(),
                "1 (100%)",
                gross,
                gross,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                gross,
                paid,
                outstanding
        );
    }

    private byte[] renderSinglePageInvoicePdf(
            String documentTitle,
            String documentNumberLabel,
            String issueDate,
            String dueDate,
            String status,
            String sacCode,
            String clientName,
            String clientAddress,
            String clientGstin,
            String workDescription,
            String qtyPctText,
            BigDecimal rate,
            BigDecimal subtotal,
            BigDecimal cgstRate,
            BigDecimal cgstAmount,
            BigDecimal sgstRate,
            BigDecimal sgstAmount,
            BigDecimal igstRate,
            BigDecimal igstAmount,
            BigDecimal grandTotal,
            BigDecimal paidAmount,
            BigDecimal outstandingAmount
    ) {
        try {
            StringBuilder s = new StringBuilder();

            // 0. Draw official A4 letterhead background image
            if (letterheadBytes != null) {
                s.append("q\n");
                s.append(String.format(Locale.US, "%.2f 0 0 %.2f 0 0 cm\n", PAGE_WIDTH, PAGE_HEIGHT));
                s.append("/Im1 Do\n");
                s.append("Q\n");
            } else {
                // Clean cream fallback page + dark header band if letterhead image is unavailable
                fillRect(s, 0, 0, PAGE_WIDTH, PAGE_HEIGHT, 0.945f, 0.925f, 0.914f);
                fillRect(s, 0, 740, PAGE_WIDTH, 102, 0.090f, 0.086f, 0.078f);
                drawText(s, "/F2", 18, MARGIN_LEFT, 785, FIRM_NAME, 0.96f, 0.93f, 0.86f);
                fillRect(s, 0, 0, PAGE_WIDTH, 44, 0.090f, 0.086f, 0.078f);
                drawText(s, "/F1", 8.5f, MARGIN_LEFT, 18, FIRM_EMAIL + "  |  www.archeonds.com", 0.92f, 0.89f, 0.84f);
            }

            float y = CONTENT_START_Y;

            // =========================================================================
            // A. LETTERHEAD HEADER & INVOICE METADATA
            // =========================================================================
            drawText(s, "/F2", 13.5f, MARGIN_LEFT, y, FIRM_NAME, 0.090f, 0.090f, 0.090f);
            drawRightText(s, "/F2", 13.5f, MARGIN_RIGHT, y, documentTitle, 0.090f, 0.090f, 0.090f);

            y -= 15f;
            drawText(s, "/F2", 8.5f, MARGIN_LEFT, y, "Principal Architect: " + PRINCIPAL_ARCHITECT, 0.553f, 0.431f, 0.239f);
            drawRightText(s, "/F2", 9f, MARGIN_RIGHT, y, documentNumberLabel, 0.090f, 0.090f, 0.090f);

            y -= 12f;
            drawText(s, "/F1", 8f, MARGIN_LEFT, y, "SAC Code: " + sacCode + "  |  State: Maharashtra (27)", 0.310f, 0.294f, 0.271f);
            String dateMeta = dueDate != null ? ("Issue Date: " + issueDate + "  |  Due: " + dueDate) : ("Issue Date: " + issueDate);
            drawRightText(s, "/F1", 8f, MARGIN_RIGHT, y, dateMeta, 0.310f, 0.294f, 0.271f);

            y -= 11f;
            drawRightText(s, "/F2", 8f, MARGIN_RIGHT, y, "Status: " + status, 0.553f, 0.431f, 0.239f);

            y -= 9f;
            drawLine(s, MARGIN_LEFT, y, MARGIN_RIGHT, y, 0.8f, 0.776f, 0.655f, 0.475f);

            // =========================================================================
            // B. FIRM ADDRESS
            // =========================================================================
            y -= 14f;
            drawText(s, "/F2", 7.5f, MARGIN_LEFT, y, "FIRM ADDRESS & CONTACT DETAILS", 0.553f, 0.431f, 0.239f);
            y -= 12f;
            drawText(s, "/F1", 8.2f, MARGIN_LEFT, y, FIRM_ADDRESS, 0.090f, 0.090f, 0.090f);
            y -= 11.5f;
            drawText(s, "/F1", 8.2f, MARGIN_LEFT, y,
                    "Contact: " + FIRM_CONTACT + "   |   Email: " + FIRM_EMAIL + "   |   GSTIN: " + FIRM_GSTIN,
                    0.310f, 0.294f, 0.271f);

            y -= 9f;
            drawLine(s, MARGIN_LEFT, y, MARGIN_RIGHT, y, 0.5f, 0.847f, 0.839f, 0.816f);

            // =========================================================================
            // C. CLIENT DETAILS (Dynamically fetched; if no address in DB -> only name)
            // =========================================================================
            y -= 14f;
            drawText(s, "/F2", 7.5f, MARGIN_LEFT, y, "BILLED TO", 0.553f, 0.431f, 0.239f);
            y -= 13f;
            drawText(s, "/F2", 10.2f, MARGIN_LEFT, y, clientName, 0.090f, 0.090f, 0.090f);

            if (clientAddress != null) {
                List<String> addrLines = wrapText(clientAddress, 88, 2);
                for (String addrLine : addrLines) {
                    y -= 11.5f;
                    drawText(s, "/F1", 8.5f, MARGIN_LEFT, y, addrLine, 0.250f, 0.235f, 0.215f);
                }
            }
            if (clientGstin != null) {
                y -= 11.5f;
                drawText(s, "/F1", 8.2f, MARGIN_LEFT, y, "Client GSTIN: " + clientGstin, 0.310f, 0.294f, 0.271f);
            }

            // =========================================================================
            // D. BILL BREAKDOWN (Strictly ONE entry per invoice + GST & Payment Summary)
            // =========================================================================
            y -= 18f;
            drawText(s, "/F2", 7.5f, MARGIN_LEFT, y, "BILL BREAKDOWN", 0.553f, 0.431f, 0.239f);
            y -= 6f;

            // Table Header Bar
            float tableHeaderH = 20f;
            float tableHeaderBottom = y - tableHeaderH;
            fillRect(s, MARGIN_LEFT, tableHeaderBottom, CONTENT_WIDTH, tableHeaderH, 0.118f, 0.110f, 0.102f);

            float colDescX = MARGIN_LEFT + 8f;
            float colQtyRight = MARGIN_LEFT + 305f;
            float colRateRight = MARGIN_LEFT + 402f;
            float colAmtRight = MARGIN_RIGHT - 8f;

            float headerTextY = tableHeaderBottom + 6.5f;
            drawText(s, "/F2", 7.8f, colDescX, headerTextY, "DESCRIPTION OF WORK / SERVICE", 0.96f, 0.94f, 0.90f);
            drawRightText(s, "/F2", 7.8f, colQtyRight, headerTextY, "QTY / TAX %", 0.96f, 0.94f, 0.90f);
            drawRightText(s, "/F2", 7.8f, colRateRight, headerTextY, "RATE (INR)", 0.96f, 0.94f, 0.90f);
            drawRightText(s, "/F2", 7.8f, colAmtRight, headerTextY, "AMOUNT (INR)", 0.96f, 0.94f, 0.90f);

            // Single Table Row
            List<String> descLines = wrapText(workDescription, 46, 3);
            float rowH = Math.max(28f, 14f + descLines.size() * 11.5f);
            float rowBottom = tableHeaderBottom - rowH;
            fillStrokeRect(s, MARGIN_LEFT, rowBottom, CONTENT_WIDTH, rowH,
                    0.992f, 0.988f, 0.980f,
                    0.835f, 0.824f, 0.792f, 0.6f);

            float descY = tableHeaderBottom - 13.5f;
            for (String line : descLines) {
                drawText(s, "/F1", 8.5f, colDescX, descY, line, 0.090f, 0.090f, 0.090f);
                descY -= 11.5f;
            }

            float rowNumY = tableHeaderBottom - 15f;
            drawRightText(s, "/F1", 8.5f, colQtyRight, rowNumY, qtyPctText, 0.250f, 0.235f, 0.215f);
            drawRightText(s, "/F1", 8.5f, colRateRight, rowNumY, formatInrAmount(rate), 0.090f, 0.090f, 0.090f);
            drawRightText(s, "/F2", 8.5f, colAmtRight, rowNumY, formatInrAmount(subtotal), 0.090f, 0.090f, 0.090f);

            // Totals & GST Summary Box (right-aligned card with solid cream-white fill for sharp readability)
            boolean hasCgstSgst = cgstAmount.compareTo(BigDecimal.ZERO) > 0 || cgstRate.compareTo(BigDecimal.ZERO) > 0;
            boolean hasIgst = !hasCgstSgst && (igstAmount.compareTo(BigDecimal.ZERO) > 0 || igstRate.compareTo(BigDecimal.ZERO) > 0);
            int summaryLines = 4 + (hasCgstSgst ? 2 : (hasIgst ? 1 : 0)); // Subtotal + GST rows + GrandTotal + Paid + Outstanding
            float summaryBoxW = 248f;
            float summaryBoxX = MARGIN_RIGHT - summaryBoxW;
            float summaryBoxH = 16f + summaryLines * 14.5f;
            float summaryBoxTop = rowBottom - 10f;
            float summaryBoxBottom = summaryBoxTop - summaryBoxH;

            fillStrokeRect(s, summaryBoxX, summaryBoxBottom, summaryBoxW, summaryBoxH,
                    0.988f, 0.980f, 0.969f,
                    0.835f, 0.824f, 0.792f, 0.6f);

            float sumLabelX = summaryBoxX + 12f;
            float sumValRightX = MARGIN_RIGHT - 10f;
            float sumY = summaryBoxTop - 15f;

            drawText(s, "/F1", 8.5f, sumLabelX, sumY, "Subtotal", 0.310f, 0.294f, 0.271f);
            drawRightText(s, "/F1", 8.5f, sumValRightX, sumY, "Rs. " + formatInrAmount(subtotal), 0.090f, 0.090f, 0.090f);
            sumY -= 14f;

            if (hasCgstSgst) {
                drawText(s, "/F1", 8.5f, sumLabelX, sumY, "CGST (" + formatRate(cgstRate) + "%)", 0.310f, 0.294f, 0.271f);
                drawRightText(s, "/F1", 8.5f, sumValRightX, sumY, "Rs. " + formatInrAmount(cgstAmount), 0.090f, 0.090f, 0.090f);
                sumY -= 14f;

                drawText(s, "/F1", 8.5f, sumLabelX, sumY, "SGST (" + formatRate(sgstRate) + "%)", 0.310f, 0.294f, 0.271f);
                drawRightText(s, "/F1", 8.5f, sumValRightX, sumY, "Rs. " + formatInrAmount(sgstAmount), 0.090f, 0.090f, 0.090f);
                sumY -= 14f;
            } else if (hasIgst) {
                drawText(s, "/F1", 8.5f, sumLabelX, sumY, "IGST (" + formatRate(igstRate) + "%)", 0.310f, 0.294f, 0.271f);
                drawRightText(s, "/F1", 8.5f, sumValRightX, sumY, "Rs. " + formatInrAmount(igstAmount), 0.090f, 0.090f, 0.090f);
                sumY -= 14f;
            }

            drawLine(s, sumLabelX, sumY + 9.5f, sumValRightX, sumY + 9.5f, 0.6f, 0.776f, 0.655f, 0.475f);
            drawText(s, "/F2", 9.5f, sumLabelX, sumY - 1f, "Grand Total", 0.090f, 0.090f, 0.090f);
            drawRightText(s, "/F2", 9.5f, sumValRightX, sumY - 1f, "Rs. " + formatInrAmount(grandTotal), 0.090f, 0.090f, 0.090f);
            sumY -= 16f;

            drawText(s, "/F1", 8.5f, sumLabelX, sumY, "Amount Paid", 0.176f, 0.416f, 0.310f);
            drawRightText(s, "/F1", 8.5f, sumValRightX, sumY, "Rs. " + formatInrAmount(paidAmount), 0.176f, 0.416f, 0.310f);
            sumY -= 14f;

            drawText(s, "/F2", 8.8f, sumLabelX, sumY, "Outstanding Balance", 0.553f, 0.431f, 0.239f);
            drawRightText(s, "/F2", 8.8f, sumValRightX, sumY, "Rs. " + formatInrAmount(outstandingAmount), 0.553f, 0.431f, 0.239f);

            // =========================================================================
            // E. FIRM BANK DETAILS (Positioned below breakdown, safely above footer)
            // =========================================================================
            float bankBoxH = 68f;
            float bankBoxTop = Math.min(summaryBoxBottom - 16f, 224f);
            if (bankBoxTop - bankBoxH < 110f) {
                bankBoxTop = Math.min(summaryBoxBottom - 10f, 110f + bankBoxH);
            }
            float bankBoxBottom = bankBoxTop - bankBoxH;

            fillStrokeRect(s, MARGIN_LEFT, bankBoxBottom, CONTENT_WIDTH, bankBoxH,
                    0.988f, 0.980f, 0.969f,
                    0.776f, 0.655f, 0.475f, 0.8f);

            drawText(s, "/F2", 7.8f, MARGIN_LEFT + 12f, bankBoxTop - 15f,
                    "FIRM BANK DETAILS", 0.553f, 0.431f, 0.239f);

            float col1LabelX = MARGIN_LEFT + 12f;
            float col1ValX = MARGIN_LEFT + 92f;
            float col2LabelX = MARGIN_LEFT + 275f;
            float col2ValX = MARGIN_LEFT + 365f;

            float bRow1 = bankBoxTop - 30f;
            float bRow2 = bankBoxTop - 44f;
            float bRow3 = bankBoxTop - 58f;

            drawText(s, "/F1", 8.2f, col1LabelX, bRow1, "Account Name:", 0.310f, 0.294f, 0.271f);
            drawText(s, "/F2", 8.2f, col1ValX, bRow1, BANK_ACCOUNT_NAME, 0.090f, 0.090f, 0.090f);
            drawText(s, "/F1", 8.2f, col2LabelX, bRow1, "Account Number:", 0.310f, 0.294f, 0.271f);
            drawText(s, "/F2", 8.5f, col2ValX, bRow1, BANK_ACCOUNT_NUMBER, 0.090f, 0.090f, 0.090f);

            drawText(s, "/F1", 8.2f, col1LabelX, bRow2, "Bank Name:", 0.310f, 0.294f, 0.271f);
            drawText(s, "/F2", 8.2f, col1ValX, bRow2, BANK_NAME, 0.090f, 0.090f, 0.090f);
            drawText(s, "/F1", 8.2f, col2LabelX, bRow2, "IFSC Code:", 0.310f, 0.294f, 0.271f);
            drawText(s, "/F2", 8.5f, col2ValX, bRow2, BANK_IFSC, 0.090f, 0.090f, 0.090f);

            drawText(s, "/F1", 8.2f, col1LabelX, bRow3, "Branch:", 0.310f, 0.294f, 0.271f);
            drawText(s, "/F2", 8.2f, col1ValX, bRow3, BANK_BRANCH, 0.090f, 0.090f, 0.090f);

            // =========================================================================
            // F. AUTHORISED SIGNATORY & STATUTORY FOOTER NOTE (Above letterhead bar)
            // =========================================================================
            drawText(s, "/F1", 7.3f, MARGIN_LEFT, 82f,
                    "Electronically generated Tax Invoice pursuant to Section 31 of the CGST Act, 2017.",
                    0.35f, 0.33f, 0.30f);
            drawRightText(s, "/F2", 8.2f, MARGIN_RIGHT, 89f, "For " + FIRM_NAME, 0.090f, 0.090f, 0.090f);
            drawRightText(s, "/F1", 7.5f, MARGIN_RIGHT, 78f, PRINCIPAL_ARCHITECT + " (Principal Architect)", 0.553f, 0.431f, 0.239f);

            byte[] contentBytes = s.toString().getBytes(WIN_ANSI);
            return assemblePdf(contentBytes);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to generate single-page A4 invoice PDF", e);
        }
    }

    private String buildSingleInvoiceDescription(InvoiceEntity invoice, List<InvoiceItemEntity> items) {
        if (items == null || items.isEmpty()) {
            String notes = sanitizeOptionalText(invoice.getNotes());
            return notes != null ? notes : "Architectural & Design Services";
        }
        if (items.size() == 1) {
            String d = sanitizeOptionalText(items.get(0).getDescription());
            return d != null ? d : "Architectural & Design Services";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            String d = sanitizeOptionalText(items.get(i).getDescription());
            if (d == null) continue;
            if (!sb.isEmpty()) sb.append(" + ");
            sb.append(d);
        }
        return sb.isEmpty() ? "Architectural & Design Services" : sb.toString();
    }

    private String buildQtyAndPctText(List<InvoiceItemEntity> items, BigDecimal totalTaxRate) {
        String qtyStr = "1";
        if (items != null && items.size() == 1 && items.get(0).getQuantity() != null) {
            BigDecimal q = items.get(0).getQuantity().stripTrailingZeros();
            qtyStr = q.scale() <= 0 ? q.toPlainString() : q.setScale(1, RoundingMode.HALF_UP).toPlainString();
        }
        if (totalTaxRate != null && totalTaxRate.compareTo(BigDecimal.ZERO) > 0) {
            return qtyStr + " / " + formatRate(totalTaxRate) + "%";
        }
        return qtyStr + " / 0%";
    }

    private byte[] assemblePdf(byte[] contentBytes) throws IOException {
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        pdf.write("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));
        pdf.write(new byte[]{(byte) '%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});

        List<Long> offsets = new ArrayList<>();

        // 1: Catalog
        offsets.add((long) pdf.size());
        pdf.write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".getBytes(StandardCharsets.US_ASCII));

        // 2: Pages (single A4 page enforced)
        offsets.add((long) pdf.size());
        pdf.write("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n".getBytes(StandardCharsets.US_ASCII));

        // 3: Page
        offsets.add((long) pdf.size());
        String xObjectEntry = letterheadBytes != null ? " /XObject << /Im1 8 0 R >>" : "";
        String pageObj = String.format(Locale.US,
                "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.0f %.0f] /Contents 4 0 R /Resources << /Font << /F1 5 0 R /F2 6 0 R /F3 7 0 R >>%s >> >>\nendobj\n",
                PAGE_WIDTH, PAGE_HEIGHT, xObjectEntry);
        pdf.write(pageObj.getBytes(StandardCharsets.US_ASCII));

        // 4: Content Stream
        offsets.add((long) pdf.size());
        pdf.write(("4 0 obj\n<< /Length " + contentBytes.length + " >>\nstream\n").getBytes(StandardCharsets.US_ASCII));
        pdf.write(contentBytes);
        pdf.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));

        // 5: Font Regular (Helvetica)
        offsets.add((long) pdf.size());
        pdf.write("5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));

        // 6: Font Bold (Helvetica-Bold)
        offsets.add((long) pdf.size());
        pdf.write("6 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));

        // 7: Font Italic (Helvetica-Oblique)
        offsets.add((long) pdf.size());
        pdf.write("7 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Oblique /Encoding /WinAnsiEncoding >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));

        // 8: Letterhead JPEG XObject (if loaded)
        if (letterheadBytes != null) {
            offsets.add((long) pdf.size());
            String imgHeader = String.format(Locale.US,
                    "8 0 obj\n<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length %d >>\nstream\n",
                    letterheadWidth, letterheadHeight, letterheadBytes.length);
            pdf.write(imgHeader.getBytes(StandardCharsets.US_ASCII));
            pdf.write(letterheadBytes);
            pdf.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        }

        // Cross-reference table
        long xrefOffset = pdf.size();
        pdf.write("xref\n".getBytes(StandardCharsets.US_ASCII));
        pdf.write(("0 " + (offsets.size() + 1) + "\n").getBytes(StandardCharsets.US_ASCII));
        pdf.write("0000000000 65535 f \n".getBytes(StandardCharsets.US_ASCII));
        for (Long offset : offsets) {
            pdf.write(String.format(Locale.US, "%010d 00000 n \n", offset).getBytes(StandardCharsets.US_ASCII));
        }

        // Trailer
        pdf.write(("trailer\n<< /Size " + (offsets.size() + 1) + " /Root 1 0 R >>\nstartxref\n" + xrefOffset + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII));

        return pdf.toByteArray();
    }

    // --- Drawing & Typography Helpers ---

    private void drawText(StringBuilder sb, String fontRef, float size, float x, float y, String text,
                          float r, float g, float b) {
        sb.append(String.format(Locale.US, "BT %s %.2f Tf %.3f %.3f %.3f rg %.2f %.2f Td (%s) Tj ET\n",
                fontRef, size, r, g, b, x, y, escapePdfText(text)));
    }

    private void drawRightText(StringBuilder sb, String fontRef, float size, float rightX, float y, String text,
                               float r, float g, float b) {
        boolean bold = "/F2".equals(fontRef);
        float w = estimateTextWidth(text, size, bold);
        drawText(sb, fontRef, size, rightX - w, y, text, r, g, b);
    }

    private void drawLine(StringBuilder sb, float x1, float y1, float x2, float y2,
                          float lineWidth, float r, float g, float b) {
        sb.append(String.format(Locale.US, "q %.2f w %.3f %.3f %.3f RG %.2f %.2f m %.2f %.2f l S Q\n",
                lineWidth, r, g, b, x1, y1, x2, y2));
    }

    private void fillRect(StringBuilder sb, float x, float y, float w, float h, float r, float g, float b) {
        sb.append(String.format(Locale.US, "q %.3f %.3f %.3f rg %.2f %.2f %.2f %.2f re f Q\n",
                r, g, b, x, y, w, h));
    }

    private void fillStrokeRect(StringBuilder sb, float x, float y, float w, float h,
                                float fr, float fg, float fb,
                                float sr, float sg, float sbCol, float strokeWidth) {
        sb.append(String.format(Locale.US,
                "q %.2f w %.3f %.3f %.3f rg %.3f %.3f %.3f RG %.2f %.2f %.2f %.2f re B Q\n",
                strokeWidth, fr, fg, fb, sr, sg, sbCol, x, y, w, h));
    }

    private float estimateTextWidth(String text, float size, boolean bold) {
        if (text == null || text.isEmpty()) return 0f;
        float units = 0f;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                units += 556f;
            } else if (c == ' ' || c == '.' || c == ',' || c == ':' || c == ';' || c == '!' || c == '|' || c == 'i' || c == 'l') {
                units += bold ? 285f : 278f;
            } else if (c == 'I' || c == 'j' || c == 't' || c == 'f' || c == 'r' || c == '/' || c == '(' || c == ')') {
                units += bold ? 340f : 310f;
            } else if (c == '-' || c == '_') {
                units += 340f;
            } else if (c == 'W' || c == 'M' || c == 'm' || c == 'w' || c == '%') {
                units += bold ? 920f : 860f;
            } else if (c >= 'A' && c <= 'Z') {
                units += bold ? 720f : 675f;
            } else {
                units += bold ? 560f : 525f;
            }
        }
        return (units / 1000f) * size;
    }

    private List<String> wrapText(String text, int maxChars, int maxLines) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) return lines;
        String[] words = text.trim().replaceAll("\\s+", " ").split(" ");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (lines.size() == maxLines - 1 && current.length() + word.length() + 1 > maxChars - 3) {
                lines.add((!current.isEmpty() ? current + " " : "") + word.substring(0, Math.min(word.length(), Math.max(0, maxChars - current.length() - 4))) + "...");
                return lines;
            }
            if (!current.isEmpty() && current.length() + 1 + word.length() > maxChars) {
                lines.add(current.toString());
                current = new StringBuilder(word);
                if (lines.size() >= maxLines) break;
            } else {
                if (!current.isEmpty()) current.append(' ');
                current.append(word);
            }
        }
        if (!current.isEmpty() && lines.size() < maxLines) {
            lines.add(current.toString());
        }
        return lines;
    }

    private String formatInrAmount(BigDecimal value) {
        BigDecimal scaled = safeMoney(value).setScale(2, RoundingMode.HALF_UP);
        boolean negative = scaled.signum() < 0;
        String plain = scaled.abs().toPlainString();
        int dot = plain.indexOf('.');
        String intPart = dot >= 0 ? plain.substring(0, dot) : plain;
        String decPart = dot >= 0 ? plain.substring(dot) : ".00";

        if (intPart.length() <= 3) {
            return (negative ? "-" : "") + intPart + decPart;
        }
        String last3 = intPart.substring(intPart.length() - 3);
        String rem = intPart.substring(0, intPart.length() - 3);
        StringBuilder grouped = new StringBuilder();
        int idx = rem.length();
        while (idx > 0) {
            int start = Math.max(0, idx - 2);
            if (!grouped.isEmpty()) grouped.insert(0, ',');
            grouped.insert(0, rem, start, idx);
            idx = start;
        }
        return (negative ? "-" : "") + grouped + "," + last3 + decPart;
    }

    private String formatRate(BigDecimal rate) {
        if (rate == null) return "0";
        BigDecimal stripped = rate.stripTrailingZeros();
        return stripped.scale() <= 0 ? stripped.toPlainString() : rate.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String formatStatus(String status) {
        if (!isValidText(status)) return "ISSUED";
        return status.trim().replace('_', ' ').toUpperCase(Locale.ENGLISH);
    }

    private BigDecimal safeMoney(BigDecimal val) {
        return val != null ? val : BigDecimal.ZERO;
    }

    private boolean isValidText(String val) {
        if (val == null) return false;
        String trimmed = val.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(Locale.ENGLISH);
        return !lower.equals("null")
                && !lower.equals("undefined")
                && !lower.equals("n/a")
                && !lower.equals("na")
                && !lower.equals("none")
                && !lower.equals("-");
    }

    private String sanitizeOptionalText(String val) {
        return isValidText(val) ? val.trim() : null;
    }

    private String escapePdfText(String text) {
        if (text == null) return "";
        String clean = text
                .replace('\u2014', '-')
                .replace('\u2013', '-')
                .replace('\u20B9', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ');
        return clean.replace("\\", "\\\\")
                .replace("(", "\\(")
                .replace(")", "\\)");
    }
}
