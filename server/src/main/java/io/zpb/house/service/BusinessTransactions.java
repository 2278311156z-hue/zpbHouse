package io.zpb.house.service;

import io.zpb.house.dao.Db;
import io.zpb.house.dao.HouseTransactions;
import java.sql.SQLException;
import java.time.LocalDate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 为涉及房源的业务统一处理启动建表、跨日租约状态同步及读写事务。 */
@Component
public final class BusinessTransactions {
    private final HouseTransactions transactions;
    private final HouseRecords records;
    private volatile LocalDate leaseDay;

    public BusinessTransactions(Db db, HouseRecords records) throws SQLException {
        this.records = records;
        transactions = new HouseTransactions(db);
        try (var connection = db.open()) {
            HouseSchema.install(connection, JsonMapper.builder().build());
        }
    }

    public <T> T read(HouseTransactions.Work<T> work) throws SQLException {
        return run(false, work);
    }

    public <T> T write(HouseTransactions.Work<T> work) throws SQLException {
        return run(true, work);
    }

    private <T> T run(boolean write, HouseTransactions.Work<T> operation) throws SQLException {
        var day = LeaseService.today();
        if (!day.equals(leaseDay)) rollLeaseDay(day);
        return transactions.run(write, operation);
    }

    // 当天第一笔请求才检查未来合约是否已开始，服务关机跨日也能补齐。没有租约的旧档案保持原状。
    private synchronized void rollLeaseDay(LocalDate day) throws SQLException {
        if (day.equals(leaseDay)) return;
        if (transactions.run(false, c -> !LeaseService.starting(c, day).isEmpty())) {
            transactions.run(true, c -> {
                for (long id : LeaseService.starting(c, day)) records.syncStatus(c, id, "租约自动生效");
                return null;
            });
        }
        leaseDay = day;
    }
}
