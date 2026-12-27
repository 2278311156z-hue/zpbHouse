package io.zpb.house;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** 房屋档案按整份保存。照片和跟进是共享的新增记录，单独写入，不参与整份覆盖。 */
@Component
final class HouseStore {
    record Photo(long id, String category, boolean cover, long uploaderId) {}
    record Follow(long id, long authorId, String authorName, long createdAt, String method,
                  String subject, String content, String nextDate, Long assigneeId, String assigneeName,
                  boolean done) {}
    record View(long id, String code, long version, long creatorId, String creatorName, long createdAt,
                long updatedAt, @JsonUnwrapped HouseForm form, boolean sharedName, List<Photo> photos, List<Follow> follows) {}

    private final Db db;
    // SQLite 同时只能提交一笔写入。让本进程的写请求按到达顺序排队，避免多个连接反复争锁。
    private final ReentrantLock writers = new ReentrantLock(true);
    private final JsonMapper json = JsonMapper.builder().build();
    private volatile LocalDate leaseDay;

    HouseStore(Db db) throws SQLException {
        this.db = db;
        try (var conn = db.open(); var schema = conn.createStatement()) {
            schema.execute("""
                CREATE TABLE IF NOT EXISTS houses(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    address_key TEXT NOT NULL UNIQUE,
                    payload TEXT NOT NULL,
                    version INTEGER NOT NULL DEFAULT 1,
                    creator_id INTEGER NOT NULL REFERENCES users(id),
                    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1))
                )
                """);
            schema.execute("""
                CREATE TABLE IF NOT EXISTS house_photos(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    house_id INTEGER NOT NULL REFERENCES houses(id),
                    storage_key TEXT NOT NULL UNIQUE,
                    category TEXT NOT NULL, position INTEGER NOT NULL,
                    cover INTEGER NOT NULL DEFAULT 0 CHECK(cover IN (0,1)),
                    uploader_id INTEGER NOT NULL REFERENCES users(id),
                    removed_at INTEGER
                )
                """);
            schema.execute("CREATE INDEX IF NOT EXISTS house_photo_order ON house_photos(house_id,position)");
            schema.execute("""
                CREATE UNIQUE INDEX IF NOT EXISTS house_cover ON house_photos(house_id)
                    WHERE cover=1 AND removed_at IS NULL
                """);
            schema.execute("""
                CREATE TABLE IF NOT EXISTS house_follows(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    house_id INTEGER NOT NULL REFERENCES houses(id),
                    author_id INTEGER NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL,
                    method TEXT NOT NULL, subject TEXT NOT NULL, content TEXT NOT NULL,
                    next_date TEXT NOT NULL, assignee_id INTEGER REFERENCES users(id),
                    done INTEGER NOT NULL DEFAULT 0 CHECK(done IN (0,1))
                )
                """);
            schema.execute("CREATE INDEX IF NOT EXISTS house_follow_order ON house_follows(house_id,id)");
            schema.execute("""
                CREATE TABLE IF NOT EXISTS house_history(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    house_id INTEGER NOT NULL REFERENCES houses(id),
                    actor_id INTEGER NOT NULL REFERENCES users(id),
                    event TEXT NOT NULL, happened_at INTEGER NOT NULL,
                    previous_payload TEXT
                )
                """);
            HouseIndex.install(conn, json);
            LeaseBook.install(conn);
        }
    }

    /** 与停用用户共享事务。回收站中尚未完成的待办也交接，恢复后不会指派给已停用用户。 */
    static void reassign(Connection connection, long fromUserId, long toUserId) throws SQLException {
        update(connection, "UPDATE house_follows SET assignee_id=? WHERE assignee_id=? AND done=0",
                toUserId, fromUserId);
    }

    @FunctionalInterface
    interface Work<T> { T run(Connection c) throws SQLException; }

    <T> T tx(boolean write, Work<T> operation) throws SQLException {
        var day = LeaseBook.today();
        if (!day.equals(leaseDay)) rollLeaseDay(day);
        return transaction(write, operation);
    }

    // 当天第一笔请求才检查未来合约是否已开始，服务关机跨日也能补齐。没有租约的旧档案保持原状。
    private synchronized void rollLeaseDay(LocalDate day) throws SQLException {
        if (day.equals(leaseDay)) return;
        if (transaction(false, c -> !LeaseBook.starting(c, day).isEmpty())) {
            transaction(true, c -> {
                for (long id : LeaseBook.starting(c, day)) syncStatus(c, id, "租约自动生效");
                return null;
            });
        }
        leaseDay = day;
    }

