package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.zpb.house.dao.entity.CommunityEntity;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface AddressMapper extends BaseMapper<CommunityEntity> {
    record AddressPair(String district, String community) {}

    record Seed(String districtKey, String communityKey, String name) {}

    record LocationRow(long id, String district, String community) {}

    record CommunityRow(
            long id, long districtId, String name, boolean builtin, long count, long archived, long version) {}

    boolean hasCommunityColumn();

    int addCommunityColumn();

    boolean hasSource(long checksum);

    List<AddressPair> importedAddresses();

    int addSeedCommunities(@Param("items") List<Seed> items);

    int markImported(@Param("items") List<Seed> items);

    int updateSource(long checksum);

    List<AddressPair> unlinkedAddresses(int limit);

    int linkHouses(@Param("source") AddressPair source, @Param("target") LocationRow target);

    Long defaultDistrict(long userId);

    int clearDefault(long userId);

    int setDefault(@Param("userId") long userId, @Param("districtId") long districtId);

    List<CommunityRow> communities(@Param("id") Long id, @Param("admin") boolean admin);

    LocationRow lookup(
            @Param("districtId") long districtId,
            @Param("key") String key,
            @Param("except") long except,
            @Param("qualified") boolean qualified);

    Long createCommunity(@Param("districtId") long districtId, @Param("name") String name, @Param("key") String key);

    int incrementHouseRevision();
}
