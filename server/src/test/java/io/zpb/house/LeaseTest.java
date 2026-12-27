package io.zpb.house;

import static io.zpb.house.service.LeaseService.today;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.zpb.house.controller.ApiErrors;
import io.zpb.house.controller.LeaseController;
import io.zpb.house.dao.Db;
import io.zpb.house.dao.LeaseRepository;
import io.zpb.house.exception.ApiError;
import io.zpb.house.facade.LeaseFacade;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.LeaseModels;
import io.zpb.house.model.dto.LeaseRequests;
import io.zpb.house.service.HouseHistory;
import io.zpb.house.service.HouseService;
import io.zpb.house.service.LeaseCommandService;
import io.zpb.house.service.LeaseQueries;
import io.zpb.house.service.LeaseService;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

final class LeaseTest {
    @TempDir
    Path temp;

    private HouseService store;
    private LeaseController api;
    private Db db;
    private final JsonMapper mapper = JsonMapper.builder().build();

    private Actor as(int id) {
        var user = new Actor(id, "U" + id, "1880000000" + id, id == 1, false);
        var request = new MockHttpServletRequest();
        request.setAttribute(Actor.class.getName(), user);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return user;
    }

    private static LeaseController controller(HouseService houses) {
        return new LeaseController(
                new LeaseFacade(houses.transactions(), houses.records(), new LeaseCommandService()),
                new LeaseQueries(houses.transactions()));
    }

    @BeforeEach
    void init() throws Exception {
        db = new Db(temp.toString());
        try (var c = db.open()) {
            for (int i = 1; i <= 2; i++) {
                var actor = as(i);
                FixtureSql.update(
                        c,
                        "INSERT INTO users(id,name,phone,password_hash,admin,created_at) VALUES(?,?,?,?,?,?)",
                        i,
                        actor.name(),
                        actor.phone(),
                        "-",
                        actor.admin() ? 1 : 0,
                        0);
            }
        }
        store = TestServices.houses(db);
        api = controller(store);
        store.save(
                null,
                mapper.readValue(
                        """
                {"district":"雁塔区","community":"测试花园","building":"2","unit":"3","room":"801","floor":8,"address":"长安路1号",
                 "area":86.5,"bedrooms":2,"owners":[{"name":"郑先生","phone":"18000000001"}]}
                """,
                        HouseForm.class));
    }

    @AfterEach
    void close() {
        RequestContextHolder.resetRequestAttributes();
    }

    LeaseRequests.Sign sign(LocalDate start, LocalDate end) throws Exception {
        return new LeaseRequests.Sign(
                1,
                store.get(1).version(),
                "林女士",
                "18000000001",
                start.toString(),
                end.toString(),
                new BigDecimal("3000.01"),
                new BigDecimal("500"),
                1,
                "");
    }

    LeaseRequests.Receipt money(long version, String type, String amount) {
        return new LeaseRequests.Receipt(version, type, new BigDecimal(amount), today().toString(), "");
    }

    LeaseRequests.Edit edit(long version, LocalDate start, LocalDate end, String rent, String deposit, int cycle) {
        return new LeaseRequests.Edit(
                version,
                " 何先生 ",
                "18000000002",
                start.toString(),
                end.toString(),
                new BigDecimal(rent),
                new BigDecimal(deposit),
                cycle,
                "更正");
    }

    @Test
    void anchoredMonthEndProrationAndFifoAreExact() {
        LocalDate start = LocalDate.parse("2024-01-31");
        var bills = new ArrayList<LeaseModels.Bill>();
        var balance = LeaseService.balance(
                start, LocalDate.parse("2024-04-09"), 1, 300001, 400001, LocalDate.parse("2024-03-31"), bills);
        assertEquals(
                List.of(
                        new LeaseModels.Bill("2024-01-31", "2024-02-28", 300001, 300001),
                        new LeaseModels.Bill("2024-02-29", "2024-03-30", 300001, 100000),
                        new LeaseModels.Bill("2024-03-31", "2024-04-09", 100000, 0)),
                bills);
        assertEquals(700002, balance.total());
        assertEquals(300001, balance.due());
        assertEquals(200001, balance.overdue());
        var quarterly = LeaseService.balance(start, start.plusYears(1).minusDays(1), 3, 300001, 0, start, null);
        assertEquals(300001 * 12, quarterly.total());
        assertEquals(900003, quarterly.due());
        assertEquals(0, quarterly.overdue());
        assertEquals(
                700002,
                LeaseService.balance(start, start.plusDays(69), 6, 300001, 0, start, null)
                        .total());
    }

