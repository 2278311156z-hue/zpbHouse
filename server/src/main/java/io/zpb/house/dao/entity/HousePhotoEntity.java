package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("house_photos")
public final class HousePhotoEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long houseId;
    private String storageKey;
    private String category;
    private Integer position;
    private Boolean cover;
    private Long uploaderId;
    private Long removedAt;

    public Long getId() {
        return id;
    }

    public Long getHouseId() {
        return houseId;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public String getCategory() {
        return category;
    }

    public Integer getPosition() {
        return position;
    }

    public Boolean getCover() {
        return cover;
    }

    public Long getUploaderId() {
        return uploaderId;
    }

    public Long getRemovedAt() {
        return removedAt;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public void setHouseId(Long houseId) {
        this.houseId = houseId;
    }

    public void setStorageKey(String storageKey) {
        this.storageKey = storageKey;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public void setPosition(Integer position) {
        this.position = position;
    }

    public void setCover(Boolean cover) {
        this.cover = cover;
    }

    public void setUploaderId(Long uploaderId) {
        this.uploaderId = uploaderId;
    }

    public void setRemovedAt(Long removedAt) {
        this.removedAt = removedAt;
    }
}
