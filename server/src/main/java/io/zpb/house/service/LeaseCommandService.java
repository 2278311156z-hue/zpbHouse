package io.zpb.house.service;

import static io.zpb.house.model.HouseForm.field;
import static io.zpb.house.model.LeaseTerms.cents;
import static io.zpb.house.model.LeaseTerms.date;
import static io.zpb.house.service.LeaseQueries.load;
import static io.zpb.house.service.LeaseService.today;

import io.zpb.house.dao.LeaseRepository;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.LeaseModels.Lease;
import io.zpb.house.model.LeaseTerms;
import io.zpb.house.model.dto.LeaseRequests.Checkout;
import io.zpb.house.model.dto.LeaseRequests.Receipt;
import io.zpb.house.model.dto.LeaseRequests.VoidInput;
import io.zpb.house.model.vo.LeaseViews.Detail;
import io.zpb.house.model.vo.LeaseViews.Settlement;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

/** 校验租约、流水与退租。表单在加锁前规范化，涉及现有数据的检查与写入必须使用调用方的同一事务连接。 */
@Service
public final class LeaseCommandService {
    public record Renewal(long houseId, long leaseId) {}

    public record Revision(Detail detail, List<String> changes, boolean datesChanged) {}

    public record Payment(long version, String kind, long amountCents, LocalDate paid, String note) {}

    public record Closing(long version, LocalDate day, String note) {}

    public record ClosedLease(long houseId, boolean cancelled) {}

    private static void checkDates(Connection c, long house, long except, LeaseTerms terms) throws SQLException {
        var overlap = LeaseRepository.findOverlap(c, house, except, terms);
        if (overlap != null) {
            throw new ApiError(409, "租期与已有租约重叠（" + overlap.start() + " 至 " + overlap.end() + "）");
        }
    }

    /** 在修改事务内同步账务索引。索引失败时流水也随事务回滚。 */
    public Detail indexBalance(Connection c, Detail detail) throws SQLException {
        LeaseRepository.index(c, List.of(detail.lease()));
        return detail;
    }

    public long sign(Connection c, long houseId, long houseVersion, LeaseTerms terms) throws SQLException {
        HouseRecords.activeHouse(c, houseId);
        checkDates(c, houseId, 0, terms);
        if (!LeaseRepository.matchesHouseVersion(c, houseId, houseVersion)) {
            throw new ApiError(409, "房源已修改，请重新选择");
        }
        return LeaseRepository.insert(c, houseId, terms);
    }

    public Renewal renew(Connection c, long id, long version, LeaseTerms terms) throws SQLException {
        var previous = changing(c, id, version);
        if (previous.checkedOut() != null) throw new ApiError(409, "已退租或已取消的租约不能续租");
        if (previous.renewalId() != 0) throw new ApiError(409, "已办理续租，请在新租约上操作");
        if (terms.start().compareTo(previous.end()) <= 0) throw new ApiError(400, "续租起租日必须晚于原租约到期日");
        checkDates(c, previous.houseId(), 0, terms);
        long next = LeaseRepository.insert(c, previous.houseId(), terms);
        LeaseRepository.addRenewal(c, id, next);
        refreshPrevious(c, id);
        return new Renewal(previous.houseId(), next);
    }

    // 续租关系改变了原约版本。只读取计算余额所需的合计，不展开逐笔流水。
    private static void refreshPrevious(Connection c, long id) throws SQLException {
        var row = LeaseRepository.detail(c, id);
        LeaseRepository.index(c, List.of(LeaseService.read(row, today(), null)));
    }

    // 只在 BEGIN IMMEDIATE 写事务内调用，直到提交前不会有其他写入。
    private static Detail current(Connection c, long id, long version) throws SQLException {
        Detail detail = load(c, id);
        if (detail.lease().version() != version) throw new ApiError(409, "租约或收款记录已更新，请关闭窗口后重新打开核对");
        HouseRecords.activeHouse(c, detail.lease().houseId());
        return detail;
    }

    private static Lease changing(Connection c, long id, long version) throws SQLException {
        Lease lease = current(c, id, version).lease();
        LeaseRepository.incrementVersion(c, id);
        return lease;
    }

    public Revision edit(Connection c, long id, long version, LeaseTerms terms) throws SQLException {
        var before = current(c, id, version);
        var old = before.lease();
        var changes = terms.changesFrom(old);
        if (changes.isEmpty()) return new Revision(before, changes, false);
        boolean datesChanged = !old.start().equals(terms.start()) || !old.end().equals(terms.end());
        checkEdit(c, old, terms, datesChanged);
        LeaseRepository.updateTerms(c, id, terms);
        // 只按新条款重算账单，保留原始流水。校验不通过时，租约及版本号一并回滚。
        var detail = load(c, id);
        checkReceipts(old, detail.lease());
        return new Revision(detail, changes, datesChanged);
    }

