package io.zpb.house.dao.mapper;

import java.util.List;

public interface BackupMapper {
    boolean hasAdmin();

    int requiredTables();

    List<String> photoKeys();
}
