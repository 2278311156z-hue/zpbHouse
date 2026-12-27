package io.zpb.house;

import static io.zpb.house.HouseForm.field;
import static io.zpb.house.LeaseBook.cents;
import static io.zpb.house.LeaseBook.date;
import static io.zpb.house.LeaseBook.today;
import static io.zpb.house.LeaseQueries.load;

import io.zpb.house.LeaseApi.Checkout;
import io.zpb.house.LeaseApi.Detail;
import io.zpb.house.LeaseApi.Edit;
import io.zpb.house.LeaseApi.Receipt;
import io.zpb.house.LeaseApi.Settlement;
import io.zpb.house.LeaseApi.Sign;
import io.zpb.house.LeaseApi.VoidInput;
import io.zpb.house.LeaseBook.Lease;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;

/** 租约变更、收退款、退租以及房源状态同步共用同一写事务。 */
final class LeaseService {
    private final HouseStore store;

    LeaseService(HouseStore store) {
        this.store = store;
    }

    private static void checkDates(Connection c, long house, long except, LeaseTerms terms) throws SQLException {
        var overlap = LeaseRepository.findOverlap(c, house, except, terms);
        if (overlap != null) {
            throw new ApiError(409, "租期与已有租约重叠（" + overlap.start() + " 至 " + overlap.end() + "）");
        }
    }

    Detail sign(Sign form) throws SQLException {
        var terms = LeaseTerms.validate(
                form.tenant(),
                form.phone(),
                form.start(),
                form.end(),
                form.rent(),
                form.deposit(),
                form.cycle(),
                form.notes());
        return store.tx(true, c -> {
            HouseStore.activeHouse(c, form.houseId());
            checkDates(c, form.houseId(), 0, terms);
            if (!LeaseRepository.matchesHouseVersion(c, form.houseId(), form.houseVersion())) {
                throw new ApiError(409, "房源已修改，请重新选择");
            }
            long id = LeaseRepository.insert(c, form.houseId(), terms);
            store.syncStatus(c, form.houseId(), "签订租约 #" + id);
            return load(c, id);
        });
    }

    Detail renew(long id, Edit form) throws SQLException {
        var terms = LeaseTerms.validate(
                form.tenant(),
                form.phone(),
                form.start(),
                form.end(),
                form.rent(),
                form.deposit(),
                form.cycle(),
                form.notes());
        return store.tx(true, c -> {
            var previous = changing(c, id, form.version());
            if (previous.checkedOut() != null) throw new ApiError(409, "已退租或已取消的租约不能续租");
            if (previous.renewalId() != 0) throw new ApiError(409, "已办理续租，请在新租约上操作");
            if (terms.start().compareTo(previous.end()) <= 0) throw new ApiError(400, "续租起租日必须晚于原租约到期日");
            checkDates(c, previous.houseId(), 0, terms);
            long next = LeaseRepository.insert(c, previous.houseId(), terms);
            LeaseRepository.addRenewal(c, id, next);
            store.syncStatus(
                    c,
                    previous.houseId(),
                    "续租 #" + id + " → #" + next + "（" + terms.start() + " 至 " + terms.end() + "）");
            return load(c, next);
        });
    }

    // 只在 BEGIN IMMEDIATE 写事务内调用，直到提交前不会有其他写入。
    private static Detail current(Connection c, long id, long version) throws SQLException {
        Detail detail = load(c, id);
        if (detail.lease().version() != version) throw new ApiError(409, "租约或收款记录已更新，请关闭窗口后重新打开核对");
        HouseStore.activeHouse(c, detail.lease().houseId());
        return detail;
    }

    private static Lease changing(Connection c, long id, long version) throws SQLException {
        Lease lease = current(c, id, version).lease();
        LeaseRepository.incrementVersion(c, id);
        return lease;
    }

    Detail edit(long id, Edit form) throws SQLException {
        var terms = LeaseTerms.validate(
                form.tenant(),
                form.phone(),
                form.start(),
                form.end(),
                form.rent(),
                form.deposit(),
                form.cycle(),
                form.notes());
        return store.tx(true, c -> {
            var before = current(c, id, form.version());
            var old = before.lease();
            var changes = terms.changesFrom(old);
            if (changes.isEmpty()) return before;
            boolean datesChanged =
                    !old.start().equals(terms.start()) || !old.end().equals(terms.end());
            checkEdit(c, old, terms, datesChanged);
            LeaseRepository.updateTerms(c, id, terms);
            // 只按新条款重算账单，保留原始流水。校验不通过时，租约及版本号一并回滚。
            var detail = load(c, id);
            checkReceipts(old, detail.lease());
            String event = "修改租约 #" + id + " " + String.join("、", changes);
            if (datesChanged) store.syncStatus(c, old.houseId(), event);
            else HouseStore.event(c, old.houseId(), event);
            return detail;
        });
    }