    private <T> T transaction(boolean write, Work<T> operation) throws SQLException {
        if (!write) return execute(false, operation);
        try {
            if (!writers.tryLock(5, TimeUnit.SECONDS)) {
                throw new ApiError(503, "保存请求较多，请稍后重试");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("写入已取消", ex);
        }
        try {
            return execute(true, operation);
        } finally {
            writers.unlock();
        }
    }

    private <T> T execute(boolean write, Work<T> operation) throws SQLException {
        try (var c = db.open(); var control = c.createStatement()) {
            // 写事务先拿锁再判定当前版本、归属和可用状态，避免两个客户端同时通过检查。
            control.execute(write ? "BEGIN IMMEDIATE" : "BEGIN");
            try {
                if (write) {
                    var actor = Actor.current();
                    try (var q = sql(c, "SELECT admin FROM users WHERE id=? AND enabled=1",
                            actor.id()); var rs = q.executeQuery()) {
                        if (!rs.next() || actor.admin() != rs.getBoolean(1))
                            throw new ApiError(401, "账号状态已发生变化，请重新登录");
                    }
                }
                T result = operation.run(c);
                control.execute("COMMIT");
                return result;
            } catch (SQLException | RuntimeException problem) {
                try {
                    control.execute("ROLLBACK");
                } catch (SQLException suppressed) {
                    problem.addSuppressed(suppressed);
                }
                throw problem;
            }
        }
    }

    static PreparedStatement sql(Connection c, String query, Object... args) throws SQLException {
        var stmt = c.prepareStatement(query);
        try {
            for (int i = 0; i < args.length; i++) stmt.setObject(i + 1, args[i]);
            return stmt;
        } catch (SQLException ex) {
            stmt.close();
            throw ex;
        }
    }

    static int update(Connection c, String query, Object... args) throws SQLException {
        try (var stmt = sql(c, query, args)) {
            return stmt.executeUpdate();
        }
    }

    static long activeHouse(Connection c, long id) throws SQLException {
        try (var find = sql(c, "SELECT creator_id FROM houses WHERE id=? AND deleted=0", id);
             var row = find.executeQuery()) {
            if (!row.next()) throw new ApiError(404, "房源不存在或已移入回收站");
            return row.getLong(1);
        }
    }

    static void event(Connection c, long house, String event) throws SQLException {
        update(c, "UPDATE houses SET updated_at=? WHERE id=?", System.currentTimeMillis(), house);
        update(c, "INSERT INTO house_history(house_id,actor_id,event,happened_at) VALUES (?,?,?,?)",
                house, Actor.current().id(), event, System.currentTimeMillis());
    }

    static String code(long id) {
        return String.format(Locale.ROOT, "FY%06d", id);
    }

    private static void checkAddress(Connection c, String key, long except) throws SQLException {
        try (var q = sql(c, "SELECT id,deleted FROM houses WHERE address_key=? AND id<>?", key, except);
             var r = q.executeQuery()) {
            if (!r.next()) return;
            String target = code(r.getLong(1));
            throw new ApiError(409, r.getBoolean(2)
                    ? "同一地址的房源 " + target + " 在回收站中，请联系管理员恢复"
                    : "该地址已经建档，房源编号 " + target + "，请检查小区、楼栋、单元和房号");
        }
    }

    View save(Long id, HouseForm input) throws SQLException {
        HouseForm checked = input.validated();
        if (id != null && checked.version() == null) throw new ApiError(400, "更新房源需要版本号，请刷新");
        return tx(true, c -> {
            var location = AddressBook.resolve(c, checked.district(), checked.community());
            var form = checked.locatedAt(location);
            long saved;
            if (id == null) {
                saved = create(c, form, location.id(), "新增房源");
            } else {
                saved = id;
                activeHouse(c, saved);
                String state = LeaseBook.status(c, saved);
                if (state != null && !state.equals(form.status()))
                    throw new ApiError(409, "出租状态由租约管理，请保留“" + state + "”或先办理退租");
                replace(c, saved, form.version(), form, location.id(), "修改资料");
            }
            return load(c, saved, false).getFirst();
        });
    }

    long create(Connection c, HouseForm form, long communityId, String eventName) throws SQLException {
        long now = System.currentTimeMillis();
        String key = json.writeValueAsString(form.addressKey());
        checkAddress(c, key, 0);
        long saved;
        try (var insert = sql(c, """
                INSERT INTO houses(address_key,payload,creator_id,created_at,updated_at)
                VALUES(?,?,?,?,?) RETURNING id
                """, key, json.writeValueAsString(form), Actor.current().id(), now, now);
             var rs = insert.executeQuery()) {
            if (!rs.next()) throw new SQLException("保存房源未返回编号");
            saved = rs.getLong(1);
        }
        event(c, saved, eventName);
        HouseIndex.index(c, saved, form, communityId);
        return saved;
    }

    void syncStatus(Connection c, long id, String operation) throws SQLException {
        String status = LeaseBook.status(c, id);
        if (status == null) status = "空置";
        long version, community;
        HouseForm form;
        try (var q = sql(c, """
                SELECT h.version,i.community_id,h.payload FROM houses h JOIN house_index i ON i.id=h.id
                WHERE h.id=? AND h.deleted=0
                """, id); var row = q.executeQuery()) {
            if (!row.next()) throw new ApiError(404, "房源不存在");
            version = row.getLong(1);
            community = row.getLong(2);
            var data = (tools.jackson.databind.node.ObjectNode) json.readTree(row.getString(3));
            if (status.equals(data.path("status").asString())) {
                event(c, id, operation);
                return;
            }
            data.put("status", status);
            form = json.treeToValue(data, HouseForm.class);
        }
        replace(c, id, version, form, community, operation);
    }

    private void replace(Connection c, long id, long version, HouseForm form, long communityId, String event)
            throws SQLException {
        long now = System.currentTimeMillis();
        String key = json.writeValueAsString(form.addressKey());
        checkAddress(c, key, id);
        update(c, """
                INSERT INTO house_history(house_id,actor_id,event,happened_at,previous_payload)
                SELECT id,?,?,?,payload FROM houses WHERE id=?
                """, Actor.current().id(), event, now, id);
        int n = update(c, """
                UPDATE houses SET payload=?,address_key=?,version=version+1,updated_at=? WHERE id=? AND version=?
                """, json.writeValueAsString(form), key, now, id, version);
        if (n == 0) throw new ApiError(409, "这套房的资料已被修改，请刷新核对后再保存");
        HouseIndex.index(c, id, form, communityId);
    }

    /** 管理员修改小区时同步更新全部关联档案，含回收站。分页读取避免修改游标正在扫描的索引。 */
    void relocate(Connection c, AddressBook.Location location) throws SQLException {
        Actor.requireAdmin();
        record Row(long id, long version, HouseForm form) {}
        var batch = new ArrayList<Row>();
        long last = 0;
        do {
            batch.clear();
            try (var q = sql(c, """
                    SELECT h.id,h.version,h.payload FROM house_index i JOIN houses h ON h.id=i.id
                    WHERE i.community_id=? AND i.id>? ORDER BY i.id LIMIT 128
                    """, location.id(), last); var r = q.executeQuery()) {
                while (r.next()) {
                    last = r.getLong(1);
                    batch.add(new Row(last, r.getLong(2), json.readValue(r.getString(3), HouseForm.class)));
                }
            }
            for (var row : batch) {
                replace(c, row.id(), row.version(), row.form().locatedAt(location), location.id(), "修改小区地址");
            }
        } while (batch.size() == 128);
    }

    void toggleDeleted(long id, boolean restore) throws SQLException {
        var actor = Actor.current();
        if (restore) Actor.requireAdmin();
        tx(true, c -> {
            if (!restore && activeHouse(c, id) != actor.id() && !actor.admin())
                throw new ApiError(403, "只能删除自己创建的房源");
            if (!restore && LeaseBook.unsettled(c, id))
                throw new ApiError(409, "这套房有未结束的租约或未结清的账单，请先办理退租并结清款项");
            if (update(c, "UPDATE houses SET deleted=?,version=version+1 WHERE id=? AND deleted=?",
                    restore ? 0 : 1, id, restore ? 1 : 0) != 1)
                throw new ApiError(404, "房源不存在或状态已改变");
            event(c, id, restore ? "恢复房源" : "移入回收站");
            return null;
        });
    }

    List<View> list(boolean deleted) throws SQLException {
        if (deleted) Actor.requireAdmin();
        return tx(false, c -> load(c, null, deleted));
    }

    record FollowInput(String method, String subject, String content, String nextDate, Long assigneeId) {}

    void addFollow(long id, FollowInput input) throws SQLException {
        String method = HouseForm.field(input.method, "跟进方式", 40, false);
        String subject = HouseForm.field(input.subject, "跟进事项", 100, false);
        String content = HouseForm.field(input.content, "跟进内容", 5000, true);
        String next = HouseForm.date(input.nextDate, "下次跟进日");
        Actor actor = Actor.current();
        Long assignee = input.assigneeId == null ? Long.valueOf(actor.id()) : input.assigneeId;
        tx(true, c -> {
            activeHouse(c, id);
            if (!next.isEmpty()) {
                try (var find = sql(c, "SELECT 1 FROM users WHERE id=? AND enabled=1", assignee);
                     var row = find.executeQuery()) {
                    if (!row.next()) throw new ApiError(400, "请指定在职员工处理回访");
                }
            }
            update(c, """
                    INSERT INTO house_follows(house_id,author_id,created_at,method,subject,content,next_date,assignee_id)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, id, actor.id(), System.currentTimeMillis(), method, subject, content, next,
                    next.isEmpty() ? null : assignee);
            event(c, id, "添加跟进");
            return null;
        });
    }

    void finishFollow(long followId) throws SQLException {
        tx(true, c -> {
            long house;
            try (var find = sql(c, """
                    SELECT f.house_id,f.done FROM house_follows f JOIN houses h ON f.house_id=h.id
                    WHERE f.id=? AND h.deleted=0 AND f.next_date<>''
                    """, followId); var row = find.executeQuery()) {
                if (!row.next()) throw new ApiError(404, "回访待办不存在");
                if (row.getBoolean(2)) return null;
                house = row.getLong(1);
            }
            update(c, "UPDATE house_follows SET done=1 WHERE id=?", followId);
            event(c, house, "完成回访 #" + followId);
            return null;
        });
    }

    View get(long id) throws SQLException {
        return tx(false, c -> {
            var views = load(c, id, false);
            if (views.isEmpty()) throw new ApiError(404, "房源不存在或已移入回收站");
            return views.getFirst();
        });
    }

    private List<View> load(Connection c, Long id, boolean deleted) throws SQLException {
        return load(c, id == null ? null : List.of(id), deleted, false);
    }

    List<View> pageItems(Connection c, List<Long> ids, boolean deleted) throws SQLException {
        return load(c, ids, deleted, true);
    }

    private List<View> load(Connection c, List<Long> ids, boolean deleted, boolean latestOnly) throws SQLException {
        if (ids != null && ids.isEmpty()) return List.of();
        var index = new LinkedHashMap<Long, View>();
        String filter = " h.deleted=?";
        var args = new ArrayList<Object>();
        args.add(deleted ? 1 : 0);
        if (ids != null) {
            filter += " AND h.id IN (" + "?,".repeat(ids.size() - 1) + "?)";
            args.addAll(ids);
        }
        Object[] values = args.toArray();
        try (var stmt = sql(c, "SELECT h.*,u.name," + AddressBook.HOUSE_SHARED_NAME + """
                    FROM houses h JOIN users u ON h.creator_id=u.id
                    WHERE
                    """ + filter + " ORDER BY h.updated_at DESC,h.id DESC", values);
             var r = stmt.executeQuery()) {
            while (r.next()) {
                long number = r.getLong("id");
                var view = new View(number, code(number), r.getLong("version"), r.getLong("creator_id"),
                        r.getString("name"), r.getLong("created_at"), r.getLong("updated_at"),
                        json.readValue(r.getString("payload"), HouseForm.class), r.getBoolean("shared_name"),
                        new ArrayList<>(), new ArrayList<>());
                index.put(number, view);
            }
        }
        if (index.isEmpty()) return List.of();
        // 只展开已选中的档案，房屋、照片和跟进均取自同一读快照。
        try (var stmt = sql(c, """
                    SELECT p.* FROM house_photos p JOIN houses h ON h.id=p.house_id
                    WHERE p.removed_at IS NULL AND
                    """ + filter + " ORDER BY p.house_id,p.position,p.id", values); var r = stmt.executeQuery()) {
            while (r.next()) {
                index.get(r.getLong("house_id")).photos.add(new Photo(r.getLong("id"), r.getString("category"),
                        r.getBoolean("cover"), r.getLong("uploader_id")));
            }
        }
        String notes = latestOnly ? """
                    JOIN house_follows f ON f.id=(
                        SELECT id FROM house_follows WHERE house_id=h.id
                        ORDER BY created_at DESC,id DESC LIMIT 1
                    )
                    """ : "JOIN house_follows f ON h.id=f.house_id ";
        try (var stmt = sql(c, "SELECT f.*,a.name AS author,u.name AS assignee FROM houses h " + notes + """
                    JOIN users a ON a.id=f.author_id
                    LEFT JOIN users u ON u.id=f.assignee_id
                    WHERE
                    """ + filter + " ORDER BY f.house_id,f.id DESC", values); var r = stmt.executeQuery()) {
            while (r.next()) {
                long assignee = r.getLong("assignee_id");
                boolean unassigned = r.wasNull();
                var follow = new Follow(r.getLong("id"), r.getLong("author_id"), r.getString("author"),
                        r.getLong("created_at"), r.getString("method"), r.getString("subject"), r.getString("content"),
                        r.getString("next_date"), unassigned ? null : assignee,
                        unassigned ? "" : r.getString("assignee"), r.getBoolean("done"));
                index.get(r.getLong("house_id")).follows.add(follow);
            }
        }
        return ids == null ? List.copyOf(index.values()) : ids.stream().map(index::get).toList();
    }
}
