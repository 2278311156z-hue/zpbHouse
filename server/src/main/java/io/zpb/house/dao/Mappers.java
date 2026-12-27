package io.zpb.house.dao;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import io.zpb.house.dao.mapper.AddressMapper;
import io.zpb.house.dao.mapper.BackupMapper;
import io.zpb.house.dao.mapper.DistrictMapper;
import io.zpb.house.dao.mapper.HouseHistoryMapper;
import io.zpb.house.dao.mapper.HouseMapper;
import io.zpb.house.dao.mapper.HousePageMapper;
import io.zpb.house.dao.mapper.HousePhotoMapper;
import io.zpb.house.dao.mapper.LeaseMapper;
import io.zpb.house.dao.mapper.LeasePageMapper;
import io.zpb.house.dao.mapper.LeasePaymentMapper;
import io.zpb.house.dao.mapper.LeaseRenewalMapper;
import io.zpb.house.dao.mapper.UserMapper;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import java.util.function.Function;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.logging.nologging.NoLoggingImpl;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.managed.ManagedTransactionFactory;

/** MyBatis-Plus 只借用调用方的连接。SQLite 的写锁、保存点及提交回滚由外层事务统一管理。 */
final class Mappers {
    private static final SqlSessionFactory FACTORY = buildFactory();

    private Mappers() {}

    public static <M, T> T call(Connection connection, Class<M> type, Function<M, T> work) throws SQLException {
        try (var session = FACTORY.openSession(connection)) {
            return work.apply(session.getMapper(type));
        } catch (PersistenceException failure) {
            // 保留 SQLite 错误码，原有的唯一约束冲突等仍由业务层处理。
            for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql) throw sql;
            }
            throw failure;
        }
    }

    private static SqlSessionFactory buildFactory() {
        var properties = new Properties();
        properties.setProperty("closeConnection", "false");
        var transactions = new ManagedTransactionFactory();
        transactions.setProperties(properties);
        var configuration = new MybatisConfiguration(new Environment("house", transactions, new UnpooledDataSource()));
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);
        configuration.setCacheEnabled(false);
        // 调试级别也不记录含房东电话、租客资料和账号摘要的绑定参数。
        configuration.setLogImpl(NoLoggingImpl.class);
        GlobalConfigUtils.setGlobalConfig(
                configuration, GlobalConfigUtils.defaults().setBanner(false));
        for (var type : java.util.List.of(
                HouseMapper.class,
                HousePageMapper.class,
                BackupMapper.class,
                AddressMapper.class,
                DistrictMapper.class,
                UserMapper.class,
                LeaseMapper.class,
                LeasePageMapper.class,
                LeasePaymentMapper.class,
                HousePhotoMapper.class,
                HouseHistoryMapper.class,
                LeaseRenewalMapper.class)) {
            register(configuration, type);
        }
        return new MybatisSqlSessionFactoryBuilder().build(configuration);
    }

    private static void register(MybatisConfiguration configuration, Class<?> type) {
        var resource = "/mapper/" + type.getSimpleName() + ".xml";
        try (var input = Mappers.class.getResourceAsStream(resource)) {
            if (input != null) {
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
            if (!configuration.hasMapper(type)) configuration.addMapper(type);
        } catch (IOException error) {
            throw new IllegalStateException("加载数据映射失败 " + resource, error);
        }
    }
}
