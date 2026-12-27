package io.zpb.house;

import static io.zpb.house.service.LeaseService.today;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.zpb.house.controller.ApiErrors;
import io.zpb.house.controller.LeaseController;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.facade.LeaseFacade;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.LeaseModels;
import io.zpb.house.service.HouseHistory;
import io.zpb.house.service.HouseService;
import io.zpb.house.service.LeaseCommandService;
import io.zpb.house.service.LeaseQueries;
import io.zpb.house.service.LeaseService;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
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
        return new LeaseController(new LeaseFacade(houses, new LeaseCommandService()), new LeaseQueries(houses));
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
        store = new HouseService(db);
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

    LeaseModels.Sign sign(LocalDate start, LocalDate end) throws Exception {
        return new LeaseModels.Sign(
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

    LeaseModels.Receipt money(long version, String type, String amount) {
        return new LeaseModels.Receipt(version, type, new BigDecimal(amount), today().toString(), "");
    }

    LeaseModels.Edit edit(long version, LocalDate start, LocalDate end, String rent, String deposit, int cycle) {
        return new LeaseModels.Edit(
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
        api.checkout(1, new LeaseModels.Checkout(1, day.toString(), ""));
        assertEquals("待入住", store.get(1).form().status());
        assertEquals(
                0,
                api.checkout(2, new LeaseModels.Checkout(1, day.toString(), "取消"))
                        .lease()
                        .balance()
                        .total());
        assertEquals("空置", store.get(1).form().status());
        api.sign(sign(day.plusDays(6), day.plusDays(12)));
        assertEquals("待入住", store.get(1).form().status());
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE leases SET start_date=? WHERE id=3", day.toString());
        }
        assertEquals("在租", new HouseService(db).get(1).form().status());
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
                assertThrows(ApiError.class, () -> api.cancel(1, 3, new LeaseModels.VoidInput(4, "作废")))
                        .http());
        as(1);
        var reversed = api.cancel(1, 3, new LeaseModels.VoidInput(4, "测试"));
        assertEquals(200001, reversed.lease().balance().overdue());
        assertEquals("U1", reversed.payments().getFirst().voidedBy());
        as(2);
        var ended = api.checkout(1, new LeaseModels.Checkout(5, day.toString(), "提前退租"));
        assertEquals("待结算", ended.lease().state());
        assertThrows(ApiError.class, () -> store.toggleDeleted(1, false));
        api.receive(1, money(6, "退押金", "500"));
        long credit = ended.lease().received() - ended.lease().balance().total();
        var settled =
                api.receive(1, money(7, "退租金", BigDecimal.valueOf(credit, 2).toPlainString()));
        assertEquals("已结束", settled.lease().state());
        as(1);
        assertThrows(ApiError.class, () -> api.cancel(1, 1, new LeaseModels.VoidInput(8, "已退")));
        assertEquals(8, api.detail(1).lease().version());
        store.toggleDeleted(1, false);
        assertEquals("已结束", api.detail(1).lease().state());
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
        var history = new HouseHistory(store).history(1, 0).items().getFirst();
        assertEquals("U2", history.actor());
        assertTrue(history.event().contains("修改租约 #1"));
        assertTrue(history.event().contains("3000.01 → 1200.01"));
        assertEquals(after, api.edit(1, edit(4, day, end, "1200.01", "600", 3)));
        assertEquals(history, new HouseHistory(store).history(1, 0).items().getFirst());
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
        api.checkout(1, new LeaseModels.Checkout(1, day.minusDays(1).toString(), ""));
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
        var closed = api.checkout(1, new LeaseModels.Checkout(2, day.toString(), ""));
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
        assertThrows(ApiError.class, () -> api.checkout(1, new LeaseModels.Checkout(4, day.toString(), "")));
        api.checkout(2, new LeaseModels.Checkout(1, day.toString(), "取消续租"));
        assertTrue(api.detail(1).lease().expiring());
        assertEquals(0, api.detail(1).lease().renewalId());
        assertThrows(ApiError.class, () -> api.renew(2, edit(2, end.plusYears(2), end.plusYears(3), "2500", "0", 1)));
        api.renew(1, edit(5, end.plusDays(1), end.plusYears(1), "2500", "0", 3));
        assertEquals(3, api.detail(1).lease().renewalId());
        assertEquals(3, api.page("", "全部租约", 1, 10).items().size());
        assertEquals(1, controller(new HouseService(db)).detail(3).lease().previousId());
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
        api.checkout(2, new LeaseModels.Checkout(1, day.toString(), ""));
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
        api.checkout(3, new LeaseModels.Checkout(1, day.toString(), ""));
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
}
