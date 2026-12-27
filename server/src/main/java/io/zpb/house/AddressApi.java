package io.zpb.house;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;

import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.HouseStore.update;

@RestController
@RequestMapping("/api/addresses")
record AddressApi(HouseStore store) {
    record Entry(Long districtId, String name, Long version) {}
    record Preference(long defaultDistrictId) {}

    @GetMapping
    AddressBook.Directory directory() throws SQLException {
        return store.tx(false, c -> AddressBook.directory(c, Actor.current()));
    }

    @PutMapping("/default")
    Preference choose(@RequestBody Entry input) throws SQLException {
        return store.tx(true, c -> {
            long user = Actor.current().id();
            if (Long.valueOf(0L).equals(input.districtId())) {
                update(c, "DELETE FROM address_default WHERE user_id=?", user);
                return new Preference(0);
            }
            var district = AddressBook.district(c, input.districtId());
            update(c, """
                    INSERT INTO address_default(user_id,district_id) VALUES(?,?)
                    ON CONFLICT(user_id) DO UPDATE SET district_id=excluded.district_id
                    """, user, district.id());
            return new Preference(district.id());
        });
    }

    @PostMapping("/districts")
    AddressBook.District addDistrict(@RequestBody Entry input) throws SQLException {
        return store.tx(true, c -> AddressBook.addDistrict(c, input.name(), false));
    }

    @DeleteMapping("/districts/{id}")
    void removeDistrict(@PathVariable long id) throws SQLException {
        Actor.requireAdmin();
        store.tx(true, c -> {
            if (AddressBook.district(c, id).builtin()) throw new ApiError(409, "内置区县不能删除");
            try (var q = sql(c, "SELECT 1 FROM address_community WHERE district_id=? LIMIT 1", id);
                 var r = q.executeQuery()) {
                if (r.next()) throw new ApiError(409, "区县下还有小区，不能删除");
            }
            update(c, "DELETE FROM address_district WHERE id=?", id);
            return null;
        });
    }

    @PostMapping("/communities")
    AddressBook.Community addCommunity(@RequestBody Entry input) throws SQLException {
        return store.tx(true, c -> {
            var district = AddressBook.district(c, input.districtId());
            var location = AddressBook.addCommunity(c, district, input.name(), false);
            return AddressBook.community(c, location.id(), null);
        });
    }

    /** 只有在地址管理中明确确认另一处同名小区时才允许跨区新增。 */
    @PostMapping("/communities/{id}/namesake")
    AddressBook.Community addNamesake(@PathVariable long id, @RequestBody Entry input) throws SQLException {
        return store.tx(true, c -> {
            var other = AddressBook.community(c, id, input.version());
            var district = AddressBook.district(c, input.districtId());
            var location = AddressBook.addNamesake(c, other, district, input.name());
            update(c, "UPDATE house_revision SET value=value+1 WHERE id=1");
            return AddressBook.community(c, location.id(), null);
        });
    }

    @PutMapping("/communities/{id}")
    AddressBook.Community change(@PathVariable long id, @RequestBody Entry input) throws SQLException {
        Actor.requireAdmin();
        return store.tx(true, c -> {
            var previous = AddressBook.community(c, id, input.version());
            var district = AddressBook.district(c, input.districtId());
            AddressBook.change(c, store, previous, district, input.name());
            // 即使该条目没有房源，另一区的同名房源也可能需要去掉区县后缀。
            update(c, "UPDATE house_revision SET value=value+1 WHERE id=1");
            return AddressBook.community(c, id, null);
        });
    }

    @DeleteMapping("/communities/{id}")
    void removeCommunity(@PathVariable long id, @RequestParam(required = false) Long version) throws SQLException {
        Actor.requireAdmin();
        store.tx(true, c -> {
            var row = AddressBook.community(c, id, version);
            if (row.count() != 0) throw new ApiError(409, "该小区仍有关联房源，不能删除");
            if (row.archived() != 0) throw new ApiError(409, "回收站仍有该小区的房源，不能删除");
            update(c, "DELETE FROM address_community WHERE id=?", id);
            update(c, "UPDATE house_revision SET value=value+1 WHERE id=1");
            return null;
        });
    }
}
