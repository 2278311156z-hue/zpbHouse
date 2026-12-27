package io.zpb.house.service.excel;

import io.zpb.house.dao.HouseTransactions;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.HouseForm;
import io.zpb.house.service.AddressService;
import io.zpb.house.service.BusinessTransactions;
import io.zpb.house.service.HouseRecords;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public record ExcelImportService(BusinessTransactions transactions, HouseRecords store) {
    public record Issue(int line, String reason) {}

    public record Result(List<Integer> accepted, List<Issue> skipped, List<String> sample) {}

    /** 预检执行建档的全部校验后回滚，正式导入再次校验，避免预检期间有人新增同一房源。 */
    public Result preview(List<ExcelRows.Row> rows) throws SQLException {
        return transactions.write(
                c -> HouseTransactions.savepoint(c, true, connection -> importRows(connection, rows)));
    }

    public Result save(List<ExcelRows.Row> rows, Set<Integer> accepted) throws SQLException {
        var selected =
                rows.stream().filter(row -> accepted.contains(row.line())).toList();
        return transactions.write(c -> importRows(c, selected));
    }

    private Result importRows(Connection c, List<ExcelRows.Row> rows) throws SQLException {
        var result = new Result(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        var seen = new HashMap<List<String>, Integer>();
        for (var row : rows) {
            try {
                var house = HouseTransactions.savepoint(c, false, connection -> importRow(connection, row, seen));
                seen.put(house.addressKey(), row.line());
                result.accepted.add(row.line());
                if (result.sample.size() < 3) {
                    result.sample.add(house.district() + " · " + house.community() + " " + house.building() + " "
                            + (house.unit().isEmpty() ? "" : house.unit() + " ") + house.room());
                }
            } catch (ApiError ex) {
                if (ex.http() != 400 && ex.http() != 409) throw ex;
                result.skipped.add(new Issue(row.line(), ex.getMessage()));
            }
        }
        return result;
    }

    private HouseForm importRow(Connection c, ExcelRows.Row row, Map<List<String>, Integer> seen) throws SQLException {
        var input = row.parse();
        var where = AddressService.resolve(c, input.district(), input.community());
        var house = input.locatedAt(where);
        var first = seen.get(house.addressKey());
        if (first != null) throw new ApiError(409, "与第 " + first + " 行地址重复");
        store.create(c, house, where.id(), "Excel 导入");
        return house;
    }
}
