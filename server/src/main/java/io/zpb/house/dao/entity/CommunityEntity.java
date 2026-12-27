package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("address_community")
public final class CommunityEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long districtId;
    private String name;
    private String nameKey;
    private Boolean builtin;
    private Long version;

    public Long getId() {
        return id;
    }

    public Long getDistrictId() {
        return districtId;
    }

    public String getName() {
        return name;
    }

    public String getNameKey() {
        return nameKey;
    }

    public Boolean getBuiltin() {
        return builtin;
    }

    public Long getVersion() {
        return version;
    }
}
