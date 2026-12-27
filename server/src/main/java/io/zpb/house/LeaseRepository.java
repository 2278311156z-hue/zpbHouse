package io.zpb.house;

import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.HouseStore.update;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;

/** 租约写入所需的查询和更新，沿用业务层传入的事务连接。 */
final class LeaseRepository {
    private LeaseRepository() {}

    record Overlap(String start, String end) {}

    // 在写事务内排除当前租约。已退租的只占用实际租住日期，取消的预约不再占用日期。
    static Overlap findOverlap(Connection c, long house, long except, LeaseTerms terms) throws SQLException {
        try (var q = sql(
                        c,
                        """
                SELECT start_date,COALESCE(checked_out,end_date) FROM leases WHERE house_id=? AND id<>?
                AND start_date<=? AND COALESCE(checked_out,end_date)>=?
                AND (checked_out IS NULL OR checked_out>=start_date)
                """,
                        house,
                        except,
                        terms.end(),
                        terms.start());
                var r = q.executeQuery()) {
            return r.next() ? new Overlap(r.getString(1), r.getString(2)) : null;
        }
    }

    static boolean matchesHouseVersion(Connection c, long houseId, long expected) throws SQLException {
        try (var q = sql(c, "SELECT version FROM houses WHERE id=?", houseId);
                var r = q.executeQuery()) {
            return r.next() && r.getLong(1) == expected;
        }
    }

    static long insert(Connection c, long houseId, LeaseTerms terms) throws SQLException {
        try (var s = sql(
                        c,
                        """
                INSERT INTO leases(house_id,tenant,phone,start_date,end_date,rent,deposit,cycle,notes,creator_id,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?) RETURNING id
                """,
                        houseId,
                        terms.tenant(),
                        terms.phone(),
                        terms.start(),
                        terms.end(),
                        terms.rent(),
                        terms.deposit(),
                        terms.cycle(),
                        terms.notes(),
                        Actor.current().id(),
                        System.currentTimeMillis());
                var row = s.executeQuery()) {
            if (!row.next()) throw new SQLException("签约失败");
            return row.getLong(1);
        }
    }

    static void addRenewal(Connection c, long id, long next) throws SQLException {
        update(c, "INSERT INTO lease_renewals(previous_id,renewal_id) VALUES(?,?)", id, next);
    }

    static void incrementVersion(Connection c, long id) throws SQLException {
        update(c, "UPDATE leases SET version=version+1 WHERE id=?", id);
    }

    static void updateTerms(Connection c, long id, LeaseTerms terms) throws SQLException {
        update(
                c,
                """
                    UPDATE leases SET tenant=?,phone=?,start_date=?,end_date=?,rent=?,deposit=?,cycle=?,notes=?,
                        version=version+1 WHERE id=?
                    """,
                terms.tenant(),
                terms.phone(),
                terms.start(),
                terms.end(),
                terms.rent(),
                terms.deposit(),
                terms.cycle(),
                terms.notes(),
                id);
    }

    static void addPayment(Connection c, long id, String category, long delta, LocalDate paid, String note)
            throws SQLException {
        update(
                c,
                """
                    INSERT INTO lease_payments(lease_id,category,delta,paid_on,note,operator_id,created_at)
                    VALUES(?,?,?,?,?,?,?)
                    """,
                id,
                category,
                delta,
                paid.toString(),
                note,
                Actor.current().id(),
                System.currentTimeMillis());
    }

    static boolean voidPayment(Connection c, long id, long paymentId, long actorId, String reason) throws SQLException {
        return update(
                        c,
                        """
                    UPDATE lease_payments SET voided_by=?,voided_at=?,reason=?
                    WHERE id=? AND lease_id=? AND voided_at IS NULL
                    """,
                        actorId,
                        System.currentTimeMillis(),
                        reason,
                        paymentId,
                        id)
                == 1;
    }

    static void close(Connection c, long id, LocalDate day, String note) throws SQLException {
        update(
                c,
                "UPDATE leases SET checked_out=?,closed_by=?,closed_at=?,closing_note=? WHERE id=?",
                day.toString(),
                Actor.current().id(),
                System.currentTimeMillis(),
                note,
                id);
    }

    static void cancelRenewal(Connection c, long id, LocalDate date) throws SQLException {
        update(c, "UPDATE lease_renewals SET cancelled_on=? WHERE renewal_id=?", date.toString(), id);
    }
}
