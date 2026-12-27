package io.zpb.house;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.zpb.house.controller.AddressController;
import io.zpb.house.controller.ApiErrors;
import io.zpb.house.controller.HouseController;
import io.zpb.house.controller.HousePageController;
import io.zpb.house.dao.Db;
import io.zpb.house.dao.HouseRepository;
import io.zpb.house.dao.PhotoRepository;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.Location;
import io.zpb.house.model.SearchKey;
import io.zpb.house.model.dto.AddressInput;
import io.zpb.house.model.dto.FollowInput;
import io.zpb.house.model.vo.AddressViews;
import io.zpb.house.service.AddressService;
import io.zpb.house.service.HouseAlbum;
import io.zpb.house.service.HouseHistory;
import io.zpb.house.service.HouseRecords;
import io.zpb.house.service.HouseService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

final class HouseTest {
    private static final String JSON =
            """
            {"district":"雁塔区","community":"青  禾苑","building":"２号楼","unit":"3单元","room":"801室",
             "address":"示例路6号","floor":8,
             "area":86.5,"bedrooms":2,"owners":[{"name":"郑先生","phone":"18000000001"},
             {"name":"林女士","phone":"18000000002"}],"creatorId":99,"photos":[{"id":8}]}
            """;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final HouseForm form = mapper.readValue(JSON, HouseForm.class);

    @TempDir
    Path dir;

    private HouseAlbum album;
    private HouseService store;
    private Db db;

    private Actor as(int id) {
        Actor actor = new Actor(id, "U" + id, "1800000000" + id, id == 1, false);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(Actor.class.getName(), actor);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return actor;
    }

    @BeforeEach
    void init() throws Exception {
        db = new Db(dir.toString());
        try (var c = db.open()) {
            for (int id = 1; id <= 3; id++) {
                var u = as(id);
                FixtureSql.update(
                        c,
                        "INSERT INTO users(id,name,phone,password_hash,admin,created_at) VALUES(?,?,?,?,?,?)",
                        id,
                        u.name(),
                        u.phone(),
                        "-",
                        u.admin() ? 1 : 0,
                        0);
            }
        }
        store = TestServices.houses(db);
        album = new HouseAlbum(store.transactions(), new PhotoRepository(), db);
        as(2);
    }

