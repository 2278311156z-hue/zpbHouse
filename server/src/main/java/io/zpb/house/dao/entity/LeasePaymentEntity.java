package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("lease_payments")
public final class LeasePaymentEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long leaseId;
    private String category;
    private Long delta;
    private String paidOn;
    private String note;
    private Long operatorId;
    private Long createdAt;
    private Long voidedBy;
    private Long voidedAt;
    private String reason;

    public Long getId() {
        return id;
    }

    public Long getLeaseId() {
        return leaseId;
    }

    public String getCategory() {
        return category;
    }

    public Long getDelta() {
        return delta;
    }

    public String getPaidOn() {
        return paidOn;
    }

    public String getNote() {
        return note;
    }

    public Long getOperatorId() {
        return operatorId;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public Long getVoidedBy() {
        return voidedBy;
    }

    public Long getVoidedAt() {
        return voidedAt;
    }

    public String getReason() {
        return reason;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public void setLeaseId(Long leaseId) {
        this.leaseId = leaseId;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public void setDelta(Long delta) {
        this.delta = delta;
    }

    public void setPaidOn(String paidOn) {
        this.paidOn = paidOn;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public void setOperatorId(Long operatorId) {
        this.operatorId = operatorId;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public void setVoidedBy(Long voidedBy) {
        this.voidedBy = voidedBy;
    }

    public void setVoidedAt(Long voidedAt) {
        this.voidedAt = voidedAt;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
