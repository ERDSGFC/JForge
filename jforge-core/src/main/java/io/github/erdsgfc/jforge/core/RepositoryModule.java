package io.github.erdsgfc.jforge.core;

import org.jspecify.annotations.NonNull;

import javax.sql.DataSource;
import java.util.Set;

/**
 * 仓库模块工厂：把一批仓库接口映射到它们编译期生成的实现类。
 *
 * <p>由注解处理器为每个编译单元生成（只包含 {@code springBeans = false} 的 {@code @Dao}），
 * 生成类位于用户自己的包下（默认 {@code <公共根包>.JForgeRepositories}），调用方通过
 * {@code new JForge(dataSource, new XxxRepositories())} 或
 * {@code JForge.builder(dataSource).add(new XxxRepositories()).build()} 显式注册。</p>
 *
 * <p>该接口的全部调用都是普通 Java 虚调用/静态分发：不需要 {@code Class.forName}、反射或
 * 资源扫描，因此多模块、main/test 独立编译、shade、JPMS 与 Native Image 下行为一致。
 * 多模块应用按模块各注册一次即可；同一仓库类型被两个模块声明会在 {@link JForge} 构造时
 * 快速失败。</p>
 */
public interface RepositoryModule {

    /**
     * 返回本模块能创建的仓库接口类型。
     *
     * <p>{@link JForge} 构造时用它建立"仓库类型 → 模块"映射并检测重复声明；实现应返回
     * 稳定的不可变集合（生成代码使用 {@code Set.of(...)}）。</p>
     *
     * @return 本模块覆盖的仓库接口类型集合
     */
    @NonNull Set<Class<?>> repositoryTypes();

    /**
     * 创建指定仓库类型的实现（构造器注入 {@code dataSource} 与 {@code transactionManager}）。
     *
     * @param type               仓库接口类型，必须属于 {@link #repositoryTypes()}
     * @param dataSource         数据源
     * @param transactionManager 事务管理器
     * @return 新的仓库实现实例
     * @throws IllegalArgumentException {@code type} 不属于本模块
     */
    @NonNull Object create(@NonNull Class<?> type,
                           @NonNull DataSource dataSource,
                           @NonNull TransactionManager transactionManager);
}
