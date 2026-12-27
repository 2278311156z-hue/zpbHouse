package io.zpb.house.controller;

import io.zpb.house.facade.AddressFacade;
import io.zpb.house.service.AddressService;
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
public final class AddressController {
    private final AddressFacade addresses;

    public AddressController(AddressFacade addresses) {
        this.addresses = addresses;
    }

    public record Entry(Long districtId, String name, Long version) {}

    public record Preference(long defaultDistrictId) {}

    @GetMapping
    public AddressService.Directory directory() throws SQLException {
        return addresses.directory();
    }

    @PutMapping("/default")
    public Preference choose(@RequestBody Entry input) throws SQLException {
        return new Preference(addresses.choose(input.districtId()));
    }

    @PostMapping("/districts")
    public AddressService.District addDistrict(@RequestBody Entry input) throws SQLException {
        return addresses.addDistrict(input.name());
    }

    @DeleteMapping("/districts/{id}")
    public void removeDistrict(@PathVariable long id) throws SQLException {
        addresses.removeDistrict(id);
    }

    @PostMapping("/communities")
    public AddressService.Community addCommunity(@RequestBody Entry input) throws SQLException {
        return addresses.addCommunity(input.districtId(), input.name());
    }

    @PostMapping("/communities/{id}/namesake")
    public AddressService.Community addNamesake(@PathVariable long id, @RequestBody Entry input) throws SQLException {
        return addresses.addNamesake(id, input.districtId(), input.name(), input.version());
    }

    @PutMapping("/communities/{id}")
    public AddressService.Community change(@PathVariable long id, @RequestBody Entry input) throws SQLException {
        return addresses.change(id, input.districtId(), input.name(), input.version());
    }

    @DeleteMapping("/communities/{id}")
    public void removeCommunity(@PathVariable long id, @RequestParam(required = false) Long version)
            throws SQLException {
        addresses.removeCommunity(id, version);
    }
}
