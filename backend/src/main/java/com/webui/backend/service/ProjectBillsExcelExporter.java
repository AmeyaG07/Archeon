package com.webui.backend.service;

import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Generates standard Office Open XML (.xlsx) workbooks using Java's built-in ZIP support
 * so exported project bill statements open natively in Excel, Google Sheets, and LibreOffice.
 */
@Component
public class ProjectBillsExcelExporter {

    public enum CellKind {
        STRING,
        NUMBER,
        CURRENCY,
        HEADER,
        TITLE,
        SUBTITLE,
        SECTION,
        LABEL,
        BOLD_STRING,
        BOLD_CURRENCY
    }

    public record ExcelCell(CellKind kind, String text, BigDecimal number) {
        public static ExcelCell str(String text) {
            return new ExcelCell(CellKind.STRING, text != null ? text : "", null);
        }

        public static ExcelCell title(String text) {
            return new ExcelCell(CellKind.TITLE, text != null ? text : "", null);
        }

        public static ExcelCell subtitle(String text) {
            return new ExcelCell(CellKind.SUBTITLE, text != null ? text : "", null);
        }

        public static ExcelCell section(String text) {
            return new ExcelCell(CellKind.SECTION, text != null ? text : "", null);
        }

        public static ExcelCell label(String text) {
            return new ExcelCell(CellKind.LABEL, text != null ? text : "", null);
        }

        public static ExcelCell header(String text) {
            return new ExcelCell(CellKind.HEADER, text != null ? text : "", null);
        }

        public static ExcelCell bold(String text) {
            return new ExcelCell(CellKind.BOLD_STRING, text != null ? text : "", null);
        }

        public static ExcelCell num(BigDecimal value) {
            return new ExcelCell(CellKind.NUMBER, null, value != null ? value : BigDecimal.ZERO);
        }

        public static ExcelCell num(long value) {
            return new ExcelCell(CellKind.NUMBER, null, BigDecimal.valueOf(value));
        }

        public static ExcelCell currency(BigDecimal value) {
            return new ExcelCell(CellKind.CURRENCY, null, value != null ? value : BigDecimal.ZERO);
        }

        public static ExcelCell boldCurrency(BigDecimal value) {
            return new ExcelCell(CellKind.BOLD_CURRENCY, null, value != null ? value : BigDecimal.ZERO);
        }
    }

    public record ExcelSheet(String name, List<Double> columnWidths, List<List<ExcelCell>> rows) {}

    public byte[] buildWorkbook(List<ExcelSheet> sheets) {
        if (sheets == null || sheets.isEmpty()) {
            throw new IllegalArgumentException("Workbook must contain at least one worksheet");
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {

            writeEntry(zos, "[Content_Types].xml", buildContentTypesXml(sheets.size()));
            writeEntry(zos, "_rels/.rels", buildRootRelsXml());
            writeEntry(zos, "xl/workbook.xml", buildWorkbookXml(sheets));
            writeEntry(zos, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml(sheets.size()));
            writeEntry(zos, "xl/styles.xml", buildStylesXml());

            for (int i = 0; i < sheets.size(); i++) {
                writeEntry(zos, "xl/worksheets/sheet" + (i + 1) + ".xml", buildSheetXml(sheets.get(i)));
            }

            zos.finish();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to build Excel workbook", e);
        }
    }

    private void writeEntry(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private String buildContentTypesXml(int sheetCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">\n");
        sb.append("  <Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>\n");
        sb.append("  <Default Extension=\"xml\" ContentType=\"application/xml\"/>\n");
        sb.append("  <Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>\n");
        sb.append("  <Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>\n");
        for (int i = 1; i <= sheetCount; i++) {
            sb.append("  <Override PartName=\"/xl/worksheets/sheet").append(i)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>\n");
        }
        sb.append("</Types>");
        return sb.toString();
    }

    private String buildRootRelsXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""";
    }

    private String buildWorkbookXml(List<ExcelSheet> sheets) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ");
        sb.append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n");
        sb.append("  <sheets>\n");
        for (int i = 0; i < sheets.size(); i++) {
            String safeName = sanitizeSheetName(sheets.get(i).name(), i + 1);
            sb.append("    <sheet name=\"").append(xmlEscape(safeName))
                    .append("\" sheetId=\"").append(i + 1)
                    .append("\" r:id=\"rId").append(i + 1).append("\"/>\n");
        }
        sb.append("  </sheets>\n</workbook>");
        return sb.toString();
    }

    private String buildWorkbookRelsXml(int sheetCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n");
        for (int i = 1; i <= sheetCount; i++) {
            sb.append("  <Relationship Id=\"rId").append(i)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                    .append(i).append(".xml\"/>\n");
        }
        sb.append("  <Relationship Id=\"rId").append(sheetCount + 1)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>\n");
        sb.append("</Relationships>");
        return sb.toString();
    }

    private String buildStylesXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="#,##0.00"/>
                  </numFmts>
                  <fonts count="6">
                    <font><sz val="11"/><color rgb="FF171717"/><name val="Calibri"/></font>
                    <font><b/><sz val="14"/><color rgb="FF171717"/><name val="Calibri"/></font>
                    <font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
                    <font><b/><sz val="11"/><color rgb="FF171717"/><name val="Calibri"/></font>
                    <font><i/><sz val="10"/><color rgb="FF7D5E29"/><name val="Calibri"/></font>
                    <font><b/><sz val="11"/><color rgb="FF7D5E29"/><name val="Calibri"/></font>
                  </fonts>
                  <fills count="4">
                    <fill><patternFill patternType="none"/></fill>
                    <fill><patternFill patternType="gray125"/></fill>
                    <fill><patternFill patternType="solid"><fgColor rgb="FF171717"/><bgColor indexed="64"/></patternFill></fill>
                    <fill><patternFill patternType="solid"><fgColor rgb="FFF4EFE2"/><bgColor indexed="64"/></patternFill></fill>
                  </fills>
                  <borders count="2">
                    <border><left/><right/><top/><bottom/><diagonal/></border>
                    <border>
                      <left style="thin"><color rgb="FFD8D6D0"/></left>
                      <right style="thin"><color rgb="FFD8D6D0"/></right>
                      <top style="thin"><color rgb="FFD8D6D0"/></top>
                      <bottom style="thin"><color rgb="FFD8D6D0"/></bottom>
                      <diagonal/>
                    </border>
                  </borders>
                  <cellStyleXfs count="1">
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
                  </cellStyleXfs>
                  <cellXfs count="9">
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                    <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
                    <xf numFmtId="0" fontId="2" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment vertical="center"/></xf>
                    <xf numFmtId="0" fontId="3" fillId="3" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1"/>
                    <xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
                    <xf numFmtId="164" fontId="3" fillId="3" borderId="1" xfId="0" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1"/>
                    <xf numFmtId="0" fontId="3" fillId="0" borderId="0" xfId="0" applyFont="1"/>
                    <xf numFmtId="0" fontId="4" fillId="0" borderId="0" xfId="0" applyFont="1"/>
                    <xf numFmtId="0" fontId="5" fillId="0" borderId="0" xfId="0" applyFont="1"/>
                  </cellXfs>
                </styleSheet>""";
    }

