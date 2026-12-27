package io.zpb.house.facade;

import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseFilter;
import io.zpb.house.service.HousePageService;
import io.zpb.house.service.excel.ExcelImportService;
import io.zpb.house.service.excel.ExcelImportService.Result;
import io.zpb.house.service.excel.ExcelReader;
import io.zpb.house.service.excel.ExcelWriter;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public record ExcelFacade(HousePageService pages, ExcelImportService imports) {
    public byte[] template() throws IOException {
        Actor.requireAdmin();
        return ExcelWriter.write(List.of());
    }

    public byte[] export(Map<String, String> params) throws SQLException, IOException {
        Actor.requireAdmin();
        var filter = HouseFilter.parse(params);
        if (filter.deleted()) throw new ApiError(400, "不支持导出回收站");
        return ExcelWriter.write(pages.export(filter));
    }

    public Result preview(MultipartFile file) throws SQLException {
        Actor.requireAdmin();
        return imports.preview(new ExcelReader().read(file));
    }

    public Result save(MultipartFile file, Set<Integer> accepted) throws SQLException {
        Actor.requireAdmin();
        if (accepted.isEmpty() || accepted.size() > 1000) throw new ApiError(400, "请先预检表格");
        return imports.save(new ExcelReader().read(file), accepted);
    }
}
