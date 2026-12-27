package io.zpb.house;

import java.sql.SQLException;

/** 在房源事务内完成地址校验、字典修改和关联档案同步。 */
final class AddressService {
    private final HouseStore store;

    AddressService(HouseStore store) {
        this.store = store;
    }

    AddressBook.Directory directory() throws SQLException {
        return store.tx(false, c -> AddressBook.directory(c, Actor.current()));
    }

    long choose(Long districtId) throws SQLException {
        return store.tx(true, c -> {
            long user = Actor.current().id();
            if (Long.valueOf(0L).equals(districtId)) {
                AddressRepository.clearDefault(c, user);
                return 0L;
            }
            var district = AddressBook.district(c, districtId);
            AddressRepository.setDefault(c, user, district.id());
            return district.id();
        });
    }

    AddressBook.District addDistrict(String name) throws SQLException {
        return store.tx(true, c -> AddressBook.addDistrict(c, name, false));
    }

    void removeDistrict(long id) throws SQLException {
        Actor.requireAdmin();
        store.tx(true, c -> {
            if (AddressBook.district(c, id).builtin()) throw new ApiError(409, "内置区县不能删除");
            if (AddressRepository.hasCommunities(c, id)) throw new ApiError(409, "区县下还有小区，不能删除");
            AddressRepository.deleteDistrict(c, id);
            return null;
        });
    }

    AddressBook.Community addCommunity(Long districtId, String name) throws SQLException {
        return store.tx(true, c -> {
            var district = AddressBook.district(c, districtId);
            var location = AddressBook.addCommunity(c, district, name, false);
            return AddressBook.community(c, location.id(), null);
        });
    }

    /** 只有在地址管理中明确确认另一处同名小区时才允许跨区新增。 */
    AddressBook.Community addNamesake(long id, Long districtId, String name, Long version) throws SQLException {
        return store.tx(true, c -> {
            var other = AddressBook.community(c, id, version);
            var district = AddressBook.district(c, districtId);
            var location = AddressBook.addNamesake(c, other, district, name);
            AddressRepository.incrementHouseRevision(c);
            return AddressBook.community(c, location.id(), null);
        });
    }

    AddressBook.Community change(long id, Long districtId, String name, Long version) throws SQLException {
        Actor.requireAdmin();
        return store.tx(true, c -> {
            var previous = AddressBook.community(c, id, version);
            var district = AddressBook.district(c, districtId);
            AddressBook.change(c, store, previous, district, name);
            AddressRepository.incrementHouseRevision(c);
            return AddressBook.community(c, id, null);
        });
    }

    void removeCommunity(long id, Long version) throws SQLException {
        Actor.requireAdmin();
        store.tx(true, c -> {
            var row = AddressBook.community(c, id, version);
            if (row.count() != 0) throw new ApiError(409, "该小区仍有关联房源，不能删除");
            if (row.archived() != 0) throw new ApiError(409, "回收站仍有该小区的房源，不能删除");
            AddressRepository.deleteCommunity(c, id);
            AddressRepository.incrementHouseRevision(c);
            return null;
        });
    }
}