    @Test
    void signingGuardsOverlapDeletionAndAllowsAdjacentRenewalAndCancelledReservation() throws Exception {
        LocalDate day = today();
        api.sign(sign(day.minusDays(5), day.plusDays(5)));
        assertEquals("在租", store.get(1).form().status());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.sign(sign(day.plusDays(5), day.plusDays(8))))
                        .http());
        assertThrows(ApiError.class, () -> store.toggleDeleted(1, false));
        api.sign(sign(day.plusDays(6), day.plusDays(12)));
        assertEquals(2, api.page("测试", "即将到期", 1, 10).items().size());
        api.checkout(1, new LeaseRequests.Checkout(1, day.toString(), ""));
        assertEquals("待入住", store.get(1).form().status());
        assertEquals(
                0,
                api.checkout(2, new LeaseRequests.Checkout(1, day.toString(), "取消"))
                        .lease()
                        .balance()
                        .total());
        assertEquals("空置", store.get(1).form().status());
        api.sign(sign(day.plusDays(6), day.plusDays(12)));
        assertEquals("待入住", store.get(1).form().status());
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE leases SET start_date=? WHERE id=3", day.toString());
        }
        assertEquals("在租", TestServices.houses(db).get(1).form().status());
    }

    @Test
    void leaseToRefundIncludesRoleChecksCashGuardAndAudit() throws Exception {
        LocalDate day = today();
        var lease = api.sign(sign(day.minusDays(1), day.plusMonths(1)));
        assertTrue(lease.lease().balance().overdue() > 0);
        assertThrows(ApiError.class, () -> api.receive(1, money(1, "租金", "0.001")));
        api.receive(1, money(1, "押金", "500"));
        assertThrows(ApiError.class, () -> api.receive(1, money(2, "押金", "0.01")));
        assertThrows(ApiError.class, () -> api.receive(1, money(1, "租金", "3000")));
        api.receive(1, money(2, "租金", "1000"));
        api.receive(1, money(3, "租金", "2000.01"));
        assertEquals(0, api.page("", "已欠租", 1, 10).items().size());
        assertEquals(
                403,
                assertThrows(ApiError.class, () -> api.cancel(1, 3, new LeaseRequests.VoidInput(4, "作废")))
                        .http());
        as(1);
        var reversed = api.cancel(1, 3, new LeaseRequests.VoidInput(4, "测试"));
        assertEquals(200001, reversed.lease().balance().overdue());
        assertEquals("U1", reversed.payments().getFirst().voidedBy());
        as(2);
        var ended = api.checkout(1, new LeaseRequests.Checkout(5, day.toString(), "提前退租"));
        assertEquals("待结算", ended.lease().state());
        assertThrows(ApiError.class, () -> store.toggleDeleted(1, false));
        api.receive(1, money(6, "退押金", "500"));
        long credit = ended.lease().received() - ended.lease().balance().total();
        var settled =
                api.receive(1, money(7, "退租金", BigDecimal.valueOf(credit, 2).toPlainString()));
        assertEquals("已结束", settled.lease().state());
        as(1);
        assertThrows(ApiError.class, () -> api.cancel(1, 1, new LeaseRequests.VoidInput(8, "已退")));
        assertEquals(8, api.detail(1).lease().version());
        store.toggleDeleted(1, false);
        assertEquals("已结束", api.detail(1).lease().state());
    }

    @Test
    void monthlyRentSeparatesBillingPeriodsFromCashAndSkipsVoidsAndDeposits() throws Exception {
        var first = LocalDate.of(2024, 1, 31);
        var detail = api.sign(sign(first, LocalDate.of(2024, 4, 9)));
        var receiptDate = "2024-02-29";
        api.receive(1, new LeaseRequests.Receipt(1, "租金", new BigDecimal("4000.01"), receiptDate, ""));
        api.receive(1, new LeaseRequests.Receipt(2, "押金", new BigDecimal("500"), receiptDate, ""));
        api.receive(1, new LeaseRequests.Receipt(3, "租金", new BigDecimal("100"), receiptDate, ""));
        as(1);
        api.cancel(1, 3, new LeaseRequests.VoidInput(4, "作废"));
        var january = api.rentStatistics("2024-01");
        assertEquals(300001, january.billed());
        assertEquals(300001, january.paid());
        assertEquals(0, january.collected());
        var february = api.rentStatistics("2024-02");
        assertEquals(1, february.billCount());
        assertEquals(1, february.unpaidCount());
        assertEquals(300001, february.billed());
        assertEquals(100000, february.paid());
        assertEquals(200001, february.overdue());
        assertEquals(400001, february.collected());
        assertEquals(0, february.refunded());
        assertEquals(
                detail.bills().getLast().due(), api.rentStatistics("2024-03").billed());
        assertEquals(0, api.rentStatistics("2024-04").billCount());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.rentStatistics("2024-13"))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.rentStatistics("2024-1")).http());
    }

    @Test
    void monthlyRentUsesQuarterlyBillsAndActualCheckoutAndSeparatesRefunds() throws Exception {
        var start = LocalDate.of(2024, 1, 31);
        var end = LocalDate.of(2024, 7, 10);
        api.sign(sign(start, end));
        var quarterly = api.edit(1, edit(1, start, end, "3000.01", "500", 3));
        assertEquals(900003, api.rentStatistics("2024-01").billed());
        assertEquals(0, api.rentStatistics("2024-02").billCount());
        assertEquals(
                quarterly.bills().getLast().due(), api.rentStatistics("2024-04").billed());
        api.receive(1, new LeaseRequests.Receipt(2, "租金", new BigDecimal("4500"), "2024-01-30", ""));
        var closed = api.checkout(1, new LeaseRequests.Checkout(3, "2024-02-28", "提前退租"));
        api.receive(1, new LeaseRequests.Receipt(4, "退租金", new BigDecimal("1499.99"), "2024-03-01", ""));
        assertEquals(
                closed.lease().balance().total(), api.rentStatistics("2024-01").billed());
        assertEquals(0, api.rentStatistics("2024-04").billed());
        assertEquals(149999, api.rentStatistics("2024-03").refunded());
        assertEquals(149999, api.rentStatistics("2024").refunded());
        assertEquals(149999, api.rentStatistics("all").refunded());
        assertEquals(1, api.rentStatistics("all").billCount());
        var next = today().plusMonths(1);
        api.sign(sign(next, next.plusMonths(2)));
        var month = YearMonth.from(next).toString();
        assertEquals(0, api.rentStatistics(month).overdue());
        assertEquals(1, api.rentStatistics(month).unpaidCount());
        api.checkout(2, new LeaseRequests.Checkout(1, today().toString(), "取消"));
        assertEquals(0, api.rentStatistics(month).billCount());
    }

    @Test
    void rentYearOptionsContainOnlyCurrentAndActualBillingOrCashYearsInAscendingOrder() throws Exception {
        String current = String.valueOf(today().getYear());
        assertEquals(List.of(current), api.rentStatistics("all").years());
        var first = LocalDate.of(1998, 12, 31);
        var last = LocalDate.of(1999, 12, 30);
        api.sign(sign(first, last));
        api.edit(1, edit(1, first, last, "3000", "500", 12));
        // 年付跨年，1999 年没有新应收日。押金、已作废租金也不能单独产生年份。
        api.receive(1, new LeaseRequests.Receipt(2, "租金", new BigDecimal("2000"), "1997-12-31", ""));
        api.receive(1, new LeaseRequests.Receipt(3, "押金", new BigDecimal("500"), "1996-12-31", ""));
        api.receive(1, new LeaseRequests.Receipt(4, "租金", new BigDecimal("10"), "1995-12-31", ""));
        as(1);
        api.cancel(1, 3, new LeaseRequests.VoidInput(5, "作废"));
        assertEquals(
                List.of("1997", "1998", current), api.rentStatistics("1997-02").years());
        api.checkout(1, new LeaseRequests.Checkout(6, first.toString(), "提前退租"));
        api.receive(1, new LeaseRequests.Receipt(7, "退租金", new BigDecimal("100"), "2000-01-01", ""));
        int year = today().getYear() + 35;
        var future = LocalDate.of(year, 12, 31);
        api.sign(sign(future, future.plusYears(2)));
        var expected = List.of(
                "1997",
                "1998",
                "2000",
                current,
                String.valueOf(year),
                String.valueOf(year + 1),
                String.valueOf(year + 2));
        assertEquals(expected, api.rentStatistics("2000").years());
        assertEquals(expected, api.rentStatistics("all").years());
        api.checkout(2, new LeaseRequests.Checkout(1, today().toString(), "取消"));
        assertEquals(
                List.of("1997", "1998", "2000", current),
                api.rentStatistics("all").years());
    }

    @Test
    void annualAndAllRangesFollowBillDatesAndKeepPrepaymentsInTheirCashYear() throws Exception {
        var first = LocalDate.of(2023, 12, 31);
        var last = LocalDate.of(2024, 3, 16);
        api.sign(sign(first, last));
        var paid = api.receive(1, new LeaseRequests.Receipt(1, "租金", new BigDecimal("5000"), "2022-12-31", ""));
        api.receive(1, new LeaseRequests.Receipt(2, "押金", new BigDecimal("500"), "2024-01-01", ""));
        api.receive(1, new LeaseRequests.Receipt(3, "租金", new BigDecimal("10"), "2024-01-01", ""));
        as(1);
        api.cancel(1, 3, new LeaseRequests.VoidInput(4, "作废"));
        var previous = api.rentStatistics("2023");
        assertEquals(1, previous.billCount());
        assertEquals(300001, previous.billed());
        assertEquals(300001, previous.paid());
        assertEquals(0, previous.collected());
        var next = api.rentStatistics("2024");
        assertEquals(2, next.billCount());
        assertEquals(2, next.unpaidCount());
        assertEquals(199999, next.paid());
        assertEquals(next.billed() - 199999, next.overdue());
        assertEquals(
                api.rentStatistics("2024-01").billed()
                        + api.rentStatistics("2024-02").billed(),
                next.billed());
        assertEquals(500000, api.rentStatistics("2022").collected());
        assertEquals(0, api.rentStatistics("2022").billCount());
        var all = api.rentStatistics("all");
        assertEquals(3, all.billCount());
        assertEquals(previous.billed() + next.billed(), all.billed());
        assertEquals(paid.lease().balance().total(), all.billed());
        assertEquals(500000, all.paid());
        assertEquals(500000, all.collected());
        assertEquals(0, all.refunded());
        for (String invalid : List.of("0000", "123", "20251", "ALL", "2024-02-01", "")) {
            assertEquals(
                    400,
                    assertThrows(ApiError.class, () -> api.rentStatistics(invalid))
                            .http());
        }
    }

    @Test
    void concurrentSignSerializesOverlapCheck() throws Exception {
        var start = new CyclicBarrier(2);
        var form = sign(today(), today().plusDays(1));
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++)
                results.add(pool.submit(() -> {
                    as(2);
                    try {
                        start.await();
                        api.sign(form);
                        return 200;
                    } catch (ApiError e) {
                        return e.http();
                    } finally {
                        close();
                    }
                }));
            assertEquals(609, results.getFirst().get() + results.getLast().get());
        }
    }

    @Test
    void editRebuildsBillsPreservingCashAndRejectsStaleOrUnderfundedTerms() throws Exception {
        LocalDate day = today().withDayOfMonth(1), end = day.plusMonths(6).minusDays(1);
        api.sign(sign(day, day.plusYears(1).minusDays(1)));
        api.receive(1, money(1, "押金", "499.50"));
        var before = api.receive(1, money(2, "租金", "4000.08"));
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.edit(1, edit(2, day, end, "1200", "500", 1)))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.edit(1, edit(3, day, day, "1200", "500", 3)))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.edit(1, edit(3, day, end, "1200", "499.49", 3)))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.edit(1, edit(3, end, day, "1200", "500", 3)))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.edit(1, edit(3, day, end, "1200", "500", 2)))
                        .http());
        assertEquals(before, api.detail(1));
        var after = api.edit(1, edit(3, day, end, "1200.01", "600", 3));
        assertEquals(before.payments(), after.payments());
        assertEquals(4, after.lease().version());
        assertEquals(10050, after.lease().depositDue());
        assertEquals(720006, after.lease().balance().total());
        assertEquals(2, after.bills().size());
        assertEquals(360003, after.bills().getFirst().paid());
        assertEquals(40005, after.bills().getLast().paid());
        assertEquals(after, api.detail(1));
        assertEquals(
                "何先生", api.page("18000000002", "全部租约", 1, 10).items().getFirst().tenant());
        var history =
                new HouseHistory(store.transactions()).history(1, 0).items().getFirst();
        assertEquals("U2", history.actor());
        assertTrue(history.event().contains("修改租约 #1"));
        assertTrue(history.event().contains("3000.01 → 1200.01"));
        assertEquals(after, api.edit(1, edit(4, day, end, "1200.01", "600", 3)));
        assertEquals(
                history,
                new HouseHistory(store.transactions()).history(1, 0).items().getFirst());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.edit(1, edit(3, day, end, "1200.01", "600", 3)))
                        .http());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.receive(1, money(3, "租金", "1")))
                        .http());
    }

    @Test
    void editExcludesSelfButChecksOccupiedDatesAndSynchronizesHouse() throws Exception {
        LocalDate day = today(), end = day.plusDays(9);
        api.sign(sign(day.minusDays(10), day.plusDays(7)));
        api.checkout(1, new LeaseRequests.Checkout(1, day.minusDays(1).toString(), ""));
        api.sign(sign(day, end));
        api.sign(sign(end.plusDays(1), end.plusDays(5)));
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.edit(2, edit(1, day.minusDays(1), end, "3000", "0", 1)))
                        .http());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.edit(2, edit(1, day, end.plusDays(1), "3000", "0", 1)))
                        .http());
        api.edit(2, edit(1, day.plusDays(1), end, "3000", "0", 1));
        assertEquals("待入住", store.get(1).form().status());
        api.edit(2, edit(2, day, end, "3000", "0", 1));
        assertEquals("在租", store.get(1).form().status());
    }

    @Test
    void editingTenantAfterCheckoutKeepsRefundAndIndependentHouseStatus() throws Exception {
        LocalDate day = today(), end = day.plusMonths(3);
        api.sign(sign(day, end));
        api.receive(1, money(1, "租金", "3000"));
        var closed = api.checkout(1, new LeaseRequests.Checkout(2, day.toString(), ""));
        assertTrue(closed.lease().refund() > 0);
        var house = store.get(1);
        var data = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(house.form());
        data.put("version", house.version());
        data.put("status", "维修中");
        store.save(1L, mapper.treeToValue(data, HouseForm.class));
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.edit(1, edit(3, day, end, "3000", "500", 1)))
                        .http());
        var after = api.edit(1, edit(3, day, end, "3000.01", "500", 1));
        assertEquals(closed.lease().refund(), after.lease().refund());
        assertEquals(closed.payments(), after.payments());
        assertEquals("更正", after.lease().notes());
        assertEquals("维修中", store.get(1).form().status());
    }

    @Test
    void renewalKeepsOldLedgerReservesItsOwnDatesAndCanBeCancelled() throws Exception {
        var day = today();
        var end = day.plusDays(5);
        api.sign(sign(day, end));
        api.receive(1, money(1, "押金", "200"));
        var paid = api.receive(1, money(2, "租金", "100"));
        var next = edit(3, end.plusDays(1), end.plusYears(1), "3000.01", "0", 1);
        assertEquals(
                409,
                assertThrows(
                                ApiError.class,
                                () -> api.renew(1, edit(2, end.plusDays(1), end.plusYears(1), "2500", "0", 3)))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.renew(1, edit(3, end, end.plusYears(1), "2500", "0", 3)))
                        .http());
        var renewed = api.renew(1, next);
        assertEquals(1, renewed.lease().previousId());
        assertEquals(1, renewed.lease().houseId());
        assertEquals(0, renewed.lease().held());
        assertEquals(0, renewed.lease().received());
        assertTrue(renewed.payments().isEmpty());
        var source = api.detail(1);
        assertEquals(2, source.lease().renewalId());
        assertEquals("已续租", source.lease().state());
        assertFalse(source.lease().expiring());
        assertEquals(paid.bills(), source.bills());
        assertEquals(paid.payments(), source.payments());
        assertEquals("在租", store.get(1).form().status());
        assertEquals(409, assertThrows(ApiError.class, () -> api.renew(1, next)).http());
        assertEquals(
                409,
                assertThrows(
                                ApiError.class,
                                () -> api.renew(1, edit(4, end.plusYears(2), end.plusYears(3), "2500", "0", 3)))
                        .http());
        assertEquals(
                409,
                assertThrows(
                                ApiError.class,
                                () -> api.edit(2, edit(1, day.minusDays(3), day.minusDays(1), "2500", "0", 3)))
                        .http());
        assertThrows(ApiError.class, () -> api.checkout(1, new LeaseRequests.Checkout(4, day.toString(), "")));
        api.checkout(2, new LeaseRequests.Checkout(1, day.toString(), "取消续租"));
        assertTrue(api.detail(1).lease().expiring());
        assertEquals(0, api.detail(1).lease().renewalId());
        assertThrows(ApiError.class, () -> api.renew(2, edit(2, end.plusYears(2), end.plusYears(3), "2500", "0", 1)));
        api.renew(1, edit(5, end.plusDays(1), end.plusYears(1), "2500", "0", 3));
        assertEquals(3, api.detail(1).lease().renewalId());
        assertEquals(3, api.page("", "全部租约", 1, 10).items().size());
        assertEquals(1, controller(TestServices.houses(db)).detail(3).lease().previousId());
    }

    @Test
    void concurrentRenewalsProduceOneLinkedLeaseOnly() throws Exception {
        var day = today();
        api.sign(sign(day.minusDays(1), day));
        var submit = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 1; i <= 2; i++) {
                int actor = i;
                var args = edit(1, day.plusDays(i), day.plusYears(1), "2500", "0", 3);
                results.add(pool.submit(() -> {
                    as(actor);
                    try {
                        submit.await();
                        api.renew(1, args);
                        return 200;
                    } catch (ApiError e) {
                        return e.http();
                    } finally {
                        close();
                    }
                }));
            }
            assertEquals(
                    Set.of(200, 409),
                    Set.of(results.getFirst().get(), results.getLast().get()));
        }
        assertEquals(2, api.page("", "全部租约", 1, 10).items().size());
        assertEquals(2, api.detail(1).lease().renewalId());
    }

    @Test
    void expiredRenewalSettlesOldDepositWithoutChangingCurrentOccupancy() throws Exception {
        var day = today();
        var first = day.minusMonths(2).withDayOfMonth(1);
        api.sign(sign(first, first.plusMonths(1).minusDays(1)));
        api.receive(1, money(1, "押金", "500"));
        api.receive(1, money(2, "租金", "3000.01"));
        api.renew(1, edit(3, day, day.plusYears(1), "3400", "0", 3));
        assertEquals(0, api.page("", "待退租", 1, 10).items().size());
        var due = api.page("", "待结算", 1, 10).items().getFirst();
        assertTrue(due.finished());
        assertEquals(50000, due.refund());
        assertEquals(0, due.depositDue());
        assertThrows(ApiError.class, () -> api.edit(1, edit(4, first, day.minusDays(2), "2500", "0", 3)));
        var refund = api.receive(1, money(4, "退押金", "500"));
        assertEquals("已结束", refund.lease().state());
        assertEquals(3, refund.payments().size());
        assertEquals("在租", store.get(1).form().status());
        assertTrue(api.detail(2).payments().isEmpty());
        api.checkout(2, new LeaseRequests.Checkout(1, day.toString(), ""));
        assertEquals("空置", store.get(1).form().status());
    }

    @Test
    void renewalCannotOverlapUnrelatedLeaseAndExpiredReservationDoesNotReopenPriorLedger() throws Exception {
        var day = today();
        api.sign(sign(day.minusMonths(1), day.minusDays(1)));
        api.sign(sign(day.plusMonths(2), day.plusMonths(3)));
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.renew(1, edit(1, day, day.plusMonths(2), "2000", "0", 1)))
                        .http());
        api.renew(1, edit(1, day.plusDays(1), day.plusDays(10), "2000", "0", 1));
        assertEquals("待入住", store.get(1).form().status());
        api.checkout(3, new LeaseRequests.Checkout(1, day.toString(), ""));
        assertTrue(api.detail(1).lease().finished());
        assertEquals("待入住", store.get(1).form().status());
        assertEquals(0, api.detail(1).lease().renewalId());
        api.renew(1, edit(3, day, day.plusDays(10), "2000", "0", 1));
        assertEquals("在租", store.get(1).form().status());
    }

    @Test
    void mvcRoundTrip() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(api)
                .setControllerAdvice(new ApiErrors())
                .build();
        var body = mapper.writeValueAsString(sign(today(), today()));
        mvc.perform(post("/api/leases")
                        .requestAttr(Actor.class.getName(), as(2))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lease.state").value("在租"))
                .andExpect(jsonPath("$.lease.depositDue").value(50000))
                .andExpect(jsonPath("$.bills.length()").value(1));
        mvc.perform(get("/api/leases"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/leases/rent-statistics")
                        .param("month", YearMonth.from(today()).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.billCount").value(1))
                .andExpect(jsonPath("$.overdue").value(0));
        mvc.perform(get("/api/leases/rent-statistics").param("period", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.period").value("all"))
                .andExpect(jsonPath("$.billCount").value(1));
        var change = mapper.writeValueAsString(edit(1, today(), today().plusDays(5), "1250.50", "300", 3));
        mvc.perform(put("/api/leases/1")
                        .requestAttr(Actor.class.getName(), as(2))
                        .contentType("application/json")
                        .content(change))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lease.version").value(2))
                .andExpect(jsonPath("$.lease.tenant").value("何先生"))
                .andExpect(jsonPath("$.lease.rent").value(125050));
        var renewed = mapper.writeValueAsString(edit(2, today().plusDays(6), today().plusYears(1), "1250.50", "0", 3));
        mvc.perform(post("/api/leases/1/renew")
                        .requestAttr(Actor.class.getName(), as(2))
                        .contentType("application/json")
                        .content(renewed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lease.previousId").value(1))
                .andExpect(jsonPath("$.lease.rent").value(125050))
                .andExpect(jsonPath("$.payments.length()").value(0));
    }

    private void assertLeaseFilters(long... ids) throws Exception {
        var details = new ArrayList<LeaseModels.Lease>();
        for (long id : ids) details.add(api.detail(id).lease());
        for (String tab : List.of("全部租约", "待收款", "已欠租", "即将到期", "待退租", "待结算", "已结束")) {
            var expected = details.stream()
                    .filter(lease -> switch (tab) {
                        case "全部租约" -> true;
                        case "待收款" -> lease.balance().due() > 0 || lease.depositDue() > 0;
                        case "已欠租" -> lease.balance().overdue() > 0;
                        case "即将到期" -> lease.expiring();
                        default -> tab.equals(lease.state());
                    })
                    .map(LeaseModels.Lease::id)
                    .sorted()
                    .toList();
            var page = api.page("", tab, 1, 50);
            assertEquals(expected.size(), page.counts().get(tab), tab);
            assertEquals(
                    expected,
                    page.items().stream().map(LeaseModels.Lease::id).sorted().toList(),
                    tab);
            assertTrue(page.revision().contains("-" + page.today() + "-"));
        }
        try (var c = db.open()) {
            assertTrue(LeaseRepository.missing(c, 0).isEmpty(), "所有相关租约的余额索引必须同步更新");
        }
    }

    @Test
    void pageTabsMatchLedgersThroughRenewalCancellationAndPartialReceipts() throws Exception {
        var day = today();
        var end = day.plusDays(6);
        api.sign(sign(day.minusDays(1), end));
        assertLeaseFilters(1);
        api.receive(1, money(1, "租金", "1"));
        api.receive(1, money(2, "押金", "20"));
        assertLeaseFilters(1);
        api.renew(1, edit(3, end.plusDays(1), end.plusYears(1), "2000", "0", 1));
        assertLeaseFilters(1, 2);
        api.checkout(2, new LeaseRequests.Checkout(1, day.toString(), "取消"));
        assertLeaseFilters(1, 2);
        as(1);
        api.cancel(1, 1, new LeaseRequests.VoidInput(5, "撤销收款"));
        api.checkout(1, new LeaseRequests.Checkout(6, day.toString(), "退租"));
        assertLeaseFilters(1, 2);
    }

    @Test
    void indexFailureRollsBackReceiptHistoryAndRevision() throws Exception {
        api.sign(sign(today(), today().plusMonths(1)));
        var before = api.detail(1);
        var list = api.page("", "全部租约", 1, 10);
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    """
                CREATE TRIGGER fail_balance BEFORE INSERT ON lease_balance_index
                    BEGIN SELECT RAISE(ABORT, 'index write failed'); END
                """);
        }
        assertThrows(SQLException.class, () -> api.receive(1, money(1, "租金", "1")));
        assertEquals(before, api.detail(1));
        assertEquals(list, api.page("", "全部租约", 1, 10));
    }

    @Test
    void pagingAcrossHistoricalContractsPreservesTotalsAndFilters() throws Exception {
        // 同一模拟房源批量写入已退租历史，单独覆盖升级前没有检索索引的场景。
        int count = 3000;
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    """
                    WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ids WHERE i<?)
                    INSERT INTO leases(house_id, tenant, phone, start_date, end_date, rent, deposit, cycle, notes,
                                       creator_id, created_at, checked_out, closed_by, closed_at)
                    SELECT 1, '历史租客'||i, '10001','2020-01-31','2021-01-30',10000,0,1,'',
                           1,i,'2021-01-30',1,1 FROM ids
                    """,
                    count);
        }
        api = controller(TestServices.houses(db));
        var first = api.page("", "全部租约", 1, 10);
        assertEquals(count, first.counts().get("待结算"));
        assertEquals(count * 10000L, api.rentStatistics("2020-02").billed());
        assertEquals(count * 120000L, api.rentStatistics("2020").billed());
        assertEquals(count * 120000L, api.rentStatistics("all").billed());
        assertEquals(0, api.rentStatistics("2021").billed());
        assertEquals(count, first.counts().get("已欠租"));
        assertEquals(0, first.counts().get("已结束"));
        assertEquals(count, first.items().getFirst().id());
        var last = api.page("", "待结算", 9999, 10);
        assertEquals(count / 10, last.page());
        assertEquals(1L, last.items().getLast().id());
        assertEquals(1, api.page("历史租客3000", "全部租约", 1, 10).items().size());
        assertTrue(api.page("", "已结束", 1, 10).items().isEmpty());
        if (Boolean.getBoolean("measureLeasePages")) {
            var times = new ArrayList<Long>();
            for (int i = 0; i < 13; i++) {
                long start = System.nanoTime();
                var page = api.page("", "全部租约", i + 1, 10);
                assertEquals(10, page.items().size());
                if (i >= 2) times.add(System.nanoTime() - start);
            }
            times.sort(Long::compare);
            System.out.println("LEASE_PAGE_MEDIAN_MS=" + times.get(times.size() / 2) / 1000000.0);
        }
    }
}
