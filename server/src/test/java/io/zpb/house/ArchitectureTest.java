package io.zpb.house;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 只检查生产代码，集成测试可以用原生 SQL 构造旧版数据库和异常数据。 */
class ArchitectureTest {
    private static final Path SOURCE = Path.of("src/main/java/io/zpb/house");
    private static final Set<String> BOOTSTRAP = Set.of("Application.java");
    private static final Map<String, Set<String>> FORBIDDEN = Map.of(
            "controller", Set.of("dao"),
            "facade", Set.of("controller", "dao"),
            "service", Set.of("controller", "facade"),
            "dao", Set.of("controller", "facade", "service"),
            "model", Set.of("controller", "facade", "service", "dao"));
    private static final Pattern BUSINESS_SQL = Pattern.compile(
            "(?i)\\b(select\\s+[^\";]+?\\s+from\\s+|insert\\s+(or\\s+\\w+\\s+)?into\\s+|update\\s+\\w+\\s+set\\s+|delete\\s+from\\s+|create\\s+(table|index|trigger)\\s+)");

    @Test
    void layersKeepTheirDependencyDirection() throws IOException {
        try (var sources = Files.walk(SOURCE)) {
            for (var file :
                    sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                var relative = SOURCE.relativize(file);
                String layer = relative.getName(0).toString();
                String code = Files.readString(file);
                if (relative.getNameCount() == 1) assertTrue(BOOTSTRAP.contains(layer), file.toString());
                if (code.contains("@RestController")) assertTrue(layer.equals("controller"), file.toString());
                if (layer.equals("model") && relative.getNameCount() > 2) {
                    String kind = relative.getName(1).toString();
                    if (kind.equals("dto")) assertFalse(code.contains("io.zpb.house.model.vo."), file.toString());
                    if (kind.equals("vo")) assertFalse(code.contains("io.zpb.house.model.dto."), file.toString());
                }
                for (String forbidden : FORBIDDEN.getOrDefault(layer, Set.of())) {
                    assertFalse(code.contains("io.zpb.house." + forbidden + "."), file + " 不能依赖 " + forbidden);
                }
                if (!layer.equals("dao")) {
                    assertFalse(
                            code.contains("io.zpb.house.dao.Mappers") || code.contains("io.zpb.house.dao.mapper."),
                            file + " 请通过仓储访问 Mapper");
                    assertFalse(
                            code.contains(".createStatement(") || code.contains(".prepareStatement("), file.toString());
                }
                assertFalse(BUSINESS_SQL.matcher(code).find(), file + " 中的业务 SQL 应迁移到 Mapper XML");
            }
        }
    }

    @Test
    void mapperParametersAreBound() throws IOException {
        try (var files = Files.walk(Path.of("src/main/resources/mapper"))) {
            for (var file :
                    files.filter(path -> path.toString().endsWith(".xml")).toList()) {
                assertFalse(Files.readString(file).contains("$" + "{"), file + " 请使用绑定参数或 choose 白名单");
            }
        }
    }
}
