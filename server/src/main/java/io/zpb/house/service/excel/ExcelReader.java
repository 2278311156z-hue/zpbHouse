package io.zpb.house.service.excel;

import static javax.xml.stream.XMLStreamConstants.*;

import io.zpb.house.exception.ApiError;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.springframework.web.multipart.MultipartFile;

/** 只读模板中的一张工作表，不解释公式、宏、超链接或外部资源。 */
public final class ExcelReader {
    private static final Set<String> PARTS =
            Set.of("xl/workbook.xml", "xl/worksheets/sheet1.xml", "xl/sharedStrings.xml");
    private final XMLInputFactory factory = XMLInputFactory.newFactory();
    private final List<String> strings = new ArrayList<>();

    public ExcelReader() {
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setXMLResolver((publicId, systemId, base, namespace) -> {
            throw new XMLStreamException("外部内容不可用");
        });
    }

    private static ApiError invalid() {
        return new ApiError(400, "无法识别表格，请用房源模板填写并保存为 .xlsx 文件");
    }

    public List<ExcelRows.Row> read(MultipartFile file) {
        if (file.isEmpty()
                || file.getOriginalFilename() == null
                || !file.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".xlsx")) throw invalid();
        if (file.getSize() > 5 * 1024 * 1024) throw new ApiError(413, "请选择 5 MB 以内的表格");
        try (var zip = new ZipInputStream(file.getInputStream())) {
            var parts = new HashMap<String, byte[]>();
            int entries = 0, remaining = 24 * 1024 * 1024;
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (++entries > 150) throw invalid();
                var bytes = zip.readNBytes(remaining + 1);
                remaining -= bytes.length;
                if (remaining < 0) throw new ApiError(413, "表格解压后过大，请拆分导入");
                if (PARTS.contains(e.getName()) && parts.put(e.getName(), bytes) != null) throw invalid();
            }
            checkWorkbook(xml(parts.get("xl/workbook.xml")));
            if (parts.containsKey("xl/sharedStrings.xml")) shared(xml(parts.get("xl/sharedStrings.xml")));
            return sheet(xml(parts.get("xl/worksheets/sheet1.xml")));
        } catch (IOException | XMLStreamException | IllegalArgumentException | IndexOutOfBoundsException ex) {
            throw invalid();
        }
    }

    private XMLStreamReader xml(byte[] bytes) throws XMLStreamException {
        if (bytes == null) throw invalid();
        return factory.createXMLStreamReader(new ByteArrayInputStream(bytes));
    }

    private static String attr(XMLStreamReader reader, String key) {
        return reader.getAttributeValue(null, key);
    }

    private static void checkWorkbook(XMLStreamReader xml) throws XMLStreamException {
        int count = 0;
        while (xml.hasNext()) {
            int kind = xml.next();
            if (kind == DTD) throw invalid();
            if (kind != START_ELEMENT) continue;
            if ("sheet".equals(xml.getLocalName())) count++;
            if ("workbookPr".equals(xml.getLocalName())) {
                String date = attr(xml, "date1904");
                if (date != null && !"0".equals(date) && !"false".equalsIgnoreCase(date))
                    throw new ApiError(400, "请使用模板默认的 1900 日期系统");
            }
        }
        if (count != 1) throw new ApiError(400, "请仅保留模板中的一张房源工作表");
    }

    private void shared(XMLStreamReader xml) throws XMLStreamException {
        var value = new StringBuilder();
        while (xml.hasNext()) {
            int kind = xml.next();
            if (kind == DTD) throw invalid();
            if (kind == START_ELEMENT && "t".equals(xml.getLocalName())) value.append(xml.getElementText());
            if (kind == END_ELEMENT && "si".equals(xml.getLocalName())) {
                if (strings.size() >= 120_000 || value.length() > 32767) throw invalid();
                strings.add(value.toString());
                value.setLength(0);
            }
        }
    }

    private static int column(String ref) {
        if (ref == null || !ref.matches("[A-Z]{1,3}[0-9]{1,7}")) throw invalid();
        int n = 0;
        for (int i = 0; i < ref.length() && ref.charAt(i) >= 'A'; i++) n = n * 26 + ref.charAt(i) - 'A' + 1;
        return n;
    }

    private List<ExcelRows.Row> sheet(XMLStreamReader xml) throws XMLStreamException {
        var headers = new HashMap<Integer, String>();
        var rows = new ArrayList<ExcelRows.Row>();
        int line = 0, chars = 0, cells = 0, col = 0;
        var fields = new HashMap<String, String>();
        String issue = null, type = null;
        var value = new StringBuilder();
        while (xml.hasNext()) {
            int kind = xml.next();
            if (kind == DTD) throw invalid();
            if (kind == START_ELEMENT)
                switch (xml.getLocalName()) {
                    case "row" -> {
                        int n = Integer.parseInt(attr(xml, "r"));
                        if (n <= line || (line == 0 && n != 1)) throw invalid();
                        line = n;
                        fields = new HashMap<>();
                        issue = null;
                    }
                    case "c" -> {
                        if (++cells > 120_000) throw new ApiError(413, "表格太大，请拆分或清理空白行");
                        col = column(attr(xml, "r"));
                        type = attr(xml, "t");
                        value.setLength(0);
                    }
                    case "f" -> {
                        issue = "含公式，请粘贴为值后导入";
                    }
                    case "v", "t" -> value.append(xml.getElementText());
                }
            if (kind != END_ELEMENT) continue;
            if ("c".equals(xml.getLocalName())) {
                String v = value.toString();
                if ("s".equals(type)) v = strings.get(Integer.parseInt(v));
                else if ("e".equals(type) || "b".equals(type)) issue = "单元格中有错误或布尔值";
                else if (!v.isBlank() && (type == null || type.equals("n"))) {
                    var n = new BigDecimal(v);
                    if (Math.abs((long) n.scale()) > 30 || n.precision() > 30) throw invalid();
                    // 表格软件可能将 98.01 写成 98.01000000000001。只吸收数值单元格一个浮点间隔内的尾差，
                    // 不把实际填了三位小数的租金或面积四舍五入，也不处理电话、楼栋等文本列。
                    String key = headers.get(col);
                    if (("建筑面积".equals(key) || "月租金".equals(key)) && n.scale() > 2) {
                        BigDecimal rounded = n.setScale(2, RoundingMode.HALF_UP);
                        BigDecimal epsilon = BigDecimal.valueOf(Math.ulp(rounded.doubleValue()));
                        if (n.subtract(rounded).abs().compareTo(epsilon) <= 0) n = rounded;
                    }
                    v = n.stripTrailingZeros().toPlainString();
                }
                chars += v.length();
                if (chars > 4_000_000) throw new ApiError(413, "文字内容过多，请拆分导入");
                if (v.isBlank()) continue;
                if (line == 1) {
                    if (col > ExcelRows.MAX_COLUMNS || headers.put(col, v) != null) throw invalid();
                } else {
                    String label = headers.get(col);
                    if (label == null || label.isEmpty()) issue = "有内容未对应表头，请检查列名";
                    else if (fields.put(label, v.strip()) != null) issue = "单元格重复";
                }
            } else if ("row".equals(xml.getLocalName())) {
                if (line == 1) {
                    if (issue != null) throw invalid();
                    ExcelRows.validateHeaders(headers);
                } else if (!fields.isEmpty() || issue != null) {
                    if (rows.size() >= 1000) throw new ApiError(413, "每次最多导入 1,000 套，请拆分表格");
                    rows.add(new ExcelRows.Row(line, fields, issue));
                }
            }
        }
        if (rows.isEmpty()) throw new ApiError(400, "表格中没有房源，请从第 2 行开始填写");
        return rows;
    }
}
