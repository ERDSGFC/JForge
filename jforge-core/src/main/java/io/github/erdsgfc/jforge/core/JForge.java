package io.github.erdsgfc.jforge.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一门面：集中设置 {@link DataSource} 与 {@link TransactionManager}，并缓存全部仓库实例。
 *
 * <p>{@code dataSource} 与 {@code transactionManager} 都是 {@code private final}——利于 JIT
 * 常量折叠/内联；仓库经 {@link #repository(Class)} 获取，同一类型每次返回同一实例（缓存）。</p>
 *
 * <p>仓库的创建由注解处理器生成、调用方显式注册的 {@link RepositoryModule}（每个编译单元一个，
 * 只包含 {@code springBeans = false} 的 {@code @Dao}）承担：
 * {@code new JForge(dataSource, new XxxRepositories())} 或
 * {@code JForge.builder(dataSource).add(new XxxRepositories()).build()}。
 * 构造时把各模块的 {@link RepositoryModule#repositoryTypes()} 汇总为类型映射并检测重复声明；
 * 运行期没有任何反射、类路径覆盖或资源扫描，多模块/测试/shade/JPMS 行为一致。</p>
 *
 * <p>{@code springBeans = true} 的仓库由 Spring 直接注入生成的 {@code @Repository} bean，
 * 不进入模块工厂，也不要经本门面获取。</p>
 */
public final class JForge {

    private static final Logger LOG = LoggerFactory.getLogger(JForge.class);

    private final DataSource dataSource;
    private final TransactionManager transactionManager;
    /** 仓库接口类型 → 负责创建它的模块（构造后不可变）。 */
    private final Map<Class<?>, RepositoryModule> moduleByType;
    private final Map<Class<?>, Object> repositories = new ConcurrentHashMap<>();

    /**
     * 无模块便利构造器，仅用于不使用 {@link #repository(Class)} 的场景（例如只取
     * {@link #transactionManager()} 或兼容旧代码）；调用 {@link #repository(Class)} 前必须改用
     * {@link #JForge(DataSource, RepositoryModule...)} 或 {@link #builder(DataSource)} 注册模块。
     *
     * @param dataSource 所有仓库将使用的数据源
     */
    public JForge(DataSource dataSource) {
        this(dataSource, new SimpleTransactionManager());
    }

    /**
     * 使用内置 {@link SimpleTransactionManager} 创建门面并注册模块工厂。
     *
     * @param dataSource 所有仓库将使用的数据源
     * @param modules    注解处理器生成的模块工厂实例（每个编译单元一个）
     */
    public JForge(DataSource dataSource, RepositoryModule... modules) {
        this(dataSource, new SimpleTransactionManager(), modules);
    }


    /**
     * 使用指定事务管理器创建门面并注册模块工厂。该管理器只归此门面持有：经
     * {@link #repository(Class)} 创建仓库时传入生成的实现（构造器注入，无全局状态），
     * 不同门面实例的管理器完全隔离。
     *
     * @param dataSource         所有仓库将使用的数据源
     * @param transactionManager 绑定到此门面的事务管理器
     * @param modules            注解处理器生成的模块工厂实例（每个编译单元一个）
     * @throws IllegalStateException 同一仓库类型被多个模块声明
     */
    public JForge(DataSource dataSource, TransactionManager transactionManager, RepositoryModule... modules) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager");
        Objects.requireNonNull(modules, "modules");
        Map<Class<?>, RepositoryModule> map = new HashMap<>();
        for (RepositoryModule module : modules) {
            Objects.requireNonNull(module, "module");
            for (Class<?> type : module.repositoryTypes()) {
                RepositoryModule previous = map.putIfAbsent(type, module);
                if (previous != null) {
                    throw new IllegalStateException("Duplicate repository module for type "
                            + type.getName() + ": " + previous.getClass().getName()
                            + " and " + module.getClass().getName());
                }
            }
        }
        this.moduleByType = Collections.unmodifiableMap(map);
        LOG.info("JForge initialized with TransactionManager {} and {} repository module(s)",
                transactionManager.getClass().getSimpleName(), modules.length);
    }

    /** 创建门面构造器（可链式追加事务管理器与多个模块工厂）。 */
    public static Builder builder(DataSource dataSource) {
        return new Builder(dataSource);
    }

    /** 返回绑定到此门面的数据源。 */
    public DataSource dataSource() {
        return dataSource;
    }

    /** 返回此门面安装的事务管理器。 */
    public TransactionManager transactionManager() {
        return transactionManager;
    }

    /**
     * 返回给定类型的（缓存）仓库实例。首次调用经注册的模块工厂
     * {@link RepositoryModule#create(Class, DataSource, TransactionManager)} 创建，传入本门面的
     * {@link #transactionManager}，使生成的实现以 {@code private final} 字段持有它（利于 JIT，
     * 无每次调用的静态查找）；后续调用返回同一实例。
     *
     * @param type 仓库接口类型
     * @param <T>  仓库类型
     * @return 类型为 {@code T} 的缓存仓库实例
     * @throws IllegalArgumentException 若未注册包含 {@code type} 的模块工厂
     */
    @SuppressWarnings("unchecked")
    public <T> T repository(Class<T> type) {
        Object cached = repositories.get(type);
        if (cached != null) {
            return (T) cached;
        }
        RepositoryModule module = moduleByType.get(type);
        if (module == null) {
            throw new IllegalArgumentException("No generated repository for type: " + type.getName()
                    + ". Register the generated module factory explicitly, e.g. "
                    + "new JForge(dataSource, new <RootPackage>.JForgeRepositories()) or "
                    + "JForge.builder(dataSource).add(new <RootPackage>.JForgeRepositories()).build(). "
                    + "Repositories configured with springBeans=true are Spring beans and are not part "
                    + "of a module factory; inject them via Spring instead.");
        }
        return (T) repositories.computeIfAbsent(type, t -> {
            Object repo = module.create(t, dataSource, transactionManager);
            if (LOG.isDebugEnabled()) {
                LOG.debug("Created repository for {}", t.getSimpleName());
            }
            return repo;
        });
    }

    /** {@link JForge} 的构造器：设置 {@link TransactionManager} 并追加模块工厂。 */
    public static final class Builder {

        private final DataSource dataSource;
        private TransactionManager transactionManager = new SimpleTransactionManager();
        private final List<RepositoryModule> modules = new ArrayList<>();

        private Builder(DataSource dataSource) {
            this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        }

        /** 覆盖默认的 {@link SimpleTransactionManager}。 */
        public Builder transactionManager(TransactionManager transactionManager) {
            this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager");
            return this;
        }

        /** 追加一个或多个编译期生成的模块工厂实例。 */
        public Builder add(RepositoryModule... modules) {
            Objects.requireNonNull(modules, "modules");
            for (RepositoryModule module : modules) {
                this.modules.add(Objects.requireNonNull(module, "module"));
            }
            return this;
        }

        /** 构建门面（模块之间的重复仓库类型在此快速失败）。 */
        public JForge build() {
            return new JForge(dataSource, transactionManager, modules.toArray(new RepositoryModule[0]));
        }
    }
}
