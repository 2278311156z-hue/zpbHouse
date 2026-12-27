package io.zpb.house.service;

import io.zpb.house.dao.AccountRepository;
import io.zpb.house.dao.HouseQueryRepository;
import io.zpb.house.dao.HouseRepository;
import io.zpb.house.dao.entity.NewFollow;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.dto.FollowInput;
import io.zpb.house.model.vo.HouseViews.View;
import java.sql.SQLException;
import java.util.List;
import org.springframework.stereotype.Component;

/** 房屋档案按整份保存。照片和跟进是共享的新增记录，单独写入，不参与整份覆盖。 */
@Component
public record HouseService(BusinessTransactions transactions, HouseRecords records, HouseQueryRepository queries) {
    public View save(Long id, HouseForm input) throws SQLException {
        HouseForm checked = input.validated();
        if (id != null && checked.version() == null) throw new ApiError(400, "更新房源需要版本号，请刷新");
        return transactions.write(c -> {
            var location = AddressService.resolve(c, checked.district(), checked.community());
            var form = checked.locatedAt(location);
            long saved;
            if (id == null) {
                saved = records.create(c, form, location.id(), "新增房源");
            } else {
                saved = id;
                HouseRecords.activeHouse(c, saved);
                String state = LeaseService.status(c, saved);
                if (state != null && !state.equals(form.status()))
                    throw new ApiError(409, "出租状态由租约管理，请保留“" + state + "”或先办理退租");
                records.replace(c, saved, form.version(), form, location.id(), "修改资料");
            }
            return queries.load(c, saved, false).getFirst();
        });
    }

    public void toggleDeleted(long id, boolean restore) throws SQLException {
        var actor = Actor.current();
        if (restore) Actor.requireAdmin();
        transactions.write(c -> {
            if (!restore && HouseRecords.activeHouse(c, id) != actor.id() && !actor.admin())
                throw new ApiError(403, "只能删除自己创建的房源");
            if (!restore && LeaseService.unsettled(c, id)) throw new ApiError(409, "这套房有未结束的租约或未结清的账单，请先办理退租并结清款项");
            int changed = HouseRepository.toggleDeleted(c, id, restore);
            if (changed != 1) throw new ApiError(404, "房源不存在或状态已改变");
            HouseRecords.event(c, id, restore ? "恢复房源" : "移入回收站");
            return null;
        });
    }

    public List<View> list(boolean deleted) throws SQLException {
        if (deleted) Actor.requireAdmin();
        return transactions.read(c -> queries.load(c, null, deleted));
    }

    public void addFollow(long id, FollowInput input) throws SQLException {
        String method = HouseForm.field(input.method(), "跟进方式", 40, false);
        String subject = HouseForm.field(input.subject(), "跟进事项", 100, false);
        String content = HouseForm.field(input.content(), "跟进内容", 5000, true);
        String next = HouseForm.date(input.nextDate(), "下次跟进日");
        Actor actor = Actor.current();
        Long assignee = input.assigneeId() == null ? Long.valueOf(actor.id()) : input.assigneeId();
        transactions.write(c -> {
            HouseRecords.activeHouse(c, id);
            if (!next.isEmpty() && !AccountRepository.enabled(c, assignee)) {
                throw new ApiError(400, "请指定在职员工处理回访");
            }
            var follow = new NewFollow(
                    id,
                    actor.id(),
                    System.currentTimeMillis(),
                    method,
                    subject,
                    content,
                    next,
                    next.isEmpty() ? null : assignee);
            HouseRepository.addFollow(c, follow);
            HouseRecords.event(c, id, "添加跟进");
            return null;
        });
    }

    public void finishFollow(long followId) throws SQLException {
        transactions.write(c -> {
            var task = HouseRepository.findTask(c, followId);
            if (task == null) throw new ApiError(404, "回访待办不存在");
            if (task.done()) return null;
            HouseRepository.finishTask(c, followId);
            HouseRecords.event(c, task.houseId(), "完成回访 #" + followId);
            return null;
        });
    }

    public View get(long id) throws SQLException {
        return transactions.read(c -> {
            var views = queries.load(c, id, false);
            if (views.isEmpty()) throw new ApiError(404, "房源不存在或已移入回收站");
            return views.getFirst();
        });
    }
}
