package io.zpb.house.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.zpb.house.dao.AccountRepository;
import io.zpb.house.dao.Db;
import io.zpb.house.dao.HouseTransactions;
import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.entity.HouseEntity;
import io.zpb.house.dao.mapper.HouseMapper;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.Location;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 房屋档案按整份保存。照片和跟进是共享的新增记录，单独写入，不参与整份覆盖。 */
@Component
public final class HouseService {
    public record Photo(long id, String category, boolean cover, long uploaderId) {}

    public record Follow(
            long id,
            long authorId,
            String authorName,
            long createdAt,
            String method,
            String subject,
            String content,
            String nextDate,
            Long assigneeId,
            String assigneeName,
            boolean done) {}

    public record View(
            long id,
            String code,
            long version,
            long creatorId,
            String creatorName,
            long createdAt,
            long updatedAt,
            @JsonUnwrapped HouseForm form,
            boolean sharedName,
            List<Photo> photos,
            List<Follow> follows) {}

    private final HouseTransactions transactions;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HouseQueries queries = new HouseQueries(json);
    private volatile LocalDate leaseDay;

    public HouseService(Db db) throws SQLException {
        transactions = new HouseTransactions(db);
        try (var connection = db.open()) {
            HouseSchema.install(connection, json);
        }
    }

    /** 与停用用户共享事务。回收站中尚未完成的待办也交接，恢复后不会指派给已停用用户。 */
    public static void reassign(Connection connection, long fromUserId, long toUserId) throws SQLException {
        Mappers.call(connection, HouseMapper.class, mapper -> mapper.reassign(fromUserId, toUserId));
    }

    public <T> T tx(boolean write, HouseTransactions.Work<T> operation) throws SQLException {
        var day = LeaseService.today();
        if (!day.equals(leaseDay)) rollLeaseDay(day);
        return transactions.run(write, operation);
    }

    // 当天第一笔请求才检查未来合约是否已开始，服务关机跨日也能补齐。没有租约的旧档案保持原状。
    private synchronized void rollLeaseDay(LocalDate day) throws SQLException {
        if (day.equals(leaseDay)) return;
        if (transactions.run(false, c -> !LeaseService.starting(c, day).isEmpty())) {
            transactions.run(true, c -> {
                for (long id : LeaseService.starting(c, day)) syncStatus(c, id, "租约自动生效");
                return null;
            });
        }
        leaseDay = day;
    }

    public static long activeHouse(Connection c, long id) throws SQLException {
        var house = Mappers.call(
                c,
                HouseMapper.class,
                mapper -> mapper.selectOne(Wrappers.lambdaQuery(HouseEntity.class)
                        .select(HouseEntity::getCreatorId)
                        .eq(HouseEntity::getId, id)
                        .eq(HouseEntity::getDeleted, false)));
        if (house == null) throw new ApiError(404, "房源不存在或已移入回收站");
        return house.getCreatorId();
    }

    public static void event(Connection c, long house, String event) throws SQLException {
        long now = System.currentTimeMillis();
        Mappers.call(c, HouseMapper.class, mapper -> {
            mapper.update(Wrappers.lambdaUpdate(HouseEntity.class)
                    .set(HouseEntity::getUpdatedAt, now)
                    .eq(HouseEntity::getId, house));
            return mapper.addEvent(house, Actor.current().id(), event, now);
        });
    }

    public static String code(long id) {
        return String.format(Locale.ROOT, "FY%06d", id);
    }

    private static void checkAddress(Connection c, String key, long except) throws SQLException {
        var existing = Mappers.call(
                c,
                HouseMapper.class,
                mapper -> mapper.selectOne(Wrappers.lambdaQuery(HouseEntity.class)
                        .select(HouseEntity::getId, HouseEntity::getDeleted)
                        .eq(HouseEntity::getAddressKey, key)
                        .ne(HouseEntity::getId, except)));
        if (existing == null) return;
        String target = code(existing.getId());
        throw new ApiError(
                409,
                existing.getDeleted()
                        ? "同一地址的房源 " + target + " 在回收站中，请联系管理员恢复"
                        : "该地址已经建档，房源编号 " + target + "，请检查小区、楼栋、单元和房号");
    }

    public View save(Long id, HouseForm input) throws SQLException {
        HouseForm checked = input.validated();
        if (id != null && checked.version() == null) throw new ApiError(400, "更新房源需要版本号，请刷新");
        return tx(true, c -> {
            var location = AddressService.resolve(c, checked.district(), checked.community());
            var form = checked.locatedAt(location);
            long saved;
            if (id == null) {
                saved = create(c, form, location.id(), "新增房源");
            } else {
                saved = id;
                activeHouse(c, saved);
                String state = LeaseService.status(c, saved);
                if (state != null && !state.equals(form.status()))
                    throw new ApiError(409, "出租状态由租约管理，请保留“" + state + "”或先办理退租");
                replace(c, saved, form.version(), form, location.id(), "修改资料");
            }
            return queries.load(c, saved, false).getFirst();
        });
    }

