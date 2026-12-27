package io.zpb.house.model.vo;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.zpb.house.model.HouseForm;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class HouseViews {
    private HouseViews() {}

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

    public record Page(
            List<View> items,
            long total,
            Map<String, Long> counts,
            int page,
            String revision,
            String nextCode,
            long dueTasks) {}

    public record Options(
            List<String> districts, List<String> communities, List<String> orientations, List<String> decorations) {}

    public record Revision(String revision) {}

    public static String code(long id) {
        return String.format(Locale.ROOT, "FY%06d", id);
    }
}
