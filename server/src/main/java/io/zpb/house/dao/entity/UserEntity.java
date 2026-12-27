package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("users")
public final class UserEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;
    private String phone;
    private String passwordHash;
    private Boolean admin;
    private Boolean enabled;
    private Boolean mustChange;
    private Long revision;

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getPhone() {
        return phone;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public Boolean getAdmin() {
        return admin;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public Boolean getMustChange() {
        return mustChange;
    }

    public Long getRevision() {
        return revision;
    }
}
