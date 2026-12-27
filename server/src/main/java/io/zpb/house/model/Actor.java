package io.zpb.house.model;

import io.zpb.house.exception.ApiError;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 服务端对当前请求重新校验会话后的用户快照，不从客户端请求体接收。 */
public record Actor(long id, String name, String phone, boolean admin, boolean mustChange) {
    public static Actor current() {
        var attrs = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        if (attrs.getRequest().getAttribute(Actor.class.getName()) instanceof Actor actor) {
            return actor;
        }
        throw new ApiError(401, "请先登录");
    }

    public static Actor requireAdmin() {
        var actor = current();
        if (!actor.admin()) throw new ApiError(403, "仅管理员可执行此操作");
        return actor;
    }
}
