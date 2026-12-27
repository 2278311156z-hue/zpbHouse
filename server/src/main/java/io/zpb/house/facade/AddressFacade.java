package io.zpb.house.facade;

import io.zpb.house.model.Actor;
import io.zpb.house.model.vo.AddressViews;
import io.zpb.house.service.AddressService;
import io.zpb.house.service.BusinessTransactions;
import io.zpb.house.service.HouseRecords;
import java.sql.SQLException;
import org.springframework.stereotype.Service;

/** 在房源事务内完成地址校验、字典修改和关联档案同步。 */
@Service
public record AddressFacade(BusinessTransactions transactions, HouseRecords store) {
    public AddressViews.Directory directory() throws SQLException {
        return transactions.read(c -> AddressService.directory(c, Actor.current()));
    }

    public long choose(Long districtId) throws SQLException {
        return transactions.write(
                c -> AddressService.chooseDefault(c, Actor.current().id(), districtId));
    }

    public AddressViews.District addDistrict(String name) throws SQLException {
        return transactions.write(c -> AddressService.addDistrict(c, name, false));
    }

    public void removeDistrict(long id) throws SQLException {
        Actor.requireAdmin();
        transactions.write(c -> {
            AddressService.removeDistrict(c, id);
            return null;
        });
    }

    public AddressViews.Community addCommunity(Long districtId, String name) throws SQLException {
        return transactions.write(c -> {
            var district = AddressService.district(c, districtId);
            var location = AddressService.addCommunity(c, district, name, false);
            return AddressService.community(c, location.id(), null);
        });
    }

    /** 只有在地址管理中明确确认另一处同名小区时才允许跨区新增。 */
    public AddressViews.Community addNamesake(long id, Long districtId, String name, Long version) throws SQLException {
        return transactions.write(c -> {
            var other = AddressService.community(c, id, version);
            var district = AddressService.district(c, districtId);
            var location = AddressService.addNamesake(c, other, district, name);
            return AddressService.community(c, location.id(), null);
        });
    }

    public AddressViews.Community change(long id, Long districtId, String name, Long version) throws SQLException {
        Actor.requireAdmin();
        return transactions.write(c -> {
            var previous = AddressService.community(c, id, version);
            var district = AddressService.district(c, districtId);
            AddressService.change(c, store, previous, district, name);
            return AddressService.community(c, id, null);
        });
    }

    public void removeCommunity(long id, Long version) throws SQLException {
        Actor.requireAdmin();
        transactions.write(c -> {
            AddressService.removeCommunity(c, id, version);
            return null;
        });
    }
}
