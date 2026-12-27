package io.zpb.house.service.excel;

import io.zpb.house.model.HouseForm;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 单表 XLSX。文本显式使用 inlineStr，备注和电话永远不会被当成公式或数值。 */
public final class ExcelWriter {
    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String RELS = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String STYLES =
            """
            <styleSheet xmlns="%s">
            <fonts count="2"><font><sz val="11"/><name val="Microsoft YaHei"/></font>
            <font><b/><color rgb="FFFFFFFF"/><sz val="11"/><name val="Microsoft YaHei"/></font></fonts>
            <fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill>
            <fill><patternFill patternType="solid"><fgColor rgb="FF2164DC"/><bgColor indexed="64"/></patternFill></fill></fills>
            <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
            <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
            <cellXfs count="3">
            <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
            <xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
            <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
            </cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
            </styleSheet>
            """
                    .formatted(MAIN);

    private static void part(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String column(int index) {
        String s = "";
        for (int i = index + 1; i > 0; i = (i - 1) / 26) s = (char) ('A' + (i - 1) % 26) + s;
        return s;
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uFFFE\\uFFFF]", " ");
    }

    private static void row(Writer out, int line, List<?> fields) throws IOException {
        out.write("<row r=\"" + line + "\" ht=\"" + (line == 1 ? 26 : 21) + "\" customHeight=\"1\">");
        for (int i = 0; i < fields.size(); i++) {
            Object field = fields.get(i);
            if ("".equals(field)) continue;
            out.write("<c r=\"" + column(i) + line + "\"");
            if (field instanceof Number) out.write("><v>" + field + "</v></c>");
            else
                out.write(" s=\"" + (line == 1 ? "2" : "1") + "\" t=\"inlineStr\"><is><t xml:space=\"preserve\">"
                        + xml(field.toString()) + "</t></is></c>");
        }
        out.write("</row>");
    }

    public static byte[] write(List<HouseForm> houses) throws IOException {
        var labels = ExcelRows.headers(
                houses.stream().mapToInt(h -> h.owners().size()).max().orElse(1));
        var data = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(data)) {
            part(
                    zip,
                    "[Content_Types].xml",
                    """
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="xml" ContentType="application/xml"/>
                    <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                    <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
                    <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    </Types>
                    """);
            part(
                    zip,
                    "_rels/.rels",
                    """
                    <Relationships xmlns="%s"><Relationship Id="rId1" Type="%s/officeDocument" Target="xl/workbook.xml"/></Relationships>
                    """
                            .formatted(RELS, OFFICE));
            part(
                    zip,
                    "xl/workbook.xml",
                    """
                    <workbook xmlns="%s" xmlns:r="%s"><sheets><sheet name="房源信息" sheetId="1" r:id="rId1"/></sheets></workbook>
                    """
                            .formatted(MAIN, OFFICE));
            part(
                    zip,
                    "xl/_rels/workbook.xml.rels",
                    """
                    <Relationships xmlns="%s"><Relationship Id="rId1" Type="%s/worksheet" Target="worksheets/sheet1.xml"/>
                    <Relationship Id="rId2" Type="%s/styles" Target="styles.xml"/></Relationships>
                    """
                            .formatted(RELS, OFFICE, OFFICE));
            part(zip, "xl/styles.xml", STYLES);
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            var out = new OutputStreamWriter(zip, StandardCharsets.UTF_8);
            out.write("<worksheet xmlns=\"" + MAIN + "\"><sheetViews><sheetView workbookViewId=\"0\">"
                    + "<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>"
                    + "</sheetView></sheetViews><cols>");
            for (int i = 0; i < labels.size(); i++) {
                String key = labels.get(i);
                boolean numeric = ExcelRows.NUMBERS.contains(key);
                int width = key.contains("备注") || key.equals("详细地址")
                        ? 36
                        : key.contains("电话") || key.equals("小区名称") ? 26 : numeric && key.length() <= 2 ? 9 : 16;
                out.write("<col min=\"" + (i + 1) + "\" max=\"" + (i + 1) + "\" width=\"" + width + "\" style=\""
                        + (numeric ? 0 : 1) + "\" customWidth=\"1\"/>");
            }
            out.write("</cols><sheetData>");
            row(
                    out,
                    1,
                    labels.stream()
                            .map(k -> ExcelRows.REQUIRED.contains(k) ? k + "*" : k)
                            .toList());
            int line = 1;
            for (var house : houses) row(out, ++line, ExcelRows.values(house));
            out.write("</sheetData><autoFilter ref=\"A1:" + column(labels.size() - 1) + line + "\"/></worksheet>");
            out.flush();
            zip.closeEntry();
        }
        return data.toByteArray();
    }
}