    @AfterEach
    void cleanup() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void legacyTemporaryPasswordDoesNotBlockPropertyWrites() throws Exception {
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE users SET must_change=1 WHERE id=2");
        }
        store.save(null, form);
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE users SET enabled=0 WHERE id=2");
        }
        assertEquals(
                401, assertThrows(ApiError.class, () -> store.save(null, form)).http());
    }

    @Test
    void mvcRoundTripIncludesVersionAndAllContactsButIgnoresProtectedInput() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new HouseController(store, album))
                .setControllerAdvice(new ApiErrors())
                .build();
        var result = mvc.perform(post("/api/houses")
                        .requestAttr(Actor.class.getName(), as(2))
                        .contentType("application/json")
                        .content(JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.area").value(86.5))
                .andExpect(jsonPath("$.owners.length()").value(2))
                .andExpect(jsonPath("$.photos").isEmpty())
                .andExpect(jsonPath("$.code").value("FY000001"))
                .andExpect(jsonPath("$.creatorId").value(2))
                .andExpect(jsonPath("$.status").value("空置"))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        mvc.perform(put("/api/houses/1")
                        .requestAttr(Actor.class.getName(), as(3))
                        .contentType("application/json")
                        .content(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.creatorId").value(2));
        mvc.perform(put("/api/houses/1")
                        .requestAttr(Actor.class.getName(), as(3))
                        .contentType("application/json")
                        .content(result))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/houses/1").requestAttr(Actor.class.getName(), as(3)))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/houses/1").requestAttr(Actor.class.getName(), as(2)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/houses").param("deleted", "true").requestAttr(Actor.class.getName(), as(2)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/houses/1/restore").requestAttr(Actor.class.getName(), as(1)))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/houses/1").requestAttr(Actor.class.getName(), as(1)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/houses").param("deleted", "true").requestAttr(Actor.class.getName(), as(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(1));
    }

    @Test
    void historySkipsUnrelatedEventsAndKeepsDeltasAcrossPages() throws Exception {
        var history = new HouseHistory(store.transactions());
        store.save(null, form);
        store.save(null, mapper.readValue(JSON.replace("801室", "802室"), HouseForm.class));
        as(3);
        store.save(
                1L,
                mapper.readValue(
                        JSON.replace("{\"district\"", "{\"version\":1,\"rent\":1222.10,\"district\"")
                                .replace("林女士", "林老师"),
                        HouseForm.class));
        store.transactions().write(c -> {
            for (int i = 0; i < 21; i++) HouseRecords.event(c, 1, "添加跟进");
            return null;
        });
        as(2);
        store.save(
                1L,
                mapper.readValue(
                        JSON.replace("{\"district\"", "{\"version\":2,\"rent\":1500,\"district\"")
                                .replace("林女士", "林老师"),
                        HouseForm.class));
        var first = history.history(1, 0);
        assertEquals(20, first.items().size());
        assertTrue(first.more());
        assertEquals(
                List.of(new HouseHistory.Change("月租金（元）", "1222.1", "1500")),
                first.items().getFirst().changes());
        store.transactions().write(c -> {
            HouseRecords.event(c, 1, "上传照片");
            return null;
        });
        var rest = history.history(1, first.items().getLast().id());
        assertEquals(4, rest.items().size());
        assertFalse(rest.more());
        assertEquals("U3", rest.items().get(2).actor());
        assertEquals(
                List.of(
                        new HouseHistory.Change("月租金（元）", "0", "1222.1"),
                        new HouseHistory.Change("联系人 2 姓名", "林女士", "林老师")),
                rest.items().get(2).changes());
        assertEquals("新增房源", rest.items().getLast().event());
        store.toggleDeleted(1, false);
        assertEquals(
                404, assertThrows(ApiError.class, () -> history.history(1, 0)).http());
        as(1);
        store.toggleDeleted(1, true);
        assertEquals("恢复房源", history.history(1, 0).items().getFirst().event());
    }

    @Test
    void unitAddressAndNonzeroFloorAreRequiredOnCreateAndEdit() throws Exception {
        var saved = store.save(null, form);
        for (var key : List.of("unit", "address", "floor")) {
            var bad = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(saved);
            bad.remove(key);
            assertEquals(
                    400,
                    assertThrows(ApiError.class, () -> store.save(null, mapper.treeToValue(bad, HouseForm.class)))
                            .http());
            if (key.equals("floor")) bad.put(key, 0);
            else bad.put(key, " \u3000\u00a0 ");
            assertEquals(
                    400,
                    assertThrows(ApiError.class, () -> store.save(saved.id(), mapper.treeToValue(bad, HouseForm.class)))
                            .http());
        }
        assertEquals(saved.version(), store.get(saved.id()).version());
        var basement =
                mapper.readValue(JSON.replace("3单元", "无单元").replace("\"floor\":8", "\"floor\":-1"), HouseForm.class);
        assertEquals(-1, store.save(null, basement).form().floor());
        assertEquals(
                409,
                assertThrows(
                                ApiError.class,
                                () -> store.save(null, mapper.readValue(JSON.replace("3单元", "无"), HouseForm.class)))
                        .http());
    }

    @Test
    void addressUniquenessIncludesTrashAndIsAtomic() throws Exception {
        var equivalent = mapper.readValue(
                JSON.replace("２号楼", "2栋")
                        .replace("3单元", "3")
                        .replace("801室", "801")
                        .replace("青  禾苑", "青禾苑"),
                HouseForm.class);
        CyclicBarrier start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(() -> submit(2, form, start));
            var right = executor.submit(() -> submit(3, equivalent, start));
            assertNotEquals(left.get(), right.get());
        }
        assertEquals(1, store.list(false).size());
        as(1);
        store.toggleDeleted(1, false);
        assertEquals(
                409, assertThrows(ApiError.class, () -> store.save(null, form)).http());
        var otherRoom = mapper.readValue(JSON.replace("801室", "802室"), HouseForm.class);
        store.save(null, otherRoom);
        assertEquals(1, store.list(false).size());
        assertEquals(1, store.list(true).size());
        assertEquals(
                400,
                assertThrows(
                                ApiError.class,
                                () -> store.save(null, mapper.readValue(JSON.replace("86.5", "0"), HouseForm.class)))
                        .http());
    }

    private boolean submit(int id, HouseForm house, CyclicBarrier start) throws Exception {
        as(id);
        start.await();
        try {
            store.save(null, house);
            return true;
        } catch (ApiError err) {
            assertEquals(409, err.http());
            return false;
        } finally {
            cleanup();
        }
    }

    @Test
    void followTasksIncludeEarlierNotesAndTrackAssigneesDatesAndArchives() throws Exception {
        var pages = new HousePageController(TestServices.pages(store));
        var day = io.zpb.house.service.LeaseService.today();
        store.save(null, form);
        store.addFollow(1, new FollowInput("电话", "回访", "明天", day.plusDays(1).toString(), null));
        store.addFollow(1, new FollowInput("电话", "回访", "今天", day.toString(), null));
        store.addFollow(1, new FollowInput("电话", "回访", "逾期", day.minusDays(1).toString(), null));
        store.addFollow(1, new FollowInput("上门", "看房", "其他人", day.toString(), 3L));
        store.addFollow(1, new FollowInput("上门", "沟通", "仅记录", "", null));
        assertEquals(2, pages.page(Map.of("q", "其他小区")).dueTasks());
        assertEquals(1, pages.tasks("today", true, 1).items().size());
        assertEquals("明天", pages.tasks("upcoming", true, 1).items().getFirst().content());
        var overdue = pages.tasks("overdue", true, 1);
        assertEquals("逾期", overdue.items().getFirst().content());
        assertEquals(3L, overdue.counts().get("pending"));
        assertEquals(0L, overdue.counts().get("done"));
        assertEquals(4L, pages.tasks("pending", false, 1).counts().get("pending"));
        var mvc = MockMvcBuilders.standaloneSetup(pages)
                .setControllerAdvice(new ApiErrors())
                .build();
        mvc.perform(get("/api/houses/tasks").requestAttr(Actor.class.getName(), Actor.current()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].assigneeName").value("U2"))
                .andExpect(jsonPath("$.items[0].room").value("801室"))
                .andExpect(jsonPath("$.items[0].content").value("逾期"))
                .andExpect(jsonPath("$.items[0].owners").doesNotExist())
                .andExpect(jsonPath("$.items[0].payload").doesNotExist());
        as(2);
        store.finishFollow(3);
        assertEquals(1, pages.page(Map.of()).dueTasks());
        assertEquals("逾期", pages.tasks("done", true, 1).items().getFirst().content());
        as(3);
        assertEquals("其他人", pages.tasks("pending", true, 1).items().getFirst().content());
        as(1);
        store.toggleDeleted(1, false);
        assertEquals(0L, pages.tasks("pending", false, 1).counts().get("pending"));
        assertTrue(pages.tasks("done", false, 1).items().isEmpty());
        store.toggleDeleted(1, true);
        assertEquals(3L, pages.tasks("pending", false, 1).counts().get("pending"));
        assertThrows(ApiError.class, () -> pages.tasks("unknown", true, 1));
    }

    @Test
    void followTasksPaginateByDateThenIdAndClampAfterCompletion() throws Exception {
        var pages = new HousePageController(TestServices.pages(store));
        store.save(null, form);
        var task = new FollowInput(
                "电话", "回访", "预约看房", io.zpb.house.service.LeaseService.today().toString(), null);
        for (int index = 0; index < 21; index++) {
            store.addFollow(1, task);
        }
        var last = pages.tasks("pending", true, 10);
        assertEquals(2, last.page());
        assertEquals(1, last.items().size());
        assertEquals(21, last.items().getFirst().id());
        store.finishFollow(21);
        assertEquals(1, pages.tasks("pending", true, 2).page());
    }

    @Test
    void followsAreAppendOnlyAndTransferDoesNotChangeAuthorOrCreator() throws Exception {
        store.save(null, form);
        var next = new FollowInput("电话", "回访", "次日确认", "2028-02-29", 2L);
        var note = new FollowInput("面谈", "其他", "已沟通", "", null);
        store.addFollow(1, next);
        as(3);
        store.addFollow(1, next);
        store.addFollow(1, note);
        store.finishFollow(1);
        store.finishFollow(1);
        as(1);
        store.toggleDeleted(1, false);
        assertThrows(ApiError.class, () -> store.finishFollow(2));
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE users SET enabled=0 WHERE id=2");
            HouseRepository.reassign(c, 2, 1);
        }
        store.toggleDeleted(1, true);
        var fresh = TestServices.houses(db).get(1);
        assertEquals(2, fresh.creatorId());
        assertEquals(3, fresh.version());
        var notes = fresh.follows();
        assertEquals(3, notes.size());
        assertNull(notes.getFirst().assigneeId());
        assertEquals(1L, notes.get(1).assigneeId());
        assertEquals(3L, notes.get(1).authorId());
        assertEquals(2L, notes.getLast().assigneeId());
        assertTrue(notes.getLast().done());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> store.addFollow(1, next)).http());
        assertThrows(ApiError.class, () -> store.addFollow(1, new FollowInput("", "", "无效日期", "2027-02-29", 1L)));
        assertThrows(ApiError.class, () -> store.finishFollow(3));
    }

    @Test
    void photoValidationOrderingOwnershipAndRestore() throws Exception {
        store.save(null, form);
        var pages = new HousePageController(TestServices.pages(store));
        var beforePhoto = pages.currentRevision();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(900, 600, BufferedImage.TYPE_INT_ARGB), "png", bytes);
        var file = new MockMultipartFile("file", "../not-a-path.png", "image/png", bytes.toByteArray());
        var invalid = new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[] {1, 2});
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> album.add(1, invalid, "室内图")).http());
        album.add(1, file, "室内图");
        assertNotEquals(beforePhoto, pages.currentRevision());
        assertEquals(1, pages.page(Map.of("photo", "有图")).total());
        as(3);
        album.add(1, file, "户型图");
        var uploaded = pages.currentRevision();
        assertEquals(
                900,
                ImageIO.read(new ByteArrayInputStream(album.read(1, false))).getWidth());
        assertEquals(
                480, ImageIO.read(new ByteArrayInputStream(album.read(2, true))).getWidth());
        assertFalse(Files.exists(dir.resolve("not-a-path.png")));
        assertEquals(403, assertThrows(ApiError.class, () -> album.remove(1)).http());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> album.order(1, List.of(1L, 1L)))
                        .http());
        album.order(1, List.of(2L, 1L));
        var reordered = pages.currentRevision();
        assertNotEquals(uploaded, reordered);
        assertTrue(store.get(1).photos().getLast().cover());
        album.cover(2);
        var changedCover = pages.currentRevision();
        assertNotEquals(reordered, changedCover);
        assertTrue(pages.page(Map.of()).items().getFirst().photos().getFirst().cover());
        assertTrue(store.get(1).photos().getFirst().cover());
        assertFalse(store.get(1).photos().getLast().cover());
        album.remove(2);
        assertNotEquals(changedCover, pages.currentRevision());
        assertThrows(ApiError.class, () -> album.read(2, false));
        assertTrue(store.get(1).photos().getFirst().cover());
        as(2);
        store.toggleDeleted(1, false);
        assertThrows(ApiError.class, () -> album.read(1, true));
        as(1);
        store.toggleDeleted(1, true);
        assertEquals(1, store.get(1).photos().size());
        assertTrue(album.read(1, false).length > 0);
        album.remove(1);
        assertEquals(0, pages.page(Map.of("photo", "有图")).total());
        assertTrue(store.get(1).photos().isEmpty());
    }

    @Test
    void handlesWebpAndRotatesJpegBeforeRemovingExif() throws Exception {
        store.save(null, form);
        // 24 × 16 的纯色画布，WebP 有损编码。
        var webp = Base64.getDecoder()
                .decode(
                        "UklGRkIAAABXRUJQVlA4IDYAAADQAgCdASoYABAAPm0skUWkIqGYBABABsSgB2AAEDYAAP6uF//JI9XMdB//82B+3n288LAAAAA=");
        album.add(1, new MockMultipartFile("file", webp), "其他");
        assertEquals(
                24, ImageIO.read(new ByteArrayInputStream(album.read(1, false))).getWidth());
        var raw = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(100, 60, BufferedImage.TYPE_INT_RGB), "jpeg", raw);
        byte[] photo = raw.toByteArray();
        var jpeg = new ByteArrayOutputStream();
        jpeg.write(photo, 0, 2);
        // APP1，方向值 6，拍摄时旋转了 90 度。
        jpeg.write(HexFormat.of().parseHex("ffe1002245786966000049492a0008000000010012010300010000000600000000000000"));
        jpeg.write(photo, 2, photo.length - 2);
        album.add(1, new MockMultipartFile("file", jpeg.toByteArray()), "室内图");
        byte[] displayed = album.read(2, false);
        BufferedImage fixed = ImageIO.read(new ByteArrayInputStream(displayed));
        assertEquals(60, fixed.getWidth());
        assertEquals(100, fixed.getHeight());
        assertFalse(HexFormat.of().formatHex(displayed).contains("457869660000"));
    }

    @Test
    void pageIsBoundedAndSearchUsesAllOwnersAndAddressAliases() throws Exception {
        var pages = new HousePageController(TestServices.pages(store));
        assertEquals("FY000001", pages.page(Map.of()).nextCode());
        store.save(null, form);
        String second = JSON.replace("801室", "802室")
                .replace(
                        "\"area\"",
                        """
                    "status":"在租","rent":1500,"orientation":"南北","decoration":"简装","area"
                    """)
                .replace("\"bedrooms\":2", "\"bedrooms\":5");
        as(3);
        store.save(null, mapper.readValue(second, HouseForm.class));
        store.addFollow(2, new FollowInput("电话", "房东", "较早记录", "", null));
        store.addFollow(2, new FollowInput("面谈", "房东", "最新记录", "", null));
        var mvc = MockMvcBuilders.standaloneSetup(new HouseController(store, album), pages)
                .setControllerAdvice(new ApiErrors())
                .build();
        mvc.perform(get("/api/houses/page")
                        .requestAttr(Actor.class.getName(), Actor.current())
                        .param("q", "青禾苑")
                        .param("size", "1")
                        .param("sort", "follow")
                        .param("asc", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.nextCode").value("FY000003"))
                .andExpect(jsonPath("$.dueTasks").value(0))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(2))
                .andExpect(jsonPath("$.items[0].follows.length()").value(1))
                .andExpect(jsonPath("$.items[0].follows[0].content").value("最新记录"));
        assertEquals(2, store.get(2).follows().size());
        assertEquals(2, store.list(false).size());
        var sliced = pages.page(Map.of("page", "99", "size", "1", "sort", "rent", "asc", "true"));
        assertEquals(2, sliced.page());
        assertEquals(2, sliced.items().getFirst().id());
        assertEquals(1, pages.page(Map.of("q", "fy 000001")).total());
        assertEquals(1, pages.page(Map.of("q", "2号楼 3 单元 801")).total());
        assertEquals(2, pages.page(Map.of("q", "180 0000 0002")).total());
        assertEquals(2, pages.page(Map.of("q", "林 女 士")).total());
        assertEquals(0, pages.page(Map.of("price", "0-1500")).total());
        assertEquals(0, pages.page(Map.of("photo", "有图")).total());
        assertEquals(0, pages.page(Map.of("q", "%' OR 1=1")).total());
        var filtered = pages.page(Map.of(
                "rooms",
                "4",
                "owner",
                "3",
                "price",
                "1500-2500",
                "minArea",
                "86.5",
                "maxArea",
                "86.5",
                "photo",
                "无图",
                "direction",
                "南北",
                "decor",
                "简装",
                "district",
                "雁塔区"));
        assertEquals(1, filtered.total());
        var empty = pages.page(Map.of("status", "维修中", "page", "42"));
        assertEquals(0, empty.total());
        assertEquals(1, empty.page());
        assertEquals(Map.of("维修中", 0L, "待入住", 0L, "在租", 1L, "空置", 1L), empty.counts());
        assertEquals(List.of("南北"), pages.options(false).orientations());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> pages.page(Map.of("size", "51")))
                        .http());
        assertEquals(
                403,
                assertThrows(ApiError.class, () -> pages.page(Map.of("deleted", "true")))
                        .http());
        assertEquals(
                403, assertThrows(ApiError.class, () -> pages.options(true)).http());
    }

    @Test
    void legacyBackfillRetainsPayloadHistoryVersionsAndDeletedRows() throws Exception {
        // 模拟旧库，直接填充旧表，重启补索引时至少跨两个批次。
        var legacy = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(form.validated());
        legacy.put("floor", 0).put("address", "").put("unit", "");
        var data = mapper.writeValueAsString(legacy);
        try (var c = db.open()) {
            c.setAutoCommit(false);
            FixtureSql.update(
                    c,
                    """
                WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<513)
                INSERT INTO houses(address_key,payload,creator_id,created_at,updated_at,version,deleted)
                SELECT 'legacy-' || i,?,2,1,i,4,i=1 FROM seq
                """,
                    data);
            FixtureSql.update(
                    c,
                    """
                INSERT INTO house_follows(house_id,author_id,created_at,method,subject,content,next_date)
                VALUES (2,3,9,'电话','记录','旧跟进','')
                """);
            c.commit();
        }
        var fresh = TestServices.houses(db);
        var pages = new HousePageController(TestServices.pages(fresh));
        var community = new AddressController(TestServices.addresses(fresh))
                .directory().communities().stream()
                        .filter(a -> a.count() == 512)
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                512,
                pages.page(Map.of("communityId", String.valueOf(community.id())))
                        .total());
        var rows = pages.page(Map.of("sort", "follow"));
        assertEquals(512, rows.total());
        assertEquals(10, rows.items().size());
        assertEquals("FY000514", rows.nextCode());
        assertEquals("旧跟进", rows.items().getFirst().follows().getFirst().content());
        assertEquals(4, fresh.get(2).version());
        as(1);
        assertEquals(1, pages.page(Map.of("deleted", "true")).total());
        assertEquals(
                512,
                new HousePageController(TestServices.pages(TestServices.houses(db)))
                        .page(Map.of())
                        .total());
        try (var c = db.open();
                var q = FixtureSql.sql(c, "SELECT count(*) FROM houses WHERE payload=?", data);
                var r = q.executeQuery()) {
            assertTrue(r.next());
            assertEquals(513, r.getLong(1));
        }
    }

    @Test
    void directoryRestChecksPermissionsGlobalNamesAndPerUserDefaults() throws Exception {
        var api = new AddressController(TestServices.addresses(store));
        var list = api.directory();
        var builtin = list.districts().stream()
                .filter(d -> d.name().equals("雁塔区"))
                .findFirst()
                .orElseThrow();
        assertTrue(builtin.builtin());
        assertTrue(list.districts().size() >= 13);
        var mvc = MockMvcBuilders.standaloneSetup(api)
                .setControllerAdvice(new ApiErrors())
                .build();
        String base = "/api/addresses";
        String role = Actor.class.getName();
        var staff = as(2);
        var admin = as(1);
        mvc.perform(post(base + "/districts")
                        .requestAttr(role, staff)
                        .contentType("application/json")
                        .content("{\"name\":\"测试自建区\"}"))
                .andExpect(status().isOk());
        var district = api.directory().districts().stream()
                .filter(d -> d.name().equals("测试自建区"))
                .findFirst()
                .orElseThrow();
        mvc.perform(delete(base + "/districts/" + district.id()).requestAttr(role, staff))
                .andExpect(status().isForbidden());
        var pref = new AddressInput(district.id(), null, null);
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.addDistrict(new AddressInput(null, "测试 自建区", null)))
                        .http());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.removeDistrict(builtin.id()))
                        .http());
        var path = base + "/communities";
        String body = "{\"districtId\":" + district.id() + ",\"name\":\"望城Ａ座\"}";
        mvc.perform(post(path)
                        .requestAttr(role, staff)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("望城Ａ座"))
                .andExpect(jsonPath("$.count").value(0))
                .andExpect(jsonPath("$.version").value(1));
        var added = api.directory().communities().stream()
                .filter(i -> i.districtId() == district.id())
                .findFirst()
                .orElseThrow();
        mvc.perform(post(path)
                        .requestAttr(role, staff)
                        .contentType("application/json")
                        .content(body.replace("Ａ", "  a ")))
                .andExpect(status().isConflict());
        mvc.perform(put(path + "/" + added.id())
                        .requestAttr(role, staff)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isForbidden());
        mvc.perform(delete(path + "/" + added.id()).requestAttr(role, staff)).andExpect(status().isForbidden());
        mvc.perform(put(base + "/default")
                        .requestAttr(role, staff)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultDistrictId").value((int) district.id()));
        mvc.perform(get(base).requestAttr(role, staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultDistrictId").value((int) district.id()));
        assertEquals(0, api.directory().defaultDistrictId());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.removeDistrict(district.id()))
                        .http());
        assertEquals(
                400,
                assertThrows(ApiError.class, () -> api.choose(new AddressInput(999999L, null, null)))
                        .http());
        var conflict =
                assertThrows(ApiError.class, () -> api.addCommunity(new AddressInput(builtin.id(), "望城a座", null)));
        assertEquals(409, conflict.http());
        assertTrue(conflict.getMessage().contains(district.name()));
        mvc.perform(delete(path + "/" + added.id()).param("version", "9").requestAttr(role, admin))
                .andExpect(status().isConflict());
        mvc.perform(delete(path + "/" + added.id()).param("version", "1").requestAttr(role, admin))
                .andExpect(status().isOk());
        as(2);
        assertEquals(
                district.id(),
                new AddressController(TestServices.addresses(TestServices.houses(db)))
                        .directory()
                        .defaultDistrictId());
        assertEquals(0, api.choose(new AddressInput(0L, null, null)).defaultDistrictId());
        api.choose(pref);
        as(1);
        api.removeDistrict(district.id());
        as(2);
        assertEquals(0, api.directory().defaultDistrictId());
    }

    @Test
    void movingAddressUpdatesHomesAndTrashAtomicallyAndRejectsStaleWrites() throws Exception {
        var api = new AddressController(TestServices.addresses(store));
        var page = new HousePageController(TestServices.pages(store));
        String sample = JSON.replace("青  禾苑", "专测新苑Ｂ座");
        var first = store.save(null, mapper.readValue(sample, HouseForm.class));
        var second =
                store.save(null, mapper.readValue(sample.replace("Ｂ", " b ").replace("801", "902"), HouseForm.class));
        assertEquals(first.form().community(), second.form().community());
        var stale = mapper.readValue(mapper.writeValueAsString(first), HouseForm.class);
        store.toggleDeleted(second.id(), false);
        var info = api.directory().communities().stream()
                .filter(a -> a.name().equals("专测新苑Ｂ座"))
                .findFirst()
                .orElseThrow();
        assertEquals(1, info.count());
        assertEquals(0, info.archived());
        as(1);
        var target = api.addDistrict(new AddressInput(null, "地址联动测试区", null));
        var duplicate = new AddressInput(target.id(), "已存在小区", 1L);
        api.addCommunity(duplicate);
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.change(info.id(), duplicate))
                        .http());
        var clash = new AddressInput(info.districtId(), "已存在 小区", info.version());
        var conflict = assertThrows(ApiError.class, () -> api.change(info.id(), clash));
        assertEquals(409, conflict.http());
        assertTrue(conflict.getMessage().contains(target.name()));
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.removeCommunity(info.id(), null))
                        .http());
        var change = new AddressInput(target.id(), "同步更名苑", 1L);
        var before = page.currentRevision();
        var updated = api.change(info.id(), change);
        assertEquals(2, updated.version());
        assertEquals(1, updated.count());
        assertEquals(1, updated.archived());
        assertNotEquals(before, page.currentRevision());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.change(info.id(), change))
                        .http());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> store.save(first.id(), stale))
                        .http());
        var fresh = store.get(first.id());
        assertEquals(2, fresh.version());
        assertEquals(first.creatorId(), fresh.creatorId());
        assertEquals(target.name(), fresh.form().district());
        assertEquals("同步更名苑", fresh.form().community());
        var trashed = store.list(true).getFirst();
        assertEquals(3, trashed.version());
        assertEquals("同步更名苑", trashed.form().community());
        assertEquals(
                1,
                page.page(Map.of("q", "同步更名苑", "communityId", String.valueOf(info.id())))
                        .total());
        assertEquals(0, page.page(Map.of("q", "专测新苑")).total());
        assertEquals(
                0,
                api.directory().communities().stream()
                        .filter(a -> a.name().equals("专测新苑Ｂ座"))
                        .count());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> store.save(null, fresh.form()))
                        .http());
        store.toggleDeleted(first.id(), false);
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.removeCommunity(info.id(), null))
                        .http());
        try (var c = db.open();
                var q = FixtureSql.sql(
                        c,
                        """
                SELECT count(*) FROM house_history WHERE event='修改小区地址' AND actor_id=1
                AND previous_payload LIKE '%专测新苑%'
                """);
                var r = q.executeQuery()) {
            assertTrue(r.next());
            assertEquals(2, r.getInt(1));
        }
    }

    @Test
    void sharedNamesKeepSeparateIdsAndAcceptOnlyTheirOwnDistrictSuffix() throws Exception {
        var api = new AddressController(TestServices.addresses(store));
        var directory = api.directory();
        var rows = directory.communities().stream()
                .filter(a -> a.name().equals("东金花园"))
                .toList();
        assertEquals(2, rows.size());
        for (var row : rows) {
            String district = directory.districts().stream()
                    .filter(d -> d.id() == row.districtId())
                    .findFirst()
                    .orElseThrow()
                    .name();
            var input = form.locatedAt(new Location(0, district, "东金花园-" + district));
            var saved = store.save(null, input);
            assertTrue(saved.sharedName());
            assertEquals("东金花园", saved.form().community());
            assertEquals(district, saved.form().district());
        }
        var fresh = TestServices.houses(db);
        var pages = new HousePageController(TestServices.pages(fresh));
        for (var row : rows) {
            var page = pages.page(Map.of("communityId", String.valueOf(row.id())));
            assertEquals(1, page.total());
            assertTrue(page.items().getFirst().sharedName());
            var house = page.items().getFirst();
            var match = pages.page(Map.of("q", "东金花园-" + house.form().district()));
            assertEquals(1, match.total());
            assertEquals(house.id(), match.items().getFirst().id());
        }
        var mismatch = form.locatedAt(new Location(0, "新城区", "东金花园-莲湖区"));
        var conflict = assertThrows(ApiError.class, () -> fresh.save(null, mismatch));
        assertEquals(409, conflict.http());
        assertTrue(conflict.getMessage().contains("莲湖区"));
        var third = form.locatedAt(new Location(0, "第三测试区", "东 金花园"));
        assertEquals(
                409, assertThrows(ApiError.class, () -> fresh.save(null, third)).http());
        assertEquals(directory.districts(), api.directory().districts());
    }

    @Test
    void explicitNamesakeOnlyAddsAnotherDistrictAndLeavesOriginalHomeInPlace() throws Exception {
        as(1);
        var api = new AddressController(TestServices.addresses(store));
        var saved = store.save(null, form);
        var original = api.directory().communities().stream()
                .filter(c -> c.count() == 1)
                .findFirst()
                .orElseThrow();
        var second = api.addDistrict(new AddressInput(null, "测试-新区", null));
        var entry = new AddressInput(second.id(), original.name(), original.version());
        assertEquals(
                409, assertThrows(ApiError.class, () -> api.addCommunity(entry)).http());
        assertEquals(
                409,
                assertThrows(
                                ApiError.class,
                                () -> api.addNamesake(
                                        original.id(), new AddressInput(second.id(), "不相干的小区", original.version())))
                        .http());
        var namesake = api.addNamesake(original.id(), entry);
        assertNotEquals(original.id(), namesake.id());
        assertEquals(second.id(), namesake.districtId());
        assertEquals(0, namesake.count());
        assertTrue(store.get(saved.id()).sharedName());
        assertEquals(saved.form(), store.get(saved.id()).form());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.addNamesake(original.id(), entry))
                        .http());
        api.removeCommunity(namesake.id(), namesake.version());
        assertFalse(store.get(saved.id()).sharedName());
    }

    @Test
    void legacyBackfillKeepsSameNameInItsOriginalDistrict() throws Exception {
        var first = store.save(null, form);
        assertFalse(first.sharedName());
        var legacy = form.locatedAt(new Location(0, "碑林区", "青禾苑")).validated();
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    """
                    INSERT INTO houses(address_key,payload,creator_id,created_at,updated_at,version)
                    VALUES(?,?,2,1,1,4)
                    """,
                    mapper.writeValueAsString(legacy.addressKey()),
                    mapper.writeValueAsString(legacy));
        }
        var upgraded = TestServices.houses(db);
        assertTrue(upgraded.get(first.id()).sharedName());
        assertEquals(legacy, upgraded.get(2).form());
        assertEquals(4, upgraded.get(2).version());
        var rows = new AddressController(TestServices.addresses(upgraded))
                .directory().communities().stream()
                        .filter(a -> SearchKey.normalize(a.name()).equals("青禾苑"))
                        .toList();
        assertEquals(2, rows.size());
        var fresh = TestServices.houses(db);
        var additional = mapper.readValue(JSON.replace("801室", "802室"), HouseForm.class);
        for (var district : List.of("雁塔区", "碑林区")) {
            var saved = fresh.save(null, additional.locatedAt(new Location(0, district, "青禾苑")));
            assertEquals(district, saved.form().district());
            assertTrue(saved.sharedName());
        }
        var pages = new HousePageController(TestServices.pages(fresh));
        for (var row : rows)
            assertEquals(
                    2,
                    pages.page(Map.of("communityId", String.valueOf(row.id()))).total());
    }

    @Test
    void concurrentAddressAddsAcrossDistrictsHaveOnlyOneWinner() throws Exception {
        var api = new AddressController(TestServices.addresses(store));
        var districts = api.directory().districts();
        var entries = List.of(
                new AddressInput(districts.get(0).id(), "地址并发Ａ苑", null),
                new AddressInput(districts.get(1).id(), "地 址并发a苑", null));
        var gate = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = entries.stream()
                    .map(entry -> threads.submit(() -> {
                        as(2);
                        gate.await();
                        try {
                            api.addCommunity(entry);
                            return true;
                        } catch (ApiError e) {
                            assertEquals(409, e.http());
                            return false;
                        } finally {
                            cleanup();
                        }
                    }))
                    .toList();
            assertNotEquals(futures.getFirst().get(), futures.getLast().get());
        }
    }

    @Test
    void startupAddsMissingWeiyangCommunitiesAndKeepsManualEntries() throws Exception {
        var api = new AddressController(TestServices.addresses(store));
        var original = api.directory();
        long district = original.districts().stream()
                .filter(d -> d.name().equals("未央区"))
                .findFirst()
                .orElseThrow()
                .id();
        // 在临时库中重现旧版清单尚未收录这两个小区、用户已自行录入其中一个的情况。
        store.transactions().write(c -> {
            FixtureSql.update(
                    c,
                    """
                    DELETE FROM address_community WHERE district_id=? AND name_key IN ('利君未来城','浩华北郡')
                    """,
                    district);
            FixtureSql.update(
                    c,
                    """
                    DELETE FROM address_seed WHERE district_key='未央区' AND community_key IN ('利君未来城','浩华北郡')
                    """);
            FixtureSql.update(c, "UPDATE address_source SET checksum=-1");
            return null;
        });
        var manual = api.addCommunity(new AddressInput(district, "浩华 北郡", null));
        var upgraded = new AddressController(TestServices.addresses(TestServices.houses(db))).directory();
        var rows = upgraded.communities().stream()
                .filter(a -> a.districtId() == district)
                .toList();
        var added = rows.stream().filter(a -> a.name().equals("利君未来城")).toList();
        assertEquals(1, added.size());
        assertTrue(added.getFirst().builtin());
        assertEquals(
                List.of(manual),
                rows.stream()
                        .filter(a -> SearchKey.normalize(a.name()).equals("浩华北郡"))
                        .toList());
        assertEquals(original.communities().size(), upgraded.communities().size());
        assertEquals(upgraded, new AddressController(TestServices.addresses(TestServices.houses(db))).directory());
    }

    @Test
    void seedUpdatesOnlyNewNamesAndKeepsAdminChanges() throws Exception {
        as(1);
        var api = new AddressController(TestServices.addresses(store));
        String data = "独立清单区\t北苑\n独立清单区\t北 苑\n独立清单区\t南苑\n";
        store.transactions().write(c -> {
            AddressService.importSeed(c, data.getBytes(StandardCharsets.UTF_8));
            return null;
        });
        var directory = api.directory();
        var district = directory.districts().stream()
                .filter(d -> d.name().equals("独立清单区"))
                .findFirst()
                .orElseThrow();
        var rows = directory.communities().stream()
                .filter(a -> a.districtId() == district.id())
                .toList();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(AddressViews.Community::builtin));
        api.change(rows.getFirst().id(), new AddressInput(district.id(), "北苑新村", 1L));
        api.removeCommunity(rows.getLast().id(), 1L);
        var manual = api.addCommunity(new AddressInput(district.id(), "手录小区", null));
        String additions = "独立清单区\t西苑\n另一区\t北苑新村\n另一区\t手录 小区\n";
        store.transactions().write(c -> {
            AddressService.importSeed(c, (data + additions).getBytes(StandardCharsets.UTF_8));
            return null;
        });
        var fresh = new AddressController(TestServices.addresses(TestServices.houses(db))).directory();
        assertEquals(
                List.of("北苑新村", manual.name(), "西苑"),
                fresh.communities().stream()
                        .filter(a -> a.districtId() == district.id())
                        .map(AddressViews.Community::name)
                        .toList());
        assertEquals(
                2,
                fresh.communities().stream()
                        .filter(a -> List.of("北苑新村", "手录小区").contains(SearchKey.normalize(a.name())))
                        .count());
    }

    @Test
    void conflictingSecondHomeRollsBackFirstHomeHistoryAndDictionary() throws Exception {
        as(1);
        var api = new AddressController(TestServices.addresses(store));
        String home = JSON.replace("青  禾苑", "冲突回滚小区");
        var one = store.save(null, mapper.readValue(home, HouseForm.class));
        var two = store.save(null, mapper.readValue(home.replace("801", "802"), HouseForm.class));
        var old = api.directory().communities().stream()
                .filter(a -> a.name().equals("冲突回滚小区"))
                .findFirst()
                .orElseThrow();
        // 模拟历史库中另有一条占用了第二套房新地址的记录。
        var occupied = store.save(null, mapper.readValue(home.replace("801", "803"), HouseForm.class));
        var conflict = mapper.readValue(home.replace("801", "802").replace("冲突回滚小区", "冲突目标小区"), HouseForm.class)
                .validated();
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    "UPDATE houses SET address_key=? WHERE id=?",
                    mapper.writeValueAsString(conflict.addressKey()),
                    occupied.id());
        }
        var pages = new HousePageController(TestServices.pages(store));
        var before = pages.currentRevision();
        var target = new AddressInput(old.districtId(), "冲突目标小区", old.version());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.change(old.id(), target)).http());
        assertEquals(before, pages.currentRevision());
        assertEquals(one, store.get(one.id()));
        assertEquals(two, store.get(two.id()));
        var address = api.directory().communities().stream()
                .filter(a -> a.id() == old.id())
                .findFirst()
                .orElseThrow();
        assertEquals(old.name(), address.name());
        assertEquals(old.version(), address.version());
        assertEquals(3, address.count());
    }

    @Test
    void pollingChangesOnCommittedEditsAndTracksRestoresAndPeople() throws Exception {
        var pages = new HousePageController(TestServices.pages(store));
        var empty = pages.currentRevision();
        var saved = store.save(null, form);
        var afterCreate = pages.currentRevision();
        assertNotEquals(empty, afterCreate);
        assertEquals(afterCreate.revision(), pages.page(Map.of()).revision());
        assertThrows(ApiError.class, () -> store.save(null, form));
        assertEquals(afterCreate, pages.currentRevision());
        var changed = mapper.readValue(
                mapper.writeValueAsString(saved)
                        .replace(saved.form().community(), "复兴里")
                        .replace("林女士", "李先生"),
                HouseForm.class);
        store.save(1L, changed);
        assertEquals(0, pages.page(Map.of("q", "林女士")).total());
        assertEquals(1, pages.page(Map.of("q", "李先生")).total());
        assertEquals(0, pages.page(Map.of("q", "青禾苑")).total());
        assertEquals(List.of("复兴里"), pages.options(false).communities());
        var afterEdit = pages.currentRevision();
        assertNotEquals(afterCreate, afterEdit);
        store.addFollow(1, new FollowInput("电话", "回访", "沟通", "", null));
        var followed = pages.currentRevision();
        assertNotEquals(afterEdit, followed);
        store.toggleDeleted(1, false);
        assertNotEquals(followed, pages.currentRevision());
        assertEquals(0, pages.page(Map.of()).total());
        assertEquals("FY000002", pages.page(Map.of()).nextCode());
        as(1);
        var deleted = pages.currentRevision();
        assertEquals(1, pages.page(Map.of("deleted", "true")).total());
        store.toggleDeleted(1, true);
        assertNotEquals(deleted, pages.currentRevision());
        var restored = pages.currentRevision();
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE users SET name='新名称' WHERE id=2");
        }
        var page = pages.page(Map.of());
        assertNotEquals(restored.revision(), page.revision());
        assertEquals("新名称", page.items().getFirst().creatorName());
    }
}
