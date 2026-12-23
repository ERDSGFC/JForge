package io.github.erdsgfc.jforge.infer;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.erdsgfc.jforge.core.JForge;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import io.github.erdsgfc.jforge.JForgeRepositories;

/**
 * 验证无 {@code @Table} 实体的表名推断:类名 {@code InferredTableEntity} →
 * 表名 {@code inferred_table_entity},CRUD 全链路使用推断表名。
 */
class InferredTableTest {

    private HikariDataSource ds;
    private InferredTableRepository repo;

    @BeforeEach
    void setUp() throws SQLException {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:orm_infer;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        ds = new HikariDataSource(config);
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS inferred_table_entity");
            st.execute("CREATE TABLE inferred_table_entity (" +
                    "id BIGSERIAL PRIMARY KEY," +
                    "name VARCHAR(100))");
        }
        repo = new JForge(ds, new JForgeRepositories()).repository(InferredTableRepository.class);
    }

    @AfterEach
    void tearDown() {
        ds.close();
    }

    @Test
    void crudWorksOnInferredTableName() {
        InferredTableEntity saved = repo.save(repo.createEntity().name("inferred").id(null));

        assertNotNull(saved.id(), "generated id must be written back");
        assertEquals(1, repo.count(), "insert/find must hit the inferred table name");
        assertEquals("inferred", repo.findById(saved.id()).name());

        repo.deleteById(saved.id());
        assertEquals(0, repo.count());
    }

    /** {@code tableNaming = NONE}：无 @Table 时表名 = 实体简单名原样（非 snake_case）。 */
    @Test
    void tableNamingNoneKeepsEntityNameAsIs() throws SQLException {
        ExactNameRepository exactRepo = new JForge(ds, new JForgeRepositories()).repository(ExactNameRepository.class);
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            // 原样表名含大写——生成 SQL 会包裹为 "ExactNameEntity" 精确匹配，
            // 因此 DDL 也必须加引号，否则 H2/PG 折叠为小写导致表不存在。
            st.execute("DROP TABLE IF EXISTS \"ExactNameEntity\"");
            st.execute("CREATE TABLE \"ExactNameEntity\" (id BIGSERIAL PRIMARY KEY, name VARCHAR(100))");
        }

        ExactNameEntity saved = exactRepo.save(exactRepo.createEntity().name("exact").id(null));

        assertNotNull(saved.id());
        assertEquals(1, exactRepo.count(), "must hit the as-is table name ExactNameEntity");
        assertEquals("exact", exactRepo.findById(saved.id()).name());
    }
}
