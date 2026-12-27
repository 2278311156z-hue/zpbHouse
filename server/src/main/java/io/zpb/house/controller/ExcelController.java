package io.zpb.house.controller;

import io.zpb.house.facade.ExcelFacade;
import io.zpb.house.service.excel.ExcelImportService.Result;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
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

@RestController
@RequestMapping("/api/excel")
public final class ExcelController {
    private final ExcelFacade excel;

    public ExcelController(ExcelFacade excel) {
        this.excel = excel;
    }

    private static ResponseEntity<byte[]> download(String name, byte[] workbook) {
        var disposition = ContentDisposition.attachment()
                .filename(name, StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CONTENT_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .body(workbook);
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template() throws IOException {
        return download("房源导入模板.xlsx", excel.template());
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam Map<String, String> params) throws SQLException, IOException {
        return download("房源信息.xlsx", excel.export(params));
    }

    @PostMapping("/preview")
    public Result preview(@RequestParam MultipartFile file) throws SQLException {
        return excel.preview(file);
    }

    @PostMapping("/import")
    public Result save(@RequestParam MultipartFile file, @RequestParam Set<Integer> accepted) throws SQLException {
        return excel.save(file, accepted);
    }
}
