package io.zpb.house.model.vo;

import java.util.List;
import java.util.Map;

/** 每一行对应一条有跟进日期的记录，同一房源可以安排多次回访。 */
public record FollowTasks(List<Item> items, Map<String, Long> counts, String today, int page, int pages) {
    public record Item(
            long id,
            long houseId,
            String district,
            String community,
            boolean sharedName,
            String building,
            String unit,
            String room,
            String nextDate,
            String assigneeName,
            String subject,
            String content,
            boolean done) {}
}
