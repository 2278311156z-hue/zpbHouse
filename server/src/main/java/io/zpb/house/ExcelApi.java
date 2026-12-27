package io.zpb.house;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/excel")
record ExcelApi(HouseStore store) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Issue(int line, String reason) {}

    record Result(List<Integer> accepted, List<Issue> skipped, List<String> sample) {}

    private static ResponseEntity<byte[]> download(String name, List<HouseForm> houses) throws IOException {
        var disposition = ContentDisposition.attachment()
                .filename(name, StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CONTENT_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .body(ExcelWriter.write(houses));
    }

    @GetMapping("/template")
    ResponseEntity<byte[]> template() throws IOException {
        Actor.requireAdmin();
        return download("房源导入模板.xlsx", List.of());
    }

    @GetMapping("/export")
    ResponseEntity<byte[]> export(@RequestParam Map<String, String> params) throws SQLException, IOException {
        Actor.requireAdmin();
        var filter = new HousePages.Filter(params);
        // 在同一读快照中完成筛选，不因其他人同时编辑而漏行或重复。
        var result = store.tx(false, c -> {
            var rows = new ArrayList<HouseForm>();
            int chars = 0;
            try (var q = filter.exportRows(c, 20_001);
                    var r = q.executeQuery()) {
                while (r.next()) {
                    String json = r.getString(1);
                    chars += json.length();
                    if (rows.size() >= 20_000 || chars > 24_000_000) throw new ApiError(413, "结果过多，请按区县或小区筛选后分批导出");
                    rows.add(JSON.readValue(json, HouseForm.class));
                }
            }
            return rows;
        });
        if (result.isEmpty()) throw new ApiError(400, "当前筛选没有可导出的房源");
        return download("房源信息.xlsx", result);
    }

    @PostMapping("/preview")
    Result preview(@RequestParam MultipartFile file) throws SQLException {
        Actor.requireAdmin();
        return check(new ExcelReader().read(file), null);
    }

    @PostMapping("/import")
    Result save(@RequestParam MultipartFile file, @RequestParam Set<Integer> accepted) throws SQLException {
        Actor.requireAdmin();
        if (accepted.isEmpty() || accepted.size() > 1000) throw new ApiError(400, "请先预检表格");
        return check(new ExcelReader().read(file), accepted);
    }

    /** 预检执行同一套建档逻辑后整体回滚。确认时仅允许预检通过的行，重新查重避免并发覆盖。 */
    private Result check(List<ExcelRows.Row> rows, Set<Integer> selected) throws SQLException {
        return store.tx(true, c -> {
            var result = new Result(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            var seen = new HashMap<List<String>, Integer>();
            try (var ctl = c.createStatement()) {
                if (selected == null) ctl.execute("SAVEPOINT preview");
                for (var row : rows) {
                    if (selected != null && !selected.contains(row.line())) continue;
                    ctl.execute("SAVEPOINT excel_row");
                    try {
                        var checked = row.parse();
                        var where = AddressBook.resolve(c, checked.district(), checked.community());
                        var h = checked.locatedAt(where);
                        var key = h.addressKey();
                        if (seen.containsKey(key)) throw new ApiError(409, "与第 " + seen.get(key) + " 行地址重复");
                        store.create(c, h, where.id(), "Excel 导入");
                        seen.put(key, row.line());
                        result.accepted.add(row.line());
                        if (result.sample.size() < 3)
                            result.sample.add(h.district() + " · " + h.community() + " " + h.building() + " "
                                    + (h.unit().isEmpty() ? "" : h.unit() + " ") + h.room());
                    } catch (ApiError ex) {
                        if (ex.http() != 400 && ex.http() != 409) throw ex;
                        ctl.execute("ROLLBACK TO excel_row");
                        result.skipped.add(new Issue(row.line(), ex.getMessage()));
                    }
                    ctl.execute("RELEASE excel_row");
                }
                if (selected == null) {
                    ctl.execute("ROLLBACK TO preview");
                    ctl.execute("RELEASE preview");
                }
            }
            return result;
        });
    }
}