    public long create(Connection c, HouseForm form, long communityId, String eventName) throws SQLException {
        long now = System.currentTimeMillis();
        String key = json.writeValueAsString(form.addressKey());
        checkAddress(c, key, 0);
        Long saved = Mappers.call(
                c,
                HouseMapper.class,
                mapper -> mapper.create(
                        key, json.writeValueAsString(form), Actor.current().id(), now));
        if (saved == null) throw new SQLException("保存房源未返回编号");
        event(c, saved, eventName);
        HouseIndex.index(c, saved, form, communityId);
        return saved;
    }

    public void syncStatus(Connection c, long id, String operation) throws SQLException {
        String status = LeaseService.status(c, id);
        if (status == null) status = "空置";
        var row = Mappers.call(c, HouseMapper.class, mapper -> mapper.findActive(id));
        if (row == null) throw new ApiError(404, "房源不存在");
        var data = (tools.jackson.databind.node.ObjectNode) json.readTree(row.payload());
        if (status.equals(data.path("status").asString())) {
            event(c, id, operation);
            return;
        }
        data.put("status", status);
        replace(c, id, row.version(), json.treeToValue(data, HouseForm.class), row.communityId(), operation);
    }

    private void replace(Connection c, long id, long version, HouseForm form, long communityId, String event)
            throws SQLException {
        long now = System.currentTimeMillis();
        String key = json.writeValueAsString(form.addressKey());
        checkAddress(c, key, id);
        int n = Mappers.call(c, HouseMapper.class, mapper -> {
            mapper.snapshot(id, Actor.current().id(), event, now);
            return mapper.replace(id, version, json.writeValueAsString(form), key, now);
        });
        if (n == 0) throw new ApiError(409, "这套房的资料已被修改，请刷新核对后再保存");
        HouseIndex.index(c, id, form, communityId);
    }

    /** 管理员修改小区时同步更新全部关联档案，含回收站。分页读取避免修改游标正在扫描的索引。 */
    public void relocate(Connection c, Location location) throws SQLException {
        Actor.requireAdmin();
        long last = 0;
        while (true) {
            long cursor = last;
            var batch = Mappers.call(c, HouseMapper.class, mapper -> mapper.findCommunityBatch(location.id(), cursor));
            for (var row : batch) {
                var form = json.readValue(row.payload(), HouseForm.class);
                replace(c, row.id(), row.version(), form.locatedAt(location), location.id(), "修改小区地址");
                last = row.id();
            }
            if (batch.size() < 128) return;
        }
    }

    public void toggleDeleted(long id, boolean restore) throws SQLException {
        var actor = Actor.current();
        if (restore) Actor.requireAdmin();
        tx(true, c -> {
            if (!restore && activeHouse(c, id) != actor.id() && !actor.admin()) throw new ApiError(403, "只能删除自己创建的房源");
            if (!restore && LeaseService.unsettled(c, id)) throw new ApiError(409, "这套房有未结束的租约或未结清的账单，请先办理退租并结清款项");
            int changed = Mappers.call(c, HouseMapper.class, mapper -> mapper.toggleDeleted(id, restore));
            if (changed != 1) throw new ApiError(404, "房源不存在或状态已改变");
            event(c, id, restore ? "恢复房源" : "移入回收站");
            return null;
        });
    }

    public List<View> list(boolean deleted) throws SQLException {
        if (deleted) Actor.requireAdmin();
        return tx(false, c -> queries.load(c, null, deleted));
    }

    public record FollowInput(String method, String subject, String content, String nextDate, Long assigneeId) {}

    public void addFollow(long id, FollowInput input) throws SQLException {
        String method = HouseForm.field(input.method, "跟进方式", 40, false);
        String subject = HouseForm.field(input.subject, "跟进事项", 100, false);
        String content = HouseForm.field(input.content, "跟进内容", 5000, true);
        String next = HouseForm.date(input.nextDate, "下次跟进日");
        Actor actor = Actor.current();
        Long assignee = input.assigneeId == null ? Long.valueOf(actor.id()) : input.assigneeId;
        tx(true, c -> {
            activeHouse(c, id);
            if (!next.isEmpty() && !AccountRepository.enabled(c, assignee)) {
                throw new ApiError(400, "请指定在职员工处理回访");
            }
            var follow = new HouseMapper.NewFollow(
                    id,
                    actor.id(),
                    System.currentTimeMillis(),
                    method,
                    subject,
                    content,
                    next,
                    next.isEmpty() ? null : assignee);
            Mappers.call(c, HouseMapper.class, mapper -> mapper.addFollow(follow));
            event(c, id, "添加跟进");
            return null;
        });
    }

    public void finishFollow(long followId) throws SQLException {
        tx(true, c -> {
            var task = Mappers.call(c, HouseMapper.class, mapper -> mapper.findTask(followId));
            if (task == null) throw new ApiError(404, "回访待办不存在");
            if (task.done()) return null;
            Mappers.call(c, HouseMapper.class, mapper -> mapper.finishTask(followId));
            event(c, task.houseId(), "完成回访 #" + followId);
            return null;
        });
    }

    public View get(long id) throws SQLException {
        return tx(false, c -> {
            var views = queries.load(c, id, false);
            if (views.isEmpty()) throw new ApiError(404, "房源不存在或已移入回收站");
            return views.getFirst();
        });
    }

    public List<View> pageItems(Connection c, List<Long> ids, boolean deleted) throws SQLException {
        return queries.pageItems(c, ids, deleted);
    }
}
