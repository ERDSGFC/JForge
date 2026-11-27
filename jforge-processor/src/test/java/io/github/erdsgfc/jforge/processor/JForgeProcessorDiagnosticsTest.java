package io.github.erdsgfc.jforge.processor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link JForgeProcessor} 编译期诊断信息验证。 */
class JForgeProcessorDiagnosticsTest {

    /** 没有直接继承 BaseRepository 时，提示直接父接口并要求直接声明泛型。 */
    @Test
    void reportsMissingDirectBaseRepositoryWithActionableMessage() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.Dao;
                @Dao interface UserRepository {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.UserRepository", source, new JForgeProcessor());

        assertTrue(!result.success, "missing direct BaseRepository must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("must directly extend"), diagnostics);
        assertTrue(diagnostics.contains("BaseRepository<Entity, ID>"), diagnostics);
        assertTrue(diagnostics.contains("Current direct superinterfaces: none"), diagnostics);
        assertTrue(diagnostics.contains("For example:"), diagnostics);
    }

    /** 通过中间接口间接继承时，明确指出当前直接父接口和不支持的继承方式。 */
    @Test
    void reportsIndirectBaseRepositoryInheritance() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "users") interface User {
                    @Id Long id(); User id(Long v);
                }
                interface UserRepositorySupport extends BaseRepository<User, Long> { }
                @Dao interface UserRepository extends UserRepositorySupport { }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.UserRepository", source, new JForgeProcessor());

        assertTrue(!result.success, "indirect BaseRepository inheritance must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("indirect inheritance through another interface is not supported"),
                diagnostics);
        assertTrue(diagnostics.contains("Current direct superinterfaces: [test.UserRepositorySupport]"),
                diagnostics);
    }

    /** 直接继承原始 BaseRepository 时，单独报告泛型数量错误。 */
    @Test
    void reportsWrongBaseRepositoryTypeArgumentCount() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.Dao;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Dao interface UserRepository extends BaseRepository {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.UserRepository", source, new JForgeProcessor());

        assertTrue(!result.success, "raw BaseRepository must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("with 0 type argument(s); expected exactly two"),
                diagnostics);
        assertTrue(diagnostics.contains("BaseRepository<Entity, ID>"), diagnostics);
    }

    /** 泛型 @Dao 的 Entity 无法解析为实体时，提示实际类型和正确写法。 */
    @Test
    void reportsGenericDaoEntityWithActionableMessage() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.Dao;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Dao interface UserRepository<T> extends BaseRepository<T, Long> {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.UserRepository", source, new JForgeProcessor());

        assertTrue(!result.success, "generic @Dao entity type must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("resolves the Entity type to T"), diagnostics);
        assertTrue(diagnostics.contains("must resolve to a concrete interface"), diagnostics);
        assertTrue(diagnostics.contains("@Table is optional"), diagnostics);
        assertTrue(diagnostics.contains("generic @Dao interfaces are not supported"), diagnostics);
        assertTrue(diagnostics.contains("For example:"), diagnostics);
    }

    /** Entity 必须是接口，但没有 @Table 时仍应使用配置的表名策略正常生成。 */
    @Test
    void acceptsEntityInterfaceWithoutTableAnnotationAndRejectsEntityClass() throws Exception {
        String valid = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                interface User {
                    @Id Long id();
                }
                @Dao public interface UserRepository extends BaseRepository<User, Long> {
                }
                """;
        CompilationHelper.CompilationResult validResult = CompilationHelper.compile(
                "test.UserRepository", valid, new JForgeProcessor());
        assertTrue(validResult.success, () -> validResult.diagnostics.toString());

        String invalid = valid
                .replace("interface User {", "class User {");
        CompilationHelper.CompilationResult invalidResult = CompilationHelper.compile(
                "test.UserRepository", invalid, new JForgeProcessor());
        assertTrue(!invalidResult.success, "entity class must fail compilation");
        String diagnostics = invalidResult.diagnostics.toString();
        assertTrue(diagnostics.contains("Entity type test.User must be an interface"), diagnostics);
        assertTrue(diagnostics.contains("@Table is optional"), diagnostics);
    }

    /** 泛型 ID 应先报告“必须具体类型”，而不是误导性的类型不匹配。 */
    @Test
    void reportsGenericDaoIdTypeBeforeMismatch() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "users") interface User {
                    @Id Long id(); User id(Long v);
                }
                @Dao interface UserRepository<T> extends BaseRepository<User, T> {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.UserRepository", source, new JForgeProcessor());

        assertTrue(!result.success, "generic @Dao ID type must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("resolves the ID type to T"), diagnostics);
        assertTrue(diagnostics.contains("must resolve to a concrete class type"), diagnostics);
        assertTrue(diagnostics.contains("generic @Dao interfaces are not supported"), diagnostics);
        assertTrue(!diagnostics.contains("does not match entity @Id getter type"), diagnostics);
    }

    /** ID 类型不匹配时，同时显示 DAO 声明类型、实体 getter 和修复约束。 */
    @Test
    void reportsIdMismatchWithEntityGetterAndFixHint() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "users") interface User {
                    @Id Long id(); User id(Long v);
                }
                @Dao interface UserRepository extends BaseRepository<User, String> {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.UserRepository", source, new JForgeProcessor());

        assertTrue(!result.success, "ID type mismatch must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("declares BaseRepository ID type java.lang.String"), diagnostics);
        assertTrue(diagnostics.contains("entity test.User @Id getter id() returns java.lang.Long"),
                diagnostics);
        assertTrue(diagnostics.contains("BaseRepository requires the boxed form"), diagnostics);
    }
}
