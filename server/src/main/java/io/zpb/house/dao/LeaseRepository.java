package io.zpb.house.dao;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.zpb.house.dao.entity.LeaseEntity;
import io.zpb.house.dao.entity.LeasePageFilter;
import io.zpb.house.dao.entity.LeasePaymentEntity;
import io.zpb.house.dao.entity.LeaseRenewalEntity;
import io.zpb.house.dao.entity.LeaseRow;
import io.zpb.house.dao.entity.LeaseTotals;
import io.zpb.house.dao.entity.RentCash;
import io.zpb.house.dao.entity.RentSchedule;
import io.zpb.house.dao.entity.RentTerms;
import io.zpb.house.dao.mapper.LeaseMapper;
import io.zpb.house.dao.mapper.LeasePageMapper;
import io.zpb.house.dao.mapper.LeasePageMapper.Snapshot;
import io.zpb.house.dao.mapper.LeasePaymentMapper;
import io.zpb.house.dao.mapper.LeaseRenewalMapper;
import io.zpb.house.model.Actor;
import io.zpb.house.model.LeaseModels.Lease;
import io.zpb.house.model.LeaseTerms;
import io.zpb.house.model.RentPeriod;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

/** 租约写入所需的查询和更新，沿用业务层传入的事务连接。 */
public final class LeaseRepository {
    private LeaseRepository() {}

    public static List<RentSchedule> rentSchedules(Connection c) throws SQLException {
        return Mappers.call(c, LeaseMapper.class, LeaseMapper::rentSchedules);
    }

    public static List<String> rentPaymentYears(Connection c) throws SQLException {
        return Mappers.call(c, LeasePaymentMapper.class, LeasePaymentMapper::rentPaymentYears);
    }

    public static List<RentTerms> rentTerms(Connection c, RentPeriod period) throws SQLException {
        String first = period.first().toString();
        String last = period.last().toString();
        return Mappers.call(c, LeaseMapper.class, mapper -> mapper.rentTerms(first, last));
    }

    public static RentCash rentCash(Connection c, RentPeriod period) throws SQLException {
        String first = period.first().toString();
        String last = period.last().toString();
        return Mappers.call(c, LeasePaymentMapper.class, mapper -> mapper.rentCash(first, last));
    }

    public static LeaseRow detail(Connection c, long id) throws SQLException {
        return Mappers.call(c, LeaseMapper.class, mapper -> mapper.detail(id));
    }

    public static List<LeasePaymentMapper.Payment> payments(Connection c, long id) throws SQLException {
        return Mappers.call(c, LeasePaymentMapper.class, mapper -> mapper.forLease(id));
    }

    public static List<LeaseRow> missing(Connection c, long cursor) throws SQLException {
        return Mappers.call(c, LeasePageMapper.class, m -> m.missing(cursor));
    }

    public static void index(Connection c, List<Lease> leases) throws SQLException {
        var rows = leases.stream()
                .map(lease -> new Snapshot(
                        lease.id(),
                        lease.version(),
                        lease.balance().nextDate(),
                        lease.deposit() > lease.held(),
                        lease.held() > 0 || lease.received() > lease.balance().total()))
                .toList();
        Mappers.call(c, LeasePageMapper.class, mapper -> {
            mapper.index(rows);
            return null;
        });
    }

    public static LeaseTotals totals(Connection c, LeasePageFilter filter) throws SQLException {
        return Mappers.call(c, LeasePageMapper.class, mapper -> mapper.totals(filter));
    }

    public static List<LeaseRow> page(Connection c, LeasePageFilter filter, String tab, int size, long offset)
            throws SQLException {
        return Mappers.call(c, LeasePageMapper.class, mapper -> mapper.page(filter, tab, size, offset));
    }

    public static List<Long> starting(Connection c, LocalDate day) throws SQLException {
        return Mappers.call(c, LeaseMapper.class, mapper -> mapper.starting(day.toString()));
    }

    public static String earliestStart(Connection c, long id, LocalDate day) throws SQLException {
        return Mappers.call(c, LeaseMapper.class, mapper -> mapper.earliestStart(id, day.toString()));
    }

    public static List<LeaseRow> forHouse(Connection c, long id) throws SQLException {
        return Mappers.call(c, LeaseMapper.class, mapper -> mapper.forHouse(id));
    }

    public record Overlap(String start, String end) {}

    public static Overlap findOverlap(Connection c, long house, long except, LeaseTerms terms) throws SQLException {
        var period = Mappers.call(
                c, LeaseMapper.class, mapper -> mapper.findOverlap(house, except, terms.start(), terms.end()));
        return period == null ? null : new Overlap(period.start(), period.end());
    }

