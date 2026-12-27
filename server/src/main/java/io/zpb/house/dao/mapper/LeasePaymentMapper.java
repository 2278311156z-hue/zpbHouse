package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.zpb.house.dao.entity.LeasePaymentEntity;
import io.zpb.house.dao.entity.RentCash;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface LeasePaymentMapper extends BaseMapper<LeasePaymentEntity> {
    record Payment(
            long id,
            String category,
            long delta,
            String paidOn,
            String note,
            String operator,
            long createdAt,
            String voidedBy,
            long voidedAt,
            String reason) {}

    List<String> rentPaymentYears();

    RentCash rentCash(@Param("start") String first, @Param("end") String last);

    List<Payment> forLease(@Param("leaseId") long leaseId);
}
