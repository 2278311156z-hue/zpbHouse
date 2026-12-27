package io.zpb.house.service;

import io.zpb.house.dao.AddressRepository;
import io.zpb.house.dao.entity.DistrictEntity;
import io.zpb.house.dao.mapper.AddressMapper.AddressPair;
import io.zpb.house.dao.mapper.AddressMapper.LocationRow;
import io.zpb.house.dao.mapper.AddressMapper.Seed;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.Location;
import io.zpb.house.model.SearchKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.zip.CRC32;
import org.springframework.core.io.ClassPathResource;

/** 字典与房源共用一个事务。房屋档案保留原来可独立读取的 JSON，检索索引关联稳定的小区 ID。 */
public final class AddressService {
    public record District(long id, String name, boolean builtin) {}

    public record Community(
            long id, long districtId, String name, boolean builtin, long count, long archived, long version) {}

    public record Directory(List<District> districts, List<Community> communities, long defaultDistrictId) {}

    private static final int LINK_BATCH_SIZE = 256;

    private AddressService() {}

    /** 在 HouseIndex 的升级事务中运行，任何一条失败都不留下半份字典。 */
    public static void install(Connection c) throws SQLException {
        AddressRepository.install(c);
        seed(c);
    }

    /** 文件变动时仅补充从未导入的名称，管理员删除、改名、调区都不会被下一次升级撤销。 */
    private static void seed(Connection c) throws SQLException {
        byte[] data;
        try {
            data = new ClassPathResource("xian.tsv").getContentAsByteArray();
        } catch (IOException ex) {
            throw new SQLException("读取西安小区清单失败", ex);
        }
        importSeed(c, data);
    }

    public static void importSeed(Connection c, byte[] data) throws SQLException {
        var hash = new CRC32();
        hash.update(data);
        if (AddressRepository.hasSource(c, hash.getValue())) return;
        var seen = new HashSet<>(AddressRepository.importedAddresses(c));
        var districts = new LinkedHashMap<String, String>();
        var additions = new LinkedHashMap<AddressPair, Seed>();
        for (var line : new String(data, StandardCharsets.UTF_8)
                .replaceFirst("^\uFEFF", "")
                .lines()
                .toList()) {
            if (line.isBlank()) continue;
            var fields = line.split("\t", -1);
            if (fields.length > 2) throw new SQLException("西安小区清单列数错误");
            String district = name(fields[0], false);
            String districtKey = SearchKey.normalize(district);
            districts.putIfAbsent(districtKey, district);
            if (fields.length == 1 || fields[1].isBlank()) continue;
            String community = name(fields[1], true);
            var key = new AddressPair(districtKey, SearchKey.normalize(community));
            if (!seen.contains(key)) additions.putIfAbsent(key, new Seed(districtKey, key.community(), community));
        }
        if (districts.isEmpty()) throw new SQLException("西安区县清单为空");
        AddressRepository.importSeed(c, districts, List.copyOf(additions.values()), hash.getValue());
    }

    /** 按未关联的名称分批回填，含回收站。不重写原档、版本、创建人或历史记录。 */
    public static void linkExisting(Connection c) throws SQLException {
        List<AddressPair> pairs;
        do {
            pairs = AddressRepository.unlinkedAddresses(c, LINK_BATCH_SIZE);
            for (var pair : pairs) {
                // 旧库的同名房源不能跨区合并。仅为既有档案按原区县补齐关联。
                var district = addDistrict(c, pair.district(), true);
                String value = name(pair.community(), true);
                String key = SearchKey.normalize(value);
                var location = lookup(c, district, key, 0, false);
                if (location == null || !location.district().equals(district.name())) {
                    location = insertCommunity(c, district, value, key);
                }
                AddressRepository.linkHouses(
                        c, pair, new LocationRow(location.id(), location.district(), location.community()));
            }
        } while (pairs.size() == LINK_BATCH_SIZE);
    }

    private static String name(String raw, boolean community) {
        String label = community ? "小区名称" : "区县名称";
        String value = HouseForm.field(raw, label, community ? 160 : 100, true);
        if (SearchKey.normalize(value).isEmpty()) throw new ApiError(400, "请填写" + label);
        return value;
    }

    public static Directory directory(Connection c, Actor actor) throws SQLException {
        var districts = AddressRepository.districts(c).stream()
                .map(AddressService::asDistrict)
                .toList();
        long current = AddressRepository.defaultDistrict(c, actor.id());
        return new Directory(districts, communities(c, null, actor.admin()), current);
    }

    /** 保存用户的默认区县并返回其 ID。传 0 清除偏好，其他无效 ID 按原协议拒绝。 */
    public static long chooseDefault(Connection c, long userId, Long districtId) throws SQLException {
        if (Long.valueOf(0L).equals(districtId)) {
            AddressRepository.clearDefault(c, userId);
            return 0L;
        }
        var selected = district(c, districtId);
        AddressRepository.setDefault(c, userId, selected.id());
        return selected.id();
    }

    private static District asDistrict(DistrictEntity entity) {
        return new District(entity.getId(), entity.getName(), entity.getBuiltin());
    }

    public static District district(Connection c, Long id) throws SQLException {
        var row = AddressRepository.districtById(c, id);
        if (row == null) throw new ApiError(400, "请选择有效的区县");
        return asDistrict(row);
    }

