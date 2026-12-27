package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("lease_renewals")
public final class LeaseRenewalEntity {
    @TableId(type = IdType.INPUT)
    private Long renewalId;

    private Long previousId;
    private String cancelledOn;

    public Long getRenewalId() {
        return renewalId;
    }

    public Long getPreviousId() {
        return previousId;
    }

    public String getCancelledOn() {
        return cancelledOn;
    }

    public void setRenewalId(Long renewalId) {
        this.renewalId = renewalId;
    }

    public void setPreviousId(Long previousId) {
        this.previousId = previousId;
    }

    public void setCancelledOn(String cancelledOn) {
        this.cancelledOn = cancelledOn;
    }
}
