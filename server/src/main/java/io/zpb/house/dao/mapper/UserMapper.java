package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.zpb.house.dao.entity.UserEntity;
import org.apache.ibatis.annotations.Param;

public interface UserMapper extends BaseMapper<UserEntity> {
    /** 手机号重复或管理员已初始化时不创建账号，返回空值。 */
    Long createAccount(
            @Param("name") String name,
            @Param("phone") String phone,
            @Param("digest") String digest,
            @Param("admin") boolean admin,
            @Param("createdAt") long createdAt,
            @Param("initial") boolean initial);
}
