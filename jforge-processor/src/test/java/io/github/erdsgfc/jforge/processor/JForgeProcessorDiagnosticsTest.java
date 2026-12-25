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

    private static final String ENTITY_HEADER = """
            package test;
            import io.github.erdsgfc.jforge.annotation.*;
            import io.github.erdsgfc.jforge.core.BaseRepository;
            @Table(name = "books") interface Book {
                @Id Long id();
                String title();
                %s
            }
            @Dao interface BookRepository extends BaseRepository<Book, Long> {
            }
            """;

    /** 非 builder setter 的 void 方法：指出返回类型问题并给出正确的 getter/setter 写法。 */
    @Test
    void reportsUnsupportedVoidMethodWithReturnTypeAndFixHint() throws Exception {
        CompilationHelper.CompilationResult result = CompilationHelper.compile("test.BookRepository",
                ENTITY_HEADER.formatted("void setTitle(String v);"), new JForgeProcessor());
        assertTrue(!result.success, "void setter must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("Unsupported method 'setTitle(String)' on entity interface test.Book"),
                diagnostics);
        assertTrue(diagnostics.contains("its return type is void, but a builder setter must return the entity "
                + "interface test.Book (or one of its super-interfaces)"), diagnostics);
        assertTrue(diagnostics.contains("For example: 'String title();' and 'Book title(String title);'"),
                diagnostics);
    }

    /** 多参数方法：指出参数个数不符合单参数 builder setter 约束。 */
    @Test
    void reportsUnsupportedMultiParameterMethod() throws Exception {
        CompilationHelper.CompilationResult result = CompilationHelper.compile("test.BookRepository",
                ENTITY_HEADER.formatted("Book rename(String a, String b);"), new JForgeProcessor());
        assertTrue(!result.success, "multi-parameter method must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("Unsupported method 'rename(String, String)'"), diagnostics);
        assertTrue(diagnostics.contains("it takes 2 parameters, but a builder setter must take exactly one parameter"),
                diagnostics);
    }

    /** 返回非实体接口的方法：指出返回类型无法保持链式调用类型。 */
    @Test
    void reportsUnsupportedMethodReturningUnrelatedInterface() throws Exception {
        CompilationHelper.CompilationResult result = CompilationHelper.compile("test.BookRepository",
                ENTITY_HEADER.formatted("CharSequence title(String v);"), new JForgeProcessor());
        assertTrue(!result.success, "method returning unrelated interface must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("Unsupported method 'title(String)'"), diagnostics);
        assertTrue(diagnostics.contains("its return type java.lang.CharSequence is not the entity interface test.Book "
                + "or one of its super-interfaces, so chained calls would lose the entity type"), diagnostics);
    }

    /** 纯只读列（WritePolicy.NONE）声明 builder setter：报错并指出 setter、列名与两种修复方式。 */
    @Test
    void rejectsBuilderSetterForReadOnlyColumnWithActionableMessage() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "books") interface Book {
                    @Id Long id();
                    Book id(Long id);
                    String title();
                    Book title(String title);
                    @Column(name = "created_at", write = WritePolicy.NONE)
                    java.time.LocalDateTime createdAt();
                    Book createdAt(java.time.LocalDateTime createdAt);
                }
                @Dao interface BookRepository extends BaseRepository<Book, Long> {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.BookRepository", source, new JForgeProcessor());
        assertTrue(!result.success, "setter for read-only column must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("Builder setter 'createdAt(LocalDateTime)' on entity interface test.Book"),
                diagnostics);
        assertTrue(diagnostics.contains("targets read-only column 'created_at'"), diagnostics);
        assertTrue(diagnostics.contains("@Column(write = WritePolicy.NONE)"), diagnostics);
        assertTrue(diagnostics.contains("values supplied through the setter would be silently ignored"), diagnostics);
        assertTrue(diagnostics.contains("Remove the builder setter for the read-only column"), diagnostics);
        assertTrue(diagnostics.contains("change @Column(write = ...) on 'createdAt()' to BOTH, INSERT_ONLY or UPDATE_ONLY"),
                diagnostics);
    }

    /** INSERT_ONLY / UPDATE_ONLY 列仍参与一边写入，声明 builder setter 是合法的，不应报错。 */
    @Test
    void acceptsBuilderSetterForInsertOnlyAndUpdateOnlyColumns() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "books") interface Book {
                    @Id Long id();
                    Book id(Long id);
                    String title();
                    Book title(String title);
                    @Column(name = "created_at", write = WritePolicy.INSERT_ONLY)
                    java.time.LocalDateTime createdAt();
                    Book createdAt(java.time.LocalDateTime createdAt);
                    @Column(name = "updated_at", write = WritePolicy.UPDATE_ONLY)
                    java.time.LocalDateTime updatedAt();
                    Book updatedAt(java.time.LocalDateTime updatedAt);
                }
                @Dao interface BookRepository extends BaseRepository<Book, Long> {
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.BookRepository", source, new JForgeProcessor());
        assertTrue(result.success, () -> result.diagnostics.toString());
    }

    /** 非抽象方法（default）标注 SQL 注解：指明方法种类、注解名与两种修复方式。 */
    @Test
    void reportsSqlAnnotationOnNonAbstractDaoMethodWithActionableMessage() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "books") interface Book {
                    @Id Long id();
                    Book id(Long id);
                    String title();
                    Book title(String title);
                }
                @Dao interface BookRepository extends BaseRepository<Book, Long> {
                    @Query("SELECT id, title FROM books WHERE title = {:name}")
                    default java.util.List<Book> findByName(String name) {
                        return java.util.List.of();
                    }
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.BookRepository", source, new JForgeProcessor());
        assertTrue(!result.success, "SQL annotation on default method must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("@Dao method 'findByName(String)' in test.BookRepository "
                + "is a default method (it has a user-written body)"), diagnostics);
        assertTrue(diagnostics.contains("SQL annotation @Query cannot be applied"), diagnostics);
        assertTrue(diagnostics.contains("JForge only generates SQL implementations for abstract methods"), diagnostics);
        assertTrue(diagnostics.contains("Remove @Query from this method, or drop its body to make it abstract"),
                diagnostics);
    }

    /** 无 SQL 注解的抽象方法：指明无法生成实现，并列出补注解、default 与重声明 BaseRepository 三种出路。 */
    @Test
    void reportsAbstractDaoMethodWithoutSqlAnnotationWithActionableMessage() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "books") interface Book {
                    @Id Long id();
                    Book id(Long id);
                    String title();
                    Book title(String title);
                }
                @Dao interface BookRepository extends BaseRepository<Book, Long> {
                    java.util.List<Book> findByName(String name, int limit);
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.BookRepository", source, new JForgeProcessor());
        assertTrue(!result.success, "abstract DAO method without SQL annotation must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("@Dao method 'findByName(String, int)' in test.BookRepository "
                + "is abstract but has no SQL annotation"), diagnostics);
        assertTrue(diagnostics.contains("JForge has no SQL to generate its implementation"), diagnostics);
        assertTrue(diagnostics.contains("Add @Query(\"SELECT ...\"), @Select, @Update, or @Delete"), diagnostics);
        assertTrue(diagnostics.contains("give it a body and mark it default"), diagnostics);
        assertTrue(diagnostics.contains("exact redeclarations of BaseRepository CRUD methods"), diagnostics);
        assertTrue(diagnostics.contains("if 'findByName(String, int)' was meant to be such a redeclaration"),
                diagnostics);
    }

    /** 同一方法标注多个 SQL 注解：列出实际注解、数量、规则和拆分建议。 */
    @Test
    void reportsMultipleSqlAnnotationsOnSameDaoMethodWithActionableMessage() throws Exception {
        String source = """
                package test;
                import io.github.erdsgfc.jforge.annotation.*;
                import io.github.erdsgfc.jforge.core.BaseRepository;
                @Table(name = "books") interface Book {
                    @Id Long id();
                    Book id(Long id);
                    String title();
                    Book title(String title);
                }
                @Dao interface BookRepository extends BaseRepository<Book, Long> {
                    @Update
                    @Delete
                    int remove(@Condition Long id);
                }
                """;
        CompilationHelper.CompilationResult result = CompilationHelper.compile(
                "test.BookRepository", source, new JForgeProcessor());
        assertTrue(!result.success, "multiple SQL annotations on one method must fail compilation");
        String diagnostics = result.diagnostics.toString();
        assertTrue(diagnostics.contains("@Dao method 'remove(Long)' in test.BookRepository declares 2 SQL "
                + "annotations (@Update / @Delete)"), diagnostics);
        assertTrue(diagnostics.contains("each @Dao method may declare at most one of @Query, @Select, @Update, "
                + "or @Delete"), diagnostics);
        assertTrue(diagnostics.contains("Keep only the annotation matching the intended statement"), diagnostics);
        assertTrue(diagnostics.contains("move the other operation(s) into separate @Dao methods"), diagnostics);
    }
}