    private String buildSheetXml(ExcelSheet sheet) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">\n");

        List<Double> widths = sheet.columnWidths();
        if (widths != null && !widths.isEmpty()) {
            sb.append("  <cols>\n");
            for (int i = 0; i < widths.size(); i++) {
                double w = widths.get(i) != null ? widths.get(i) : 16.0;
                sb.append("    <col min=\"").append(i + 1).append("\" max=\"").append(i + 1)
                        .append("\" width=\"").append(w).append("\" customWidth=\"1\"/>\n");
            }
            sb.append("  </cols>\n");
        }

        sb.append("  <sheetData>\n");
        List<List<ExcelCell>> rows = sheet.rows();
        for (int r = 0; r < rows.size(); r++) {
            int rowNum = r + 1;
            List<ExcelCell> row = rows.get(r);
            if (row == null || row.isEmpty()) {
                sb.append("    <row r=\"").append(rowNum).append("\"/>\n");
                continue;
            }
            sb.append("    <row r=\"").append(rowNum).append("\">\n");
            for (int c = 0; c < row.size(); c++) {
                ExcelCell cell = row.get(c);
                if (cell == null) continue;
                String ref = colLetter(c) + rowNum;
                int styleIdx = styleFor(cell.kind());
                if (cell.kind() == CellKind.NUMBER || cell.kind() == CellKind.CURRENCY || cell.kind() == CellKind.BOLD_CURRENCY) {
                    BigDecimal val = cell.number() != null ? cell.number() : BigDecimal.ZERO;
                    sb.append("      <c r=\"").append(ref).append("\" s=\"").append(styleIdx)
                            .append("\"><v>").append(val.toPlainString()).append("</v></c>\n");
                } else {
                    sb.append("      <c r=\"").append(ref).append("\" s=\"").append(styleIdx)
                            .append("\" t=\"inlineStr\"><is><t>").append(xmlEscape(cell.text()))
                            .append("</t></is></c>\n");
                }
            }
            sb.append("    </row>\n");
        }
        sb.append("  </sheetData>\n</worksheet>");
        return sb.toString();
    }

    private int styleFor(CellKind kind) {
        return switch (kind) {
            case TITLE -> 1;
            case HEADER -> 2;
            case BOLD_STRING -> 3;
            case CURRENCY -> 4;
            case BOLD_CURRENCY -> 5;
            case LABEL -> 6;
            case SUBTITLE -> 7;
            case SECTION -> 8;
            case STRING, NUMBER -> 0;
        };
    }

    private String colLetter(int zeroBasedCol) {
        StringBuilder sb = new StringBuilder();
        int col = zeroBasedCol;
        while (col >= 0) {
            sb.insert(0, (char) ('A' + (col % 26)));
            col = (col / 26) - 1;
        }
        return sb.toString();
    }

    private String sanitizeSheetName(String raw, int fallbackIdx) {
        String cleaned = (raw == null ? "" : raw).replaceAll("[\\\\/?*\\[\\]:]", " ").trim();
        if (cleaned.isEmpty()) cleaned = "Sheet" + fallbackIdx;
        return cleaned.length() > 31 ? cleaned.substring(0, 31) : cleaned;
    }

    private String xmlEscape(String val) {
        if (val == null || val.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(val.length());
        for (int i = 0; i < val.length(); i++) {
            char ch = val.charAt(i);
            if (ch < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') {
                continue;
            }
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&apos;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }
}