    private static void checkEdit(Connection c, Lease old, LeaseTerms terms, boolean datesChanged) throws SQLException {
        if (old.finished()) {
            if (datesChanged
                    || old.rent() != terms.rent()
                    || old.deposit() != terms.deposit()
                    || old.cycle() != terms.cycle()) throw new ApiError(409, "已结束或已退租的租约只能修改租客信息和备注");
        } else if (datesChanged) {
            // 不允许把新旧两份租约的先后顺序调换，或通过提前到期绕过正常的退租结算。
            if (old.previousId() != 0
                    && terms.start().compareTo(load(c, old.previousId()).lease().end()) <= 0)
                throw new ApiError(409, "续租起租日必须晚于原租约到期日");
            if (old.renewalId() != 0
                    && (terms.end().compareTo(load(c, old.renewalId()).lease().start()) >= 0
                            || terms.end().compareTo(today().toString()) < 0))
                throw new ApiError(409, "到期日不能早于今天，也不能与已签的续租期重叠");
            checkDates(c, old.houseId(), old.id(), terms);
        }
    }

    private static void checkReceipts(Lease old, Lease updated) {
        if (old.finished()) return;
        if (updated.balance().total() < old.received())
            throw new ApiError(400, "修改后的租金总额不能低于已收租金 " + BigDecimal.valueOf(old.received(), 2) + " 元");
        if (updated.deposit() < old.held())
            throw new ApiError(400, "约定押金不能低于已收押金 " + BigDecimal.valueOf(old.held(), 2) + " 元");
    }

    Detail receive(long id, Receipt form) throws SQLException {
        String kind = field(form.kind(), "款项", 4, true);
        long amount = cents(form.amount(), "金额", false);
        LocalDate paid = date(form.paidOn(), "收付日期");
        if (paid.isAfter(today())) throw new ApiError(400, "收付日期不能晚于今天");
        String note = field(form.note(), "流水备注", 500, false);
        return store.tx(true, c -> {
            var lease = changing(c, id, form.version());
            long limit =
                    switch (kind) {
                        case "租金" -> lease.balance().total() - lease.received();
                        case "押金" -> lease.depositDue();
                        case "退租金" -> lease.received() - lease.balance().total();
                        case "退押金" -> lease.finished() ? lease.held() : 0;
                        default -> throw new ApiError(400, "请选择款项");
                    };
            if (amount > limit) throw new ApiError(400, "金额超过可登记的" + kind + "余额");
            boolean refund = kind.startsWith("退");
            LeaseRepository.addPayment(c, id, refund ? kind.substring(1) : kind, refund ? -amount : amount, paid, note);
            HouseStore.event(
                    c, lease.houseId(), "租约 #" + id + " 登记" + kind + " " + BigDecimal.valueOf(amount, 2) + " 元");
            return load(c, id);
        });
    }

    Detail cancel(long id, long paymentId, VoidInput form) throws SQLException {
        var actor = Actor.requireAdmin();
        String reason = field(form.reason(), "作废原因", 500, true);
        return store.tx(true, c -> {
            var lease = changing(c, id, form.version());
            if (!LeaseRepository.voidPayment(c, id, paymentId, actor.id(), reason))
                throw new ApiError(409, "该流水不存在或已作废");
            Detail after = load(c, id);
            if (after.lease().received() < 0 || after.lease().held() < 0)
                throw new ApiError(409, "该笔款项已退款，请先核对并作废对应的退款记录");
            HouseStore.event(c, lease.houseId(), "租约 #" + id + " 作废流水 #" + paymentId);
            return after;
        });
    }

    private static void checkEnd(Lease lease, LocalDate day) {
        if (lease.finished()) throw new ApiError(409, "该租约已结束");
        if (lease.renewalId() != 0) throw new ApiError(409, "请先取消后续租约的预约");
        LocalDate start = LocalDate.parse(lease.start());
        if (day.isAfter(today())
                || day.isAfter(LocalDate.parse(lease.end()))
                || (!start.isAfter(today()) && day.isBefore(start))) throw new ApiError(400, "最后租住日必须在租期内且不能晚于今天");
    }

    Settlement preview(long id, String date) throws SQLException {
        LocalDate day = date(date, "最后租住日");
        return store.tx(false, c -> {
            var lease = load(c, id).lease();
            checkEnd(lease, day);
            long total = LeaseBook.balance(
                            LocalDate.parse(lease.start()),
                            day,
                            lease.cycle(),
                            lease.rent(),
                            lease.received(),
                            today(),
                            null)
                    .total();
            return new Settlement(lease.version(), total, total - lease.received(), lease.held());
        });
    }

    Detail checkout(long id, Checkout form) throws SQLException {
        LocalDate day = date(form.date(), "最后租住日");
        String note = field(form.note(), "退租备注", 500, false);
        return store.tx(true, c -> {
            var lease = changing(c, id, form.version());
            checkEnd(lease, day);
            boolean cancelled = LocalDate.parse(lease.start()).isAfter(today());
            LeaseRepository.close(c, id, day, note);
            if (cancelled && lease.previousId() != 0) {
                LeaseRepository.cancelRenewal(c, id, today());
                LeaseRepository.incrementVersion(c, lease.previousId());
            }
            store.syncStatus(c, lease.houseId(), (cancelled ? "取消预约 #" : "办理退租 #") + id);
            return load(c, id);
        });
    }
}
