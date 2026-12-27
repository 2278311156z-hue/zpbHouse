package io.zpb.house.model.vo;

import java.util.List;

public final class AddressViews {
    private AddressViews() {}

    public record Preference(long defaultDistrictId) {}

    public record District(long id, String name, boolean builtin) {}

    public record Community(
            long id, long districtId, String name, boolean builtin, long count, long archived, long version) {}

    public record Directory(List<District> districts, List<Community> communities, long defaultDistrictId) {}
}
