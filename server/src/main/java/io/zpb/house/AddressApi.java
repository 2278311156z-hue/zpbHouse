package io.zpb.house;

import java.sql.SQLException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/addresses")
final class AddressApi {
    private final AddressService addresses;

    AddressApi(HouseStore store) {
        addresses = new AddressService(store);
    }

    record Entry(Long districtId, String name, Long version) {}

    record Preference(long defaultDistrictId) {}

    @GetMapping
    AddressBook.Directory directory() throws SQLException {
        return addresses.directory();
    }

    @PutMapping("/default")
    Preference choose(@RequestBody Entry input) throws SQLException {
        return new Preference(addresses.choose(input.districtId()));
    }

    @PostMapping("/districts")
    AddressBook.District addDistrict(@RequestBody Entry input) throws SQLException {
        return addresses.addDistrict(input.name());
    }

    @DeleteMapping("/districts/{id}")
    void removeDistrict(@PathVariable long id) throws SQLException {
        addresses.removeDistrict(id);
    }

    @PostMapping("/communities")
    AddressBook.Community addCommunity(@RequestBody Entry input) throws SQLException {
        return addresses.addCommunity(input.districtId(), input.name());
    }

    @PostMapping("/communities/{id}/namesake")
    AddressBook.Community addNamesake(@PathVariable long id, @RequestBody Entry input) throws SQLException {
        return addresses.addNamesake(id, input.districtId(), input.name(), input.version());
    }

    @PutMapping("/communities/{id}")
    AddressBook.Community change(@PathVariable long id, @RequestBody Entry input) throws SQLException {
        return addresses.change(id, input.districtId(), input.name(), input.version());
    }

    @DeleteMapping("/communities/{id}")
    void removeCommunity(@PathVariable long id, @RequestParam(required = false) Long version) throws SQLException {
        addresses.removeCommunity(id, version);
    }
}
