package io.zpb.house.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.zpb.house.dao.entity.UserEntity;
import io.zpb.house.dao.mapper.UserMapper;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapperTransactionTest {
    private static boolean exists(Connection c) throws SQLException {
        return Mappers.call(
                c,
                UserMapper.class,
                mapper ->
                        mapper.exists(Wrappers.lambdaQuery(UserEntity.class).eq(UserEntity::getPhone, "13900000001")));
    }

    @Test
    void xmlWriteAndLambdaReadShareTheOuterTransaction(@TempDir Path dir) throws Exception {
        var db = new Db(dir.toString());
        var abort = new SQLException("模拟后续步骤失败");
        try (var writer = db.open();
                var observer = db.open()) {
            var failure = assertThrows(
                    SQLException.class,
                    () -> HouseTransactions.transaction(writer, true, connection -> {
                        Long id = Mappers.call(
                                connection,
                                UserMapper.class,
                                mapper -> mapper.createAccount("测试", "13900000001", "test-only", true, 1L, true));
                        assertEquals(1L, id);
                        assertTrue(exists(connection));
                        assertFalse(exists(observer));
                        throw abort;
                    }));
            assertSame(abort, failure);
            assertFalse(writer.isClosed());
            assertFalse(exists(writer));
            assertFalse(exists(observer));
        }
    }
}
