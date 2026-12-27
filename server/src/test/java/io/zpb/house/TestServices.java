package io.zpb.house;

import io.zpb.house.dao.Db;
import io.zpb.house.dao.HouseQueryRepository;
import io.zpb.house.facade.AddressFacade;
import io.zpb.house.service.BusinessTransactions;
import io.zpb.house.service.HousePageService;
import io.zpb.house.service.HouseRecords;
import io.zpb.house.service.HouseService;
import java.sql.SQLException;

/** 轻量集成测试复用相同的事务管理器，不启动整个 Spring 容器。 */
final class TestServices {
    private TestServices() {}

    static HouseService houses(Db db) throws SQLException {
        var records = new HouseRecords();
        return new HouseService(new BusinessTransactions(db, records), records, new HouseQueryRepository());
    }

    static HousePageService pages(HouseService service) {
        return new HousePageService(service.transactions(), service.queries());
    }

    static AddressFacade addresses(HouseService service) {
        return new AddressFacade(service.transactions(), service.records());
    }
}