    public static boolean matchesHouseVersion(Connection c, long houseId, long expected) throws SQLException {
        return Mappers.call(c, LeaseMapper.class, mapper -> mapper.matchesHouseVersion(houseId, expected));
    }

    public static long insert(Connection c, long houseId, LeaseTerms terms) throws SQLException {
        var lease = fromTerms(terms);
        lease.setHouseId(houseId);
        lease.setCreatorId(Actor.current().id());
        lease.setCreatedAt(System.currentTimeMillis());
        Long id = Mappers.call(c, LeaseMapper.class, mapper -> mapper.insertReturningId(lease));
        if (id == null) throw new SQLException("签约失败");
        return id;
    }

    private static LeaseEntity fromTerms(LeaseTerms terms) {
        var lease = new LeaseEntity();
        lease.setTenant(terms.tenant());
        lease.setPhone(terms.phone());
        lease.setStartDate(terms.start());
        lease.setEndDate(terms.end());
        lease.setRent(terms.rent());
        lease.setDeposit(terms.deposit());
        lease.setCycle(terms.cycle());
        lease.setNotes(terms.notes());
        return lease;
    }

    public static void addRenewal(Connection c, long id, long next) throws SQLException {
        var link = new LeaseRenewalEntity();
        link.setPreviousId(id);
        link.setRenewalId(next);
        Mappers.call(c, LeaseRenewalMapper.class, mapper -> mapper.insert(link));
    }

    public static void incrementVersion(Connection c, long id) throws SQLException {
        Mappers.call(
                c,
                LeaseMapper.class,
                mapper -> mapper.update(Wrappers.lambdaUpdate(LeaseEntity.class)
                        .setIncrBy(LeaseEntity::getVersion, 1)
                        .eq(LeaseEntity::getId, id)));
    }

    public static void updateTerms(Connection c, long id, LeaseTerms terms) throws SQLException {
        // 只写入本次提交的条款，已收款、签约人和退租信息均保持原值。
        var changes = fromTerms(terms);
        Mappers.call(
                c,
                LeaseMapper.class,
                mapper -> mapper.update(
                        changes,
                        Wrappers.lambdaUpdate(LeaseEntity.class)
                                .setIncrBy(LeaseEntity::getVersion, 1)
                                .eq(LeaseEntity::getId, id)));
    }

    public static void addPayment(Connection c, long id, String category, long delta, LocalDate paid, String note)
            throws SQLException {
        var payment = new LeasePaymentEntity();
        payment.setLeaseId(id);
        payment.setCategory(category);
        payment.setDelta(delta);
        payment.setPaidOn(paid.toString());
        payment.setNote(note);
        payment.setOperatorId(Actor.current().id());
        payment.setCreatedAt(System.currentTimeMillis());
        Mappers.call(c, LeasePaymentMapper.class, mapper -> mapper.insert(payment));
    }

    public static boolean voidPayment(Connection c, long id, long paymentId, long actorId, String reason)
            throws SQLException {
        int changed = Mappers.call(
                c,
                LeasePaymentMapper.class,
                mapper -> mapper.update(Wrappers.lambdaUpdate(LeasePaymentEntity.class)
                        .set(LeasePaymentEntity::getVoidedBy, actorId)
                        .set(LeasePaymentEntity::getVoidedAt, System.currentTimeMillis())
                        .set(LeasePaymentEntity::getReason, reason)
                        .eq(LeasePaymentEntity::getId, paymentId)
                        .eq(LeasePaymentEntity::getLeaseId, id)
                        .isNull(LeasePaymentEntity::getVoidedAt)));
        return changed == 1;
    }

    public static void close(Connection c, long id, LocalDate day, String note) throws SQLException {
        Mappers.call(
                c,
                LeaseMapper.class,
                mapper -> mapper.update(Wrappers.lambdaUpdate(LeaseEntity.class)
                        .set(LeaseEntity::getCheckedOut, day.toString())
                        .set(LeaseEntity::getClosedBy, Actor.current().id())
                        .set(LeaseEntity::getClosedAt, System.currentTimeMillis())
                        .set(LeaseEntity::getClosingNote, note)
                        .eq(LeaseEntity::getId, id)));
    }

    public static void cancelRenewal(Connection c, long id, LocalDate date) throws SQLException {
        Mappers.call(
                c,
                LeaseRenewalMapper.class,
                mapper -> mapper.update(Wrappers.lambdaUpdate(LeaseRenewalEntity.class)
                        .set(LeaseRenewalEntity::getCancelledOn, date.toString())
                        .eq(LeaseRenewalEntity::getRenewalId, id)));
    }
}
