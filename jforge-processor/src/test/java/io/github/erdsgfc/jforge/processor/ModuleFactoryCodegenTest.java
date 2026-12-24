package io.github.erdsgfc.jforge.processor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 仓库模块工厂（{@code RepositoryModule} 生成类）的命名与内容验证。 */
class ModuleFactoryCodegenTest {

    private static final String ENTITY_AND_DAO = """
            package test.sub;
            import io.github.erdsgfc.jforge.annotation.*;
            import io.github.erdsgfc.jforge.core.BaseRepository;
            @Table(name = "users") interface User {
                @Id Long id(); User id(Long v);
                String name(); User name(String v);
            }
            %s
            @Dao public interface UserRepository extends BaseRepository<User, Long> {
            }
            """;

    @Test
    void derivesModuleFactoryFromCommonRootPackageWithoutFixedPlaceholder() throws Exception {
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.sub.UserRepository", ENTITY_AND_DAO.formatted(""), new JForgeProcessor());
        assertTrue(result.success, () -> result.diagnostics.toString());

        assertFalse(result.generatedSources.containsKey("io.github.erdsgfc.jforge.core.generated.Repositories"),
                "fixed-package Repositories must no longer be generated");
        String factory = result.generatedSources.get("test.sub.JForgeRepositories");
        assertNotNull(factory, () -> result.generatedSources.keySet().toString());
        assertTrue(factory.contains("implements RepositoryModule"), factory);
        assertTrue(factory.contains("private static final Set<Class<?>> REPOSITORY_TYPES = Set.<Class<?>>of(\n"),
                factory);
        assertTrue(factory.contains("UserRepository.class\n"), factory);
        assertTrue(factory.contains(");\n"), factory);
        assertTrue(factory.contains("return REPOSITORY_TYPES;"), factory);
        assertTrue(factory.contains("if (type == UserRepository.class)"), factory);
        assertTrue(factory.contains("return new UserRepository_Impl(dataSource, transactionManager);"), factory);
        assertTrue(factory.contains("throw new IllegalArgumentException(\"No generated repository for type: \" + type.getName())"),
                factory);
    }

    @Test
    void usesExplicitRepositoriesClassOverride() throws Exception {
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.sub.UserRepository",
                ENTITY_AND_DAO.formatted("@JForgeConfig(repositoriesClass = \"com.acme.OrderRepositories\")"),
                new JForgeProcessor());
        assertTrue(result.success, () -> result.diagnostics.toString());

        String factory = result.generatedSources.get("com.acme.OrderRepositories");
        assertNotNull(factory, () -> result.generatedSources.keySet().toString());
        assertTrue(factory.contains("package com.acme;"), factory);
        assertTrue(factory.contains("public final class OrderRepositories implements RepositoryModule"), factory);
        assertFalse(result.generatedSources.containsKey("test.sub.JForgeRepositories"),
                "derived factory must not be generated when repositoriesClass is set");
    }

    @Test
    void rejectsNonQualifiedRepositoriesClass() throws Exception {
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.sub.UserRepository",
                ENTITY_AND_DAO.formatted("@JForgeConfig(repositoriesClass = \"BadName\")"),
                new JForgeProcessor());
        assertFalse(result.success, "repositoriesClass without package must fail compilation");
        assertTrue(result.diagnostics.stream().anyMatch(d ->
                        d.getMessage(null).contains("must be a valid fully qualified Java class name")),
                () -> result.diagnostics.toString());
    }
}
