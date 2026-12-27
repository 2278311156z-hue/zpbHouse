package io.zpb.house.facade;

import io.zpb.house.model.Actor;
import io.zpb.house.service.AddressService;
import io.zpb.house.service.HouseService;
import java.sql.SQLException;
import org.springframework.stereotype.Service;

/** 在房源事务内完成地址校验、字典修改和关联档案同步。 */
@Service
public final class AddressFacade {
    private final HouseService store;

    public AddressFacade(HouseService store) {
        this.store = store;
    }

    public AddressService.Directory directory() throws SQLException {
        return store.tx(false, c -> AddressService.directory(c, Actor.current()));
    }

    public long choose(Long districtId) throws SQLException {
        return store.tx(
                true, c -> AddressService.chooseDefault(c, Actor.current().id(), districtId));
    }

    public AddressService.District addDistrict(String name) throws SQLException {
        return store.tx(true, c -> AddressService.addDistrict(c, name, false));
    }

    public void removeDistrict(long id) throws SQLException {
        Actor.requireAdmin();
        store.tx(true, c -> {
            AddressService.removeDistrict(c, id);
            return null;
        });
    }

    public AddressService.Community addCommunity(Long districtId, String name) throws SQLException {
        return store.tx(true, c -> {
            var district = AddressService.district(c, districtId);
            var location = AddressService.addCommunity(c, district, name, false);
            return AddressService.community(c, location.id(), null);
        });
    }

    /** 只有在地址管理中明确确认另一处同名小区时才允许跨区新增。 */
    public AddressService.Community addNamesake(long id, Long districtId, String name, Long version)
            throws SQLException {
        return store.tx(true, c -> {
            var other = AddressService.community(c, id, version);
            var district = AddressService.district(c, districtId);
            var location = AddressService.addNamesake(c, other, district, name);
            return AddressService.community(c, location.id(), null);
        });
    }

    public AddressService.Community change(long id, Long districtId, String name, Long version) throws SQLException {
        Actor.requireAdmin();
        return store.tx(true, c -> {
            var previous = AddressService.community(c, id, version);
            var district = AddressService.district(c, districtId);
            AddressService.change(c, store, previous, district, name);
            return AddressService.community(c, id, null);
        });
    }

    public void removeCommunity(long id, Long version) throws SQLException {
        Actor.requireAdmin();
        store.tx(true, c -> {
            AddressService.removeCommunity(c, id, version);
            return null;
        });
    }
}