    private static void checkEdit(Connection c, Lease old, LeaseTerms terms, boolean datesChanged) throws SQLException {
        if (old.finished()) {
            boolean priceChanged =
                    old.rent() != terms.rent() || old.deposit() != terms.deposit() || old.cycle() != terms.cycle();
            if (datesChanged || priceChanged) {
                throw new ApiError(409, "已结束或已退租的租约只能修改租客信息和备注");
            }
            return;
        }
        if (!datesChanged) return;
        // 不允许调换新旧租约的先后顺序，或通过提前到期绕过正常的退租结算。
        if (old.previousId() != 0
                && terms.start().compareTo(load(c, old.previousId()).lease().end()) <= 0) {
            throw new ApiError(409, "续租起租日必须晚于原租约到期日");
        }
        if (old.renewalId() != 0) {
            String nextStart = load(c, old.renewalId()).lease().start();
            if (terms.end().compareTo(nextStart) >= 0 || terms.end().compareTo(today().toString()) < 0) {
                throw new ApiError(409, "到期日不能早于今天，也不能与已签的续租期重叠");
            }
        }
        checkDates(c, old.houseId(), old.id(), terms);
    }

    private static void checkReceipts(Lease old, Lease updated) {
        if (old.finished()) return;
        if (updated.balance().total() < old.received()) {
            throw new ApiError(400, "修改后的租金总额不能低于已收租金 " + BigDecimal.valueOf(old.received(), 2) + " 元");
        }
        if (updated.deposit() < old.held()) {
            throw new ApiError(400, "约定押金不能低于已收押金 " + BigDecimal.valueOf(old.held(), 2) + " 元");
        }
    }

    public Payment validatePayment(Receipt form) {
        String kind = field(form.kind(), "款项", 4, true);
        long amount = cents(form.amount(), "金额", false);
        LocalDate paid = date(form.paidOn(), "收付日期");
        if (paid.isAfter(today())) throw new ApiError(400, "收付日期不能晚于今天");
        String note = field(form.note(), "流水备注", 500, false);
        return new Payment(form.version(), kind, amount, paid, note);
    }

    /** 登记实收或退款，返回需要写入修改日志的房源 ID。 */
    public long receive(Connection c, long id, Payment payment) throws SQLException {
        String kind = payment.kind();
        long amount = payment.amountCents();
        var lease = changing(c, id, payment.version());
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
        LeaseRepository.addPayment(
                c, id, refund ? kind.substring(1) : kind, refund ? -amount : amount, payment.paid(), payment.note());
        return lease.houseId();
    }

    /** 先校验权限再检查原因，保持非管理员的错误响应。 */
    public VoidInput validateCancellation(VoidInput form) {
        Actor.requireAdmin();
        return new VoidInput(form.version(), field(form.reason(), "作废原因", 500, true));
    }

    public Detail cancel(Connection c, long id, long paymentId, VoidInput cancellation) throws SQLException {
        long actorId = Actor.requireAdmin().id();
        changing(c, id, cancellation.version());
        if (!LeaseRepository.voidPayment(c, id, paymentId, actorId, cancellation.reason())) {
            throw new ApiError(409, "该流水不存在或已作废");
        }
        Detail after = load(c, id);
        if (after.lease().received() < 0 || after.lease().held() < 0) {
            throw new ApiError(409, "该笔款项已退款，请先核对并作废对应的退款记录");
        }
        return after;
    }

    private static void checkEnd(Lease lease, LocalDate day) {
        if (lease.finished()) throw new ApiError(409, "该租约已结束");
        if (lease.renewalId() != 0) throw new ApiError(409, "请先取消后续租约的预约");
        LocalDate start = LocalDate.parse(lease.start());
        boolean beforeActiveLease = !start.isAfter(today()) && day.isBefore(start);
        if (day.isAfter(today()) || day.isAfter(LocalDate.parse(lease.end())) || beforeActiveLease) {
            throw new ApiError(400, "最后租住日必须在租期内且不能晚于今天");
        }
    }

    /** 预览与退租共用最后租住日校验，预览不修改流水。 */
    public Settlement preview(Connection c, long id, LocalDate day) throws SQLException {
        var lease = load(c, id).lease();
        checkEnd(lease, day);
        long total = LeaseService.balance(
                        LocalDate.parse(lease.start()),
                        day,
                        lease.cycle(),
                        lease.rent(),
                        lease.received(),
                        today(),
                        null)
                .total();
        return new Settlement(lease.version(), total, total - lease.received(), lease.held());
    }

    public Closing validateClosing(Checkout form) {
        LocalDate day = date(form.date(), "最后租住日");
        String note = field(form.note(), "退租备注", 500, false);
        return new Closing(form.version(), day, note);
    }

    public ClosedLease checkout(Connection c, long id, Closing closing) throws SQLException {
        var lease = changing(c, id, closing.version());
        checkEnd(lease, closing.day());
        boolean cancelled = LocalDate.parse(lease.start()).isAfter(today());
        LeaseRepository.close(c, id, closing.day(), closing.note());
        if (cancelled && lease.previousId() != 0) {
            LeaseRepository.cancelRenewal(c, id, today());
            LeaseRepository.incrementVersion(c, lease.previousId());
            refreshPrevious(c, lease.previousId());
        }
        return new ClosedLease(lease.houseId(), cancelled);
    }
}
