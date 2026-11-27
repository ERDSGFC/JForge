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
}
