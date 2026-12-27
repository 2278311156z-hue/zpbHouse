package io.zpb.house.facade;

import static io.zpb.house.service.LeaseQueries.load;

import io.zpb.house.model.LeaseModels.Checkout;
import io.zpb.house.model.LeaseModels.Detail;
import io.zpb.house.model.LeaseModels.Edit;
import io.zpb.house.model.LeaseModels.Receipt;
import io.zpb.house.model.LeaseModels.Settlement;
import io.zpb.house.model.LeaseModels.Sign;
import io.zpb.house.model.LeaseModels.VoidInput;
import io.zpb.house.model.LeaseTerms;
import io.zpb.house.service.HouseService;
import io.zpb.house.service.LeaseCommandService;
import java.math.BigDecimal;
import java.sql.SQLException;
import org.springframework.stereotype.Service;

/** 协调租约、房源状态和修改日志。所有变更与写后详情共用同一事务。 */
@Service
public final class LeaseFacade {
    private final HouseService houses;
    private final LeaseCommandService commands;

    public LeaseFacade(HouseService houses, LeaseCommandService commands) {
        this.houses = houses;
        this.commands = commands;
    }

    public Detail sign(Sign form) throws SQLException {
        var terms = LeaseTerms.validate(form);
        return houses.tx(true, c -> {
            long id = commands.sign(c, form.houseId(), form.houseVersion(), terms);
            houses.syncStatus(c, form.houseId(), "签订租约 #" + id);
            return load(c, id);
        });
    }

    public Detail renew(long id, Edit form) throws SQLException {
        var terms = LeaseTerms.validate(form);
        return houses.tx(true, c -> {
            var renewal = commands.renew(c, id, form.version(), terms);
            long next = renewal.leaseId();
            houses.syncStatus(
                    c,
                    renewal.houseId(),
                    "续租 #" + id + " → #" + next + "（" + terms.start() + " 至 " + terms.end() + "）");
            return load(c, next);
        });
    }

    public Detail edit(long id, Edit form) throws SQLException {
        var terms = LeaseTerms.validate(form);
        return houses.tx(true, c -> {
            var revision = commands.edit(c, id, form.version(), terms);
            if (revision.changes().isEmpty()) return revision.detail();
            long houseId = revision.detail().lease().houseId();
            String event = "修改租约 #" + id + " " + String.join("、", revision.changes());
            if (revision.datesChanged()) {
                houses.syncStatus(c, houseId, event);
            } else {
                HouseService.event(c, houseId, event);
            }
            return revision.detail();
        });
    }

    public Detail receive(long id, Receipt form) throws SQLException {
        var payment = commands.validatePayment(form);
        return houses.tx(true, c -> {
            long houseId = commands.receive(c, id, payment);
            var amount = BigDecimal.valueOf(payment.amountCents(), 2);
            HouseService.event(c, houseId, "租约 #" + id + " 登记" + payment.kind() + " " + amount + " 元");
            return load(c, id);
        });
    }

    public Detail cancel(long id, long paymentId, VoidInput form) throws SQLException {
        var cancellation = commands.validateCancellation(form);
        return houses.tx(true, c -> {
            var detail = commands.cancel(c, id, paymentId, cancellation);
            HouseService.event(c, detail.lease().houseId(), "租约 #" + id + " 作废流水 #" + paymentId);
            return detail;
        });
    }

    public Settlement preview(long id, String date) throws SQLException {
        var day = LeaseTerms.date(date, "最后租住日");
        return houses.tx(false, c -> commands.preview(c, id, day));
    }

    public Detail checkout(long id, Checkout form) throws SQLException {
        var closing = commands.validateClosing(form);
        return houses.tx(true, c -> {
            var result = commands.checkout(c, id, closing);
            houses.syncStatus(c, result.houseId(), (result.cancelled() ? "取消预约 #" : "办理退租 #") + id);
            return load(c, id);
        });
    }
}