    public static District addDistrict(Connection c, String raw, boolean reuse) throws SQLException {
        String value = name(raw, false);
        String key = SearchKey.normalize(value);
        var row = AddressRepository.districtByKey(c, key);
        if (row != null) {
            if (!reuse) throw new ApiError(409, "该区县已存在，请直接选择");
            return asDistrict(row);
        }
        return new District(AddressRepository.createDistrict(c, value, key), value, false);
    }

    /** 只允许删除没有下属小区的自建区县，否则返回冲突。 */
    public static void removeDistrict(Connection c, long id) throws SQLException {
        if (district(c, id).builtin()) {
            throw new ApiError(409, "内置区县不能删除");
        }
        if (AddressRepository.hasCommunities(c, id)) {
            throw new ApiError(409, "区县下还有小区，不能删除");
        }
        AddressRepository.deleteDistrict(c, id);
    }

    private static List<Community> communities(Connection c, Long id, boolean admin) throws SQLException {
        return AddressRepository.communities(c, id, admin).stream()
                .map(row -> new Community(
                        row.id(),
                        row.districtId(),
                        row.name(),
                        row.builtin(),
                        row.count(),
                        row.archived(),
                        row.version()))
                .toList();
    }

    public static Community community(Connection c, long id, Long version) throws SQLException {
        var list = communities(c, id, true);
        if (list.isEmpty()) throw new ApiError(404, "小区已不存在，请刷新后重试");
        var value = list.getFirst();
        if (version != null && version != value.version()) throw new ApiError(409, "小区资料已修改，请刷新后重试");
        return value;
    }

    /** 房源只可复用本区记录。优先匹配原名，再识别用户从界面复制的“小区-区县”。 */
    private static Location lookup(Connection c, District district, String key, long except, boolean acceptLabel)
            throws SQLException {
        boolean qualified = acceptLabel && key.contains("-");
        var row = AddressRepository.lookup(c, district.id(), key, except, qualified);
        return row == null ? null : new Location(row.id(), row.district(), row.community());
    }

    private static Location existing(Connection c, District district, String key, long except, boolean reuse)
            throws SQLException {
        var found = lookup(c, district, key, except, true);
        if (found == null) return null;
        if (!found.district().equals(district.name())) {
            throw new ApiError(409, "“" + found.community() + "”已属于" + found.district() + "，请核对区县，不能跨区重复创建");
        }
        if (!reuse) throw new ApiError(409, "该区县下已存在同名小区，请直接选择");
        return found;
    }

    public static Location addCommunity(Connection c, District district, String raw, boolean reuse)
            throws SQLException {
        String value = name(raw, true);
        String key = SearchKey.normalize(value);
        var location = existing(c, district, key, 0, reuse);
        if (location != null) return location;
        return insertCommunity(c, district, value, key);
    }

    public static Location addNamesake(Connection c, Community other, District district, String raw)
            throws SQLException {
        String key = SearchKey.normalize(name(raw, true));
        if (!key.equals(SearchKey.normalize(other.name()))) throw new ApiError(409, "小区名称已变化，请重新选择");
        var match = lookup(c, district, key, 0, false);
        if (match == null || match.district().equals(district.name())) {
            throw new ApiError(409, "该区县下已存在同名小区，请直接选择");
        }
        // 两个显示名都不能与已有的原名冲突，包括名称中本身含有连字符的旧记录。
        for (String area : new String[] {
            district.name(), AddressService.district(c, other.districtId()).name()
        }) {
            if (lookup(c, district, key + "-" + SearchKey.normalize(area), 0, false) != null) {
                throw new ApiError(409, "带区县后缀的小区名称已存在，请直接选择");
            }
        }
        var location = insertCommunity(c, district, other.name(), key);
        // 新增同名小区后，原小区关联房源的显示名也会带上区县。
        AddressRepository.incrementHouseRevision(c);
        return location;
    }

    private static Location insertCommunity(Connection c, District district, String value, String key)
            throws SQLException {
        long id = AddressRepository.createCommunity(c, district.id(), value, key);
        return new Location(id, district.name(), value);
    }

    public static Location resolve(Connection c, String district, String community) throws SQLException {
        return addCommunity(c, addDistrict(c, district, true), community, true);
    }

    public static void change(Connection c, HouseService store, Community old, District district, String raw)
            throws SQLException {
        String value = name(raw, true);
        if (district.id() != old.districtId() || !value.equals(old.name())) {
            String key = SearchKey.normalize(value);
            existing(c, district, key, old.id(), false);
            AddressRepository.changeCommunity(c, old.id(), district.id(), value, key);
            store.relocate(c, new Location(old.id(), district.name(), value));
        }
        // 兼容原有刷新协议，即使提交相同内容也推进房源列表版本。
        AddressRepository.incrementHouseRevision(c);
    }

    /** 删除前复核可选版本，仍有关联房源（含回收站）时拒绝删除。 */
    public static void removeCommunity(Connection c, long id, Long version) throws SQLException {
        var row = community(c, id, version);
        if (row.count() != 0) {
            throw new ApiError(409, "该小区仍有关联房源，不能删除");
        }
        if (row.archived() != 0) {
            throw new ApiError(409, "回收站仍有该小区的房源，不能删除");
        }
        AddressRepository.deleteCommunity(c, id);
        AddressRepository.incrementHouseRevision(c);
    }
}
