package io.zpb.house;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.zpb.house.controller.AddressController;
import io.zpb.house.controller.ApiErrors;
import io.zpb.house.controller.ExcelController;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.facade.AddressFacade;
import io.zpb.house.facade.ExcelFacade;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.Location;
import io.zpb.house.service.HousePageService;
import io.zpb.house.service.HouseService;
import io.zpb.house.service.excel.ExcelImportService;
import io.zpb.house.service.excel.ExcelReader;
import io.zpb.house.service.excel.ExcelWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

class ExcelTest {
    @TempDir
    Path directory;

    private Db db;
    private HouseService store;
    private ExcelController api;
    private final JsonMapper mapper = JsonMapper.builder().build();

    private Actor as(boolean admin) {
        Actor actor = new Actor(admin ? 1 : 2, "局域网用户", "18000000000", admin, false);
        var r = new MockHttpServletRequest();
        r.setAttribute(Actor.class.getName(), actor);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(r));
        return actor;
    }

    @BeforeEach
    void setup() throws Exception {
        db = new Db(directory.toString());
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    """
                    INSERT INTO users(id,name,phone,password_hash,admin,created_at)
                    VALUES (1,'管理员','18000000000','-',1,0)
                    """);
        }
        as(true);
        store = new HouseService(db);
        api = new ExcelController(new ExcelFacade(new HousePageService(store), new ExcelImportService(store)));
    }

    @AfterEach
    void clean() {
        RequestContextHolder.resetRequestAttributes();
    }

    private HouseForm form(int n) {
        return mapper.readValue(
                        """
            {"district":"测试区","community":"测试花园","building":"01","unit":"1","room":"%s",
             "address":"示例路1号","floor":1,
             "area":86.25,"bedrooms":2,"notes":"=1+1 & <你好>","availableDate":"2030-03-04","rent":1800.50,
             "owners":[{"name":"郑先生","phone":"010-12345678","wechat":"000271"},
             {"name":"林女士","phone":"18000000002","notes":"可通过微信联系，周一\\n周二"}]}
            """
                                .formatted(n),
                        HouseForm.class)
                .validated();
    }

    private static MockMultipartFile file(byte[] data) {
        return new MockMultipartFile("file", "房源.xlsx", "application/octet-stream", data);
    }

    @Test
    void previewIsReadOnlyAndImportUsesTheSameChecksAndHistoryAsCreation() throws Exception {
        var upload = file(ExcelWriter.write(List.of(form(101), form(101), form(102))));
        var preview = api.preview(upload);
        assertEquals(List.of(2, 4), preview.accepted());
        assertEquals(3, preview.skipped().getFirst().line());
        assertTrue(store.list(false).isEmpty());
        try (var c = db.open();
                var q = c.createStatement();
                var rs = q.executeQuery("SELECT count(*) FROM address_community WHERE name='测试花园'")) {
            assertEquals(0, rs.getInt(1));
        }
        // 另一人先建档，确认时不得将结果覆盖。
        assertEquals("FY000001", store.save(null, form(102)).code());
        var result = api.save(upload, Set.of(2, 4));
        assertEquals(List.of(2), result.accepted());
        assertEquals(4, result.skipped().getFirst().line());
        assertEquals(form(101), store.get(2).form());
        try (var c = db.open();
                var q = c.createStatement();
                var rs = q.executeQuery("SELECT event FROM house_history WHERE house_id=2")) {
            assertEquals("Excel 导入", rs.getString(1));
        }
        store.toggleDeleted(2, false);
        var repeated = api.preview(upload);
        assertTrue(repeated.accepted().isEmpty());
        assertTrue(repeated.skipped().getFirst().reason().contains("回收站"));
    }

    @Test
    void importChecksCrossDistrictNamesBothWithinPreviewAndAgainOnConfirmation() throws Exception {
        var other = form(102).locatedAt(new Location(0, "另一区", "测 试花园"));
        var shared = form(103).locatedAt(new Location(0, "莲湖区", "东金花园-莲湖区"));
        var upload = file(ExcelWriter.write(List.of(form(101), other, shared)));
        var preview = api.preview(upload);
        assertEquals(List.of(2, 4), preview.accepted());
        assertEquals(3, preview.skipped().getFirst().line());
        assertTrue(preview.skipped().getFirst().reason().contains("测试区"));

        // 预检后，另一位用户在另一区先建了同名小区。
        store.save(null, other);
        var result = api.save(upload, Set.of(2, 4));
        assertEquals(List.of(4), result.accepted());
        assertEquals(2, result.skipped().getFirst().line());
        assertTrue(result.skipped().getFirst().reason().contains("另一区"));
        assertEquals(2, store.list(false).size());
        var imported = store.get(2);
        assertTrue(imported.sharedName());
        assertEquals("东金花园", imported.form().community());
        assertEquals("莲湖区", imported.form().district());
        assertTrue(new AddressController(new AddressFacade(store))
                .directory().districts().stream().noneMatch(d -> d.name().equals("测试区")));
    }

    @Test
    void exportUsesAllPagesAndPreservesContactsAndDangerousLookingText() throws Exception {
        for (int n = 101; n <= 112; n++) store.save(null, form(n));
        var bytes = api.export(Map.of("q", "测试花园", "size", "10", "status", "空置", "page", "2"))
                .getBody();
        var read = new ExcelReader().read(file(bytes));
        assertEquals(12, read.size());
        assertEquals(form(112), read.getFirst().parse());
        assertEquals(form(101), read.getLast().parse());
        assertEquals(
                1,
                new ExcelReader()
                        .read(file(api.export(Map.of("q", "112")).getBody()))
                        .size());
        assertThrows(ApiError.class, () -> api.export(Map.of("status", "维修中")));
        assertThrows(ApiError.class, () -> api.export(Map.of("deleted", "true")));
    }

    @Test
    void onlyAdminsCanUseExcelEndpointsAndMultipartBindsSelectedRows() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(api)
                .setControllerAdvice(new ApiErrors())
                .build();
        var upload = file(ExcelWriter.write(List.of(form(101), form(102), form(103))));
        var key = Actor.class.getName();
        for (String endpoint : List.of("/api/excel/template", "/api/excel/export"))
            mvc.perform(get(endpoint).requestAttr(key, as(false))).andExpect(status().isForbidden());
        for (String endpoint : List.of("/api/excel/preview", "/api/excel/import"))
            mvc.perform(multipart(endpoint)
                            .file(upload)
                            .param("accepted", "2,4")
                            .requestAttr(key, as(false)))
                    .andExpect(status().isForbidden());
        mvc.perform(multipart("/api/excel/preview").file(upload).requestAttr(key, as(true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted.length()").value(3));
        mvc.perform(multipart("/api/excel/import")
                        .file(upload)
                        .param("accepted", "2,4")
                        .requestAttr(key, as(true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted.length()").value(2));
        as(true);
        assertEquals(2, store.list(false).size());
        assertEquals(form(103), store.get(2).form());
    }

    private static byte[] modifySheet(byte[] input, UnaryOperator<String> change) throws Exception {
        var data = new ByteArrayOutputStream();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(input));
                var out = new ZipOutputStream(data)) {
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                byte[] bytes = zip.readAllBytes();
                if (e.getName().equals("xl/worksheets/sheet1.xml"))
                    bytes = change.apply(new String(bytes, StandardCharsets.UTF_8))
                            .getBytes(StandardCharsets.UTF_8);
                out.putNextEntry(new ZipEntry(e.getName()));
                out.write(bytes);
                out.closeEntry();
            }
        }
        return data.toByteArray();
    }

    @Test
    void missingUnitAddressOrFloorNeverImports() throws Exception {
        var data = ExcelWriter.write(List.of(form(101), form(102), form(103)));
        for (var name : List.of("单元", "详细地址", "所在楼层")) {
            var issue = assertThrows(
                    ApiError.class, () -> api.preview(file(modifySheet(data, x -> x.replace(name + "*", "")))));
            assertTrue(issue.getMessage().contains(name));
        }
        var rows = modifySheet(data, x -> x.replaceFirst("<c r=\"D2\".*?</c>", "")
                .replaceFirst("<c r=\"S3\".*?</c>", "")
                .replace("<c r=\"T4\"><v>1", "<c r=\"T4\"><v>0"));
        var report = api.preview(file(rows));
        assertTrue(report.accepted().isEmpty());
        assertTrue(report.skipped().get(0).reason().contains("单元"));
        assertTrue(report.skipped().get(1).reason().contains("详细地址"));
        assertTrue(report.skipped().get(2).reason().contains("所在楼层"));
        assertTrue(api.save(file(rows), Set.of(2, 3, 4)).accepted().isEmpty());
        assertTrue(store.list(false).isEmpty());
    }

    @Test
    void handlesSpreadsheetFloatingPointTailsWithoutRoundingUserProvidedFractions() throws Exception {
        var original = ExcelWriter.write(List.of(form(101)));
        var tail = modifySheet(original, x -> x.replace(">86.25</v>", ">98.01000000000001</v>")
                .replace(">1800.5</v>", ">1800.4999999999999</v>"));
        var row = new ExcelReader().read(file(tail)).getFirst().parse();
        assertEquals("98.01", row.area().toPlainString());
        assertEquals("1800.5", row.rent().toPlainString());
        var invalid = modifySheet(original, x -> x.replace(">86.25</v>", ">98.011</v>"));
        assertEquals(1, api.preview(file(invalid)).skipped().size());
    }

    @Test
    void skipsFormulasAndInvalidRowsAndRejectsNonTemplates() throws Exception {
        var data = ExcelWriter.write(List.of(form(101), form(102), form(103)));
        var edited = modifySheet(data, x -> x.replace("<c r=\"F2\"><v>", "<c r=\"F2\"><f>1+1</f><v>")
                .replace(">102</t>", "></t>"));
        var r = api.preview(file(edited));
        assertEquals(List.of(4), r.accepted());
        assertTrue(r.skipped().getFirst().reason().contains("公式"));
        assertTrue(r.skipped().getLast().reason().contains("房号"));
        assertThrows(ApiError.class, () -> api.preview(file(new byte[20])));
        assertThrows(ApiError.class, () -> api.preview(file(new byte[5 * 1024 * 1024 + 1])));
        assertThrows(ApiError.class, () -> api.preview(file(api.template().getBody())));
        assertThrows(ApiError.class, () -> api.preview(file(modifySheet(data, x -> x.replace("房号*", "")))));
        assertThrows(ApiError.class, () -> api.preview(file(modifySheet(data, x -> "<!DOCTYPE foo>" + x))));
    }
}
