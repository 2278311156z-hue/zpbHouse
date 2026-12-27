package io.zpb.house.facade;

import static io.zpb.house.service.LeaseQueries.load;

import io.zpb.house.model.LeaseTerms;
import io.zpb.house.model.dto.LeaseRequests.Checkout;
import io.zpb.house.model.dto.LeaseRequests.Edit;
import io.zpb.house.model.dto.LeaseRequests.Receipt;
import io.zpb.house.model.dto.LeaseRequests.Sign;
import io.zpb.house.model.dto.LeaseRequests.VoidInput;
import io.zpb.house.model.vo.LeaseViews.Detail;
import io.zpb.house.model.vo.LeaseViews.Settlement;
import io.zpb.house.service.BusinessTransactions;
import io.zpb.house.service.HouseRecords;
import io.zpb.house.service.LeaseCommandService;
import java.math.BigDecimal;
import java.sql.SQLException;
import org.springframework.stereotype.Service;

/** 协调租约、房源状态和修改日志。所有变更与写后详情共用同一事务。 */
@Service
public record LeaseFacade(BusinessTransactions transactions, HouseRecords houses, LeaseCommandService commands) {
    public Detail sign(Sign form) throws SQLException {
        var terms = LeaseTerms.validate(form);
        return transactions.write(c -> {
            long id = commands.sign(c, form.houseId(), form.houseVersion(), terms);
            houses.syncStatus(c, form.houseId(), "签订租约 #" + id);
            return commands.indexBalance(c, load(c, id));
        });
    }

    public Detail renew(long id, Edit form) throws SQLException {
        var terms = LeaseTerms.validate(form);
        return transactions.write(c -> {
            var renewal = commands.renew(c, id, form.version(), terms);
            long next = renewal.leaseId();
            houses.syncStatus(
                    c,
                    renewal.houseId(),
                    "续租 #" + id + " → #" + next + "（" + terms.start() + " 至 " + terms.end() + "）");
            return commands.indexBalance(c, load(c, next));
        });
    }

    public Detail edit(long id, Edit form) throws SQLException {
        var terms = LeaseTerms.validate(form);
        return transactions.write(c -> {
            var revision = commands.edit(c, id, form.version(), terms);
            if (revision.changes().isEmpty()) return revision.detail();
            long houseId = revision.detail().lease().houseId();
            String event = "修改租约 #" + id + " " + String.join("、", revision.changes());
            if (revision.datesChanged()) {
                houses.syncStatus(c, houseId, event);
            } else {
                HouseRecords.event(c, houseId, event);
            }
            return commands.indexBalance(c, revision.detail());
        });
    }

    public Detail receive(long id, Receipt form) throws SQLException {
        var payment = commands.validatePayment(form);
        return transactions.write(c -> {
            long houseId = commands.receive(c, id, payment);
            var amount = BigDecimal.valueOf(payment.amountCents(), 2);
            HouseRecords.event(c, houseId, "租约 #" + id + " 登记" + payment.kind() + " " + amount + " 元");
            return commands.indexBalance(c, load(c, id));
        });
    }

    public Detail cancel(long id, long paymentId, VoidInput form) throws SQLException {
        var cancellation = commands.validateCancellation(form);
        return transactions.write(c -> {
            var detail = commands.cancel(c, id, paymentId, cancellation);
            HouseRecords.event(c, detail.lease().houseId(), "租约 #" + id + " 作废流水 #" + paymentId);
            return commands.indexBalance(c, detail);
        });
    }

    public Settlement preview(long id, String date) throws SQLException {
        var day = LeaseTerms.date(date, "最后租住日");
        return transactions.read(c -> commands.preview(c, id, day));
    }

    public Detail checkout(long id, Checkout form) throws SQLException {
        var closing = commands.validateClosing(form);
        return transactions.write(c -> {
            var result = commands.checkout(c, id, closing);
            houses.syncStatus(c, result.houseId(), (result.cancelled() ? "取消预约 #" : "办理退租 #") + id);
            return commands.indexBalance(c, load(c, id));
        });
    }
}
