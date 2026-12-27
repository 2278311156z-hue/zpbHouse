package io.zpb.house.service;

import io.zpb.house.dao.HouseRepository;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.Location;
import io.zpb.house.model.vo.HouseViews;
import java.sql.Connection;
import java.sql.SQLException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 同一写事务中维护房源档案、历史记录和检索索引。 */
@Component
public final class HouseRecords {
    private final JsonMapper json = JsonMapper.builder().build();

    public static long activeHouse(Connection c, long id) throws SQLException {
        var house = HouseRepository.findActiveOwner(c, id);
        if (house == null) throw new ApiError(404, "房源不存在或已移入回收站");
        return house.getCreatorId();
    }

    public static void event(Connection c, long house, String event) throws SQLException {
        HouseRepository.event(c, house, event, Actor.current().id(), System.currentTimeMillis());
    }

    private static void checkAddress(Connection c, String key, long except) throws SQLException {
        var existing = HouseRepository.findDuplicate(c, key, except);
        if (existing == null) return;
        String target = HouseViews.code(existing.getId());
        throw new ApiError(
                409,
                existing.getDeleted()
                        ? "同一地址的房源 " + target + " 在回收站中，请联系管理员恢复"
                        : "该地址已经建档，房源编号 " + target + "，请检查小区、楼栋、单元和房号");
    }

    public long create(Connection c, HouseForm form, long communityId, String eventName) throws SQLException {
        String key = json.writeValueAsString(form.addressKey());
        checkAddress(c, key, 0);
        Long saved = HouseRepository.create(
                c, key, json.writeValueAsString(form), Actor.current().id(), System.currentTimeMillis());
        if (saved == null) throw new SQLException("保存房源未返回编号");
        event(c, saved, eventName);
        HouseIndex.index(c, saved, form, communityId);
        return saved;
    }

    public void syncStatus(Connection c, long id, String operation) throws SQLException {
        String status = LeaseService.status(c, id);
        if (status == null) status = "空置";
        var row = HouseRepository.findActive(c, id);
        if (row == null) throw new ApiError(404, "房源不存在");
        var data = (tools.jackson.databind.node.ObjectNode) json.readTree(row.payload());
        if (status.equals(data.path("status").asString())) {
            event(c, id, operation);
            return;
        }
        data.put("status", status);
        replace(c, id, row.version(), json.treeToValue(data, HouseForm.class), row.communityId(), operation);
    }

    void replace(Connection c, long id, long version, HouseForm form, long communityId, String event)
            throws SQLException {
        String key = json.writeValueAsString(form.addressKey());
        checkAddress(c, key, id);
        int n = HouseRepository.replace(
                c,
                id,
                version,
                json.writeValueAsString(form),
                key,
                event,
                Actor.current().id(),
                System.currentTimeMillis());
        if (n == 0) throw new ApiError(409, "这套房的资料已被修改，请刷新核对后再保存");
        HouseIndex.index(c, id, form, communityId);
    }

    /** 管理员修改小区时同步更新全部关联档案，含回收站。分页读取避免修改游标正在扫描的索引。 */
    public void relocate(Connection c, Location location) throws SQLException {
        Actor.requireAdmin();
        long last = 0;
        while (true) {
            long cursor = last;
            var batch = HouseRepository.communityBatch(c, location.id(), cursor);
            for (var row : batch) {
                var form = json.readValue(row.payload(), HouseForm.class);
                replace(c, row.id(), row.version(), form.locatedAt(location), location.id(), "修改小区地址");
                last = row.id();
            }
            if (batch.size() < 128) return;
        }
    }
}
