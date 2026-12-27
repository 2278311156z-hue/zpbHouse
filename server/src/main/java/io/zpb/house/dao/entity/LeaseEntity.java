package io.zpb.house.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("leases")
public final class LeaseEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long houseId;
    private String tenant;
    private String phone;
    private String startDate;
    private String endDate;
    private Long rent;
    private Long deposit;
    private Integer cycle;
    private String notes;
    private Long creatorId;
    private Long createdAt;
    private String checkedOut;
    private Long closedBy;
    private Long closedAt;
    private String closingNote;
    private Long version;

    public Long getId() {
        return id;
    }

    public Long getHouseId() {
        return houseId;
    }

    public String getTenant() {
        return tenant;
    }

    public String getPhone() {
        return phone;
    }

    public String getStartDate() {
        return startDate;
    }

    public String getEndDate() {
        return endDate;
    }

    public Long getRent() {
        return rent;
    }

    public Long getDeposit() {
        return deposit;
    }

    public Integer getCycle() {
        return cycle;
    }

    public String getNotes() {
        return notes;
    }

    public Long getCreatorId() {
        return creatorId;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public String getCheckedOut() {
        return checkedOut;
    }

    public Long getClosedBy() {
        return closedBy;
    }

    public Long getClosedAt() {
        return closedAt;
    }

    public String getClosingNote() {
        return closingNote;
    }

    public Long getVersion() {
        return version;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public void setHouseId(Long houseId) {
        this.houseId = houseId;
    }

    public void setTenant(String tenant) {
        this.tenant = tenant;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public void setStartDate(String startDate) {
        this.startDate = startDate;
    }

    public void setEndDate(String endDate) {
        this.endDate = endDate;
    }

    public void setRent(Long rent) {
        this.rent = rent;
    }

    public void setDeposit(Long deposit) {
        this.deposit = deposit;
    }

    public void setCycle(Integer cycle) {
        this.cycle = cycle;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public void setCreatorId(Long creatorId) {
        this.creatorId = creatorId;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public void setCheckedOut(String checkedOut) {
        this.checkedOut = checkedOut;
    }

    public void setClosedBy(Long closedBy) {
        this.closedBy = closedBy;
    }

    public void setClosedAt(Long closedAt) {
        this.closedAt = closedAt;
    }

    public void setClosingNote(String closingNote) {
        this.closingNote = closingNote;
    }

    public void setVersion(Long version) {
        this.version = version;
    }
}
