package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("address_district")
public final class DistrictEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;
    private String nameKey;
    private Boolean builtin;

    public Long getId() {
        return id;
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
}
