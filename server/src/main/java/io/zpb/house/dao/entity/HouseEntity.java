package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("houses")
public class HouseEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String addressKey;
    private Long creatorId;
    private Boolean deleted;
    private Long updatedAt;

    public Long getId() {
        return id;
    }

    public String getAddressKey() {
        return addressKey;
    }

    public Long getCreatorId() {
        return creatorId;
    }

    public Boolean getDeleted() {
        return deleted;
    }

    public Long getUpdatedAt() {
        return updatedAt;
    }
}
