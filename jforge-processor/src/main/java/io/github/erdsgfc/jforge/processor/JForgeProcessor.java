package io.github.erdsgfc.jforge.processor;

import com.google.auto.service.AutoService;
import com.palantir.javapoet.*;
import io.github.erdsgfc.jforge.annotation.Dao;
import io.github.erdsgfc.jforge.annotation.JForgeConfig;
import io.github.erdsgfc.jforge.processor.generator.core.RepositoryGenerator;
import io.github.erdsgfc.jforge.processor.utils.CommonUtils;
import io.github.erdsgfc.jforge.processor.utils.TypeNameUtils;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import java.io.IOException;
import java.util.*;

import static io.github.erdsgfc.jforge.processor.ClassEnum.*;

/**
 * JForge 的注解处理器入口：只处理 {@code @Dao} 仓库接口。
 *
 * <p>每个 {@code @Dao} 通过 {@code BaseRepository<T, ID>} 的类型参数定位实体，处理器顺带生成：
 * <ul>
 *   <li>仓库的 {@code XxxRepository_Impl}（CRUD + {@code @Query} + 事务方法 + SQL 常量字段，委托给
 *       {@link RepositoryGenerator}），其实体的 {@code Xxx_Impl} 作为 {@code private static final}
 *       嵌套类随仓库文件一起生成——多仓库共享同一实体时各仓库各嵌一份副本；</li>
 *   <li>每编译单元一个的仓库模块工厂（{@code <公共根包>.JForgeRepositories} 或
 *       {@code @JForgeConfig.repositoriesClass} 指定的类），实现
 *       {@code RepositoryModule}，只包含 {@code springBeans = false} 的仓库；
 *       {@code springBeans = true} 的仓库由 Spring 注入，不进工厂。</li>
 * </ul>
 * 实体上的 {@code @Table} 仍是必需的声明注解（提供表名/列映射，由 {@link EntityModel} 读取），
 * 但不再需要单独的实体处理器。</p>
 *
 * <p>支持处理器选项 {@value #MODULE_SUFFIX_OPTION}：追加到默认模块工厂简单名后的后缀
 * （如 test 编译单元传 {@code Test} 得到 {@code JForgeRepositoriesTest}），用于区分同一根包下
 * 的多个编译单元；显式配置了 {@code @JForgeConfig.repositoriesClass} 时忽略此前缀。</p>
 */
@AutoService(javax.annotation.processing.Processor.class)
@SupportedAnnotationTypes({
    "io.github.erdsgfc.jforge.annotation.Dao",
    "io.github.erdsgfc.jforge.annotation.JForgeConfig"
})
@SupportedOptions(JForgeProcessor.MODULE_SUFFIX_OPTION)
@SupportedSourceVersion(SourceVersion.RELEASE_25)
public class JForgeProcessor extends AbstractProcessor {

    /** 模块工厂简单名后缀的处理器选项（如 {@code -Ajforge.moduleSuffix=Test}）。 */
    public static final String MODULE_SUFFIX_OPTION = "jforge.moduleSuffix";

    /** 已生成仓库 impl 的全限定名：显式去重，不依赖 javac"每轮输入只含本轮文件"的隐式行为。 */
    private final Set<String> generatedRepositories = new HashSet<>();
    private final List<DaoInfo> daos = new ArrayList<>();
    private int lastModuleFactoryDaoCount;
    private final Map<String, EntityModel> entities = new HashMap<>();

    private JForgeConfigHelper configHelper;
    private RepositoryGenerator repositoryGenerator;

    /** 一个 {@code @Dao} 仓库的解析结果：实体/id 类型、实体模型、生成类名。 */
    public static final class DaoInfo {
        /**
         * 被 {@code @Dao} 标记并且继承了 {@code @BaseRepository} 的用来操作数据的接口
         */
        public TypeElement element;
        /**
         *  element 对应的全限定名称
         */
        public String daoQualifiedName;
        /**
         * element 对应接口的简单名称
         */
        public String daoSimpleName;
        /**
         * element 对应接口的包名称
         */
        public String daoPackage;
        /**
         * javapoet 可用的 entity
         */
        public TypeName entityType;
        /**
         * javapoet 可用的 id
         */
        public TypeName idType;

        /**
         * Repository 对应的entity信息
         */
        public EntityModel model;
        /**
         * element 对应接口生成的实现类名
         */
        public String implName;

        /**
         * 是否被 {@code @JForgeConfig} 标记为spring bean
         */
        public boolean springBean = false;

        /**
         * 是否被 {@code @Dao} 标记为 每个非空参数和字段加入空判断
         */
        public boolean fieldRequireNonNull = true;
    }

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        configHelper = new JForgeConfigHelper();
        repositoryGenerator = new RepositoryGenerator(processingEnv, configHelper, entities);
    }

    /**
     * 扫描当前轮的 {@code @Dao} 接口：先生成实体 impl（去重），再生成仓库 impl，最后按包生成工厂。
     *
     * @param annotations the annotation types requested by this processor
     * @param roundEnv    the current processing round
     * @return {@code true} (the @Dao annotation is claimed by this processor)
     */
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (roundEnv.processingOver()) {
            return true;
        }
        // 每轮开头一次性收集全部 @JForgeConfig(package-info),后续查询只查表 +
        // 字符串前缀继承,不依赖元素模型的包层次导航。
        configHelper.collect(roundEnv.getElementsAnnotatedWith(JForgeConfig.class));
        ArrayList<DaoInfo> roundDaoInfo = new ArrayList<>();
        for (Element element : roundEnv.getElementsAnnotatedWith(Dao.class)) {
            if (element.getKind() != ElementKind.INTERFACE) {
                continue;
            }
            DaoInfo info = parseDao((TypeElement) element);
            if (info == null) {
                continue;
            }

            String implQualifiedName = info.daoPackage.isEmpty()
                    ? info.implName
                    : info.daoPackage + "." + info.implName;
            // 跨轮去重：javac 可能把同一 @Dao 递送多轮，重复累积会让最后一轮的
            // 全量生成把同一文件写两次（Filer: Attempt to recreate a file）。
            if (generatedRepositories.add(implQualifiedName)) {
                daos.add(info);
                roundDaoInfo.add(info);
                entities.put(info.model.entityQualifiedName(), info.model);
            }
        }
        for (DaoInfo info : roundDaoInfo) {
            repositoryGenerator.generate(info);
        }
        if (daos.size() != lastModuleFactoryDaoCount) {
            writeModuleFactory();
            lastModuleFactoryDaoCount = daos.size();
        }
        return true;
    }

    /**
     * 解析一个 {@code @Dao}：从 {@code BaseRepository<T, ID>} 的类型参数解析实体/id 类型，
     * 并解析实体的 {@link EntityModel}（校验 {@code @Table}）。
     *
     * @param dao the {@code @Dao} repository interface
     * @return 解析结果，或 {@code null}（校验失败，已报错）
     */
    private DaoInfo parseDao(TypeElement dao) {
        DaoInfo info = new DaoInfo();
        info.element = dao;
        info.daoQualifiedName = dao.getQualifiedName().toString();
        info.daoSimpleName = dao.getSimpleName().toString();
        info.daoPackage = CommonUtils.packageOf(info.daoQualifiedName);
        info.implName = info.daoSimpleName + configHelper.implSuffix(dao);
        Dao daoAnn = dao.getAnnotation(Dao.class);
        if (daoAnn != null) {
            info.fieldRequireNonNull = daoAnn.fieldRequireNonNull();
        }

        DeclaredType baseRepository = null;
        for (TypeMirror iface : dao.getInterfaces()) {
            if (iface.getKind() == TypeKind.DECLARED) {
                DeclaredType declared = (DeclaredType) iface;
                TypeElement ifaceElement = (TypeElement) declared.asElement();
                if (ifaceElement.getQualifiedName().contentEquals(BASE_REPOSITORY.getFullClassName())) {
                    baseRepository = declared;
                    break;
                }
            }
        }
        if (baseRepository == null) {
            String directInterfaces = dao.getInterfaces().isEmpty()
                    ? "none"
                    : dao.getInterfaces().stream().map(TypeMirror::toString).toList().toString();
            error(dao, "@Dao interface " + info.daoQualifiedName + " must directly extend "
                    + BASE_REPOSITORY.getFullClassName()
                    + "<Entity, ID>; indirect inheritance through another interface is not supported. "
                    + "Current direct superinterfaces: " + directInterfaces + ". "
                    + "For example: @Dao interface UserRepository extends BaseRepository<User, Long> { }");
            return null;
        }
        if (baseRepository.getTypeArguments().size() != 2) {
            error(dao, "@Dao interface " + info.daoQualifiedName + " extends BaseRepository with "
                    + baseRepository.getTypeArguments().size()
                    + " type argument(s); expected exactly two: BaseRepository<Entity, ID>. "
                    + "For example: @Dao interface UserRepository extends BaseRepository<User, Long> { }");
            return null;
        }
        TypeMirror entityMirror = baseRepository.getTypeArguments().get(0);
        TypeMirror idMirror = baseRepository.getTypeArguments().get(1);

        // 实体类型参数必须是具体类型:泛型 @Dao 接口(如 BaseRepository<T, Long>)解析出的
        // 是类型变量,直接 cast 会抛 ClassCastException 让处理器崩溃——这里转成友好报错。
        if (entityMirror.getKind() != TypeKind.DECLARED) {
            error(dao, "@Dao interface " + info.daoQualifiedName + " resolves the Entity type to "
                    + entityMirror + ", but the Entity type argument must resolve to a concrete interface; "
                    + "@Table is optional and generic @Dao interfaces are not supported. "
                    + "For example: @Dao interface UserRepository extends BaseRepository<User, Long> { }");
            return null;
        }
        TypeElement entityElement = (TypeElement) ((DeclaredType) entityMirror).asElement();

        EntityModel model = EntityModel.parse(entityElement, processingEnv.getTypeUtils(),
                Diagnostic.Kind.ERROR, processingEnv.getMessager(), configHelper);
        if (model == null) {
            return null;
        }

        // ID 类型参数必须先确认是具体类型，再做匹配校验；否则泛型 @Dao 的类型变量会
        // 先命中误导性的“ID 类型不匹配”。
        if (idMirror.getKind() != TypeKind.DECLARED) {
            error(dao, "@Dao interface " + info.daoQualifiedName + " resolves the ID type to "
                    + idMirror + ", but the ID type argument must resolve to a concrete class type; "
                    + "type variables from generic @Dao interfaces are not supported. "
                    + "For example: @Dao interface UserRepository extends BaseRepository<User, Long> { }");
            return null;
        }

        // ID 泛型必须与实体 @Id getter 类型一致；primitive 与其包装类型视为等价。
        // 公开 CRUD 签名随后使用 BaseRepository 的 ID 泛型（因为 Java 泛型不能是 primitive）。
        if (!TypeNameUtils.isSameType(idMirror, model.idColumn().returnType, processingEnv.getTypeUtils())) {
            error(dao, "@Dao interface " + info.daoQualifiedName + " declares BaseRepository ID type "
                    + idMirror + ", but entity " + entityElement.getQualifiedName() + " @Id getter "
                    + model.idColumn().fieldName + "() returns " + model.idColumn().returnType
                    + ". Change the second BaseRepository type argument to match the entity @Id type; "
                    + "primitive and boxed forms are equivalent, and BaseRepository requires the boxed form.");
            return null;
        }

        info.model = model;
        info.entityType = ClassName.get(model.entityPackage(), model.entitySimpleName());
        // CRUD signatures follow BaseRepository ID type (wrapper), even when entity ID is primitive.
        info.idType = TypeName.get(processingEnv.getTypeUtils().stripAnnotations(idMirror));
        return info;
    }

    /**
     * 生成仓库模块工厂（仅当本编译单元存在 {@code springBeans = false} 的 {@code @Dao} 时）：
     * 一个实现 {@code io.github.erdsgfc.jforge.core.RepositoryModule} 的 {@code public final} 类，
     * 列出本编译单元内全部非 Spring 仓库的创建分支，供
     * {@code new JForge(dataSource, new 工厂())} / {@code JForge.builder(dataSource).add(new 工厂()).build()}
     * 显式注册（零反射）。
     *
     * <p>类名来源优先级：{@code @JForgeConfig.repositoriesClass}（全限定名，同一编译单元内多个
     * 非空值必须一致）→ 非 Spring {@code @Dao} 的公共根包 + {@code .JForgeRepositories}
     * （简单名追加 {@value #MODULE_SUFFIX_OPTION} 选项后缀）。生成到用户包下，不再有固定包
     * 覆盖或占位类。</p>
     */
    private void writeModuleFactory() {
        List<DaoInfo> included = new ArrayList<>();
        for (DaoInfo info : daos) {
            if (!info.springBean) {
                included.add(info);
            }
        }
        if (included.isEmpty()) {
            return;
        }
        included.sort(Comparator.comparing(info -> info.daoQualifiedName));

        String configured = null;
        for (DaoInfo info : included) {
            String value = configHelper.repositoriesClass(info.element);
            if (value == null || value.trim().isEmpty()) {
                continue;
            }
            value = value.trim();
            if (configured == null) {
                configured = value;
            } else if (!configured.equals(value)) {
                error(info.element, "Conflicting @JForgeConfig.repositoriesClass in the same compilation unit: '"
                        + configured + "' and '" + value + "'. All non-Spring @Dao interfaces of one "
                        + "compilation unit share a single module factory; use one consistent value.");
                return;
            }
        }

        final String factoryPackage;
        final String factorySimpleName;
        if (configured != null) {
            if (!SourceVersion.isName(configured) || configured.lastIndexOf('.') <= 0
                    || configured.lastIndexOf('.') == configured.length() - 1) {
                error(included.getFirst().element, "@JForgeConfig.repositoriesClass '" + configured
                        + "' must be a valid fully qualified Java class name, e.g. 'com.example.OrderRepositories'");
                return;
            }
            int dot = configured.lastIndexOf('.');
            factoryPackage = configured.substring(0, dot);
            factorySimpleName = configured.substring(dot + 1);
        } else {
            String commonPackage = commonPackagePrefix(included);
            if (commonPackage == null) {
                error(included.getFirst().element, "Cannot derive a unique module factory class name: the non-Spring "
                        + "@Dao interfaces of this compilation unit have no common package prefix (or live in the "
                        + "default package). Set @JForgeConfig(repositoriesClass = \"com.example.JForgeRepositories\") "
                        + "to specify the factory class explicitly.");
                return;
            }
            String suffix = processingEnv.getOptions().getOrDefault(MODULE_SUFFIX_OPTION, "").trim();
            String simpleName = "JForgeRepositories" + suffix;
            if (!SourceVersion.isIdentifier(simpleName)) {
                error(included.getFirst().element, "Processor option -A" + MODULE_SUFFIX_OPTION + "='" + suffix
                        + "' produces an invalid class name '" + simpleName + "'");
                return;
            }
            factoryPackage = commonPackage;
            factorySimpleName = simpleName;
        }

        // repositoryTypes(): 每个仓库类型独占一行，静态集合只初始化一次，方法直接返回该字段。
        CodeBlock.Builder typeLiterals = CodeBlock.builder()
                .add("$T.<$T<?>>of(\n", Set.class, Class.class)
                .indent();
        for (int i = 0; i < included.size(); i++) {
            if (i > 0) {
                typeLiterals.add(",\n");
            }
            DaoInfo info = included.get(i);
            typeLiterals.add("$T.class", ClassName.get(info.daoPackage, info.daoSimpleName));
        }
        typeLiterals.unindent().add("\n)");
        TypeName classWildcardSet = ParameterizedTypeName.get(ClassName.get(Set.class),
                ParameterizedTypeName.get(ClassName.get(Class.class), WildcardTypeName.subtypeOf(Object.class)));
        FieldSpec repositoryTypesField = FieldSpec.builder(classWildcardSet, "REPOSITORY_TYPES",
                        Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .initializer(typeLiterals.build())
                .build();
        MethodSpec repositoryTypes = MethodSpec.methodBuilder("repositoryTypes")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeNameUtils.withNullability(classWildcardSet, false))
                .addStatement("return REPOSITORY_TYPES")
                .build();

        // create(Class<?>, DataSource, TransactionManager)：直接 new 生成实现，无反射
        MethodSpec.Builder create = MethodSpec.methodBuilder("create")
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeNameUtils.withNullability(TypeName.get(Object.class), false))
                .addParameter(TypeNameUtils.withNullability(ParameterizedTypeName.get(ClassName.get(Class.class),
                        WildcardTypeName.subtypeOf(Object.class)), false), "type")
                .addParameter(TypeNameUtils.withNullability(JDBC_DATA_SOURCE.getJavaPoetClassName(), false), "dataSource")
                .addParameter(TypeNameUtils.withNullability(TRANSACTION_MANAGER.getJavaPoetClassName(), false), "transactionManager");
        boolean first = true;
        for (DaoInfo info : included) {
            if (first) {
                create.beginControlFlow("if (type == $T.class)", ClassName.get(info.daoPackage, info.daoSimpleName));
                first = false;
            } else {
                create.nextControlFlow("else if (type == $T.class)", ClassName.get(info.daoPackage, info.daoSimpleName));
            }
            create.addStatement("return new $T(dataSource, transactionManager)",
                    ClassName.get(info.daoPackage, info.implName));
        }
        create.nextControlFlow("else")
                .addStatement("throw new $T($S + type.getName())", IllegalArgumentException.class,
                        "No generated repository for type: ")
                .endControlFlow();

        TypeSpec factory = TypeSpec.classBuilder(factorySimpleName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addSuperinterface(REPOSITORY_MODULE.getJavaPoetClassName())
                .addJavadoc("Repository module factory for non-Spring repositories ({@code springBeans = false}).\n")
                .addJavadoc("Register it explicitly: {@code new JForge(dataSource, new $L())} or\n", factorySimpleName)
                .addJavadoc("{@code JForge.builder(dataSource).add(new $L()).build()}.\n", factorySimpleName)
                .addField(repositoryTypesField)
                .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PUBLIC).build())
                .addMethod(repositoryTypes)
                .addMethod(create.build())
                .build();
        try {
            JavaFile.builder(factoryPackage, factory)
                    .addFileComment("Generated at compile time by JForgeProcessor. Do not edit.")
                    .skipJavaLangImports(true)
                    .build()
                    .writeTo(processingEnv.getFiler());
        } catch (IOException e) {
            error(null, "Failed to generate repository module factory '" + factoryPackage + "."
                    + factorySimpleName + "': " + e.getMessage());
        }
    }

    /**
     * 计算一组 {@code @Dao} 的最长公共包前缀；任一处于默认包或包前缀为空时返回 {@code null}。
     */
    private static String commonPackagePrefix(List<DaoInfo> daos) {
        List<String[]> packages = new ArrayList<>();
        for (DaoInfo info : daos) {
            if (info.daoPackage.isEmpty()) {
                return null;
            }
            packages.add(info.daoPackage.split("\\."));
        }
        String[] first = packages.getFirst();
        int commonLength = first.length;
        for (int i = 1; i < packages.size() && commonLength > 0; i++) {
            String[] current = packages.get(i);
            int limit = Math.min(commonLength, current.length);
            int matched = 0;
            while (matched < limit && first[matched].equals(current[matched])) {
                matched++;
            }
            commonLength = matched;
        }
        return commonLength == 0 ? null : String.join(".", Arrays.copyOf(first, commonLength));
    }

    /**
     * 上报编译期错误（绑定到元素；元素为 null 时全局）。
     *
     * @param element the offending element, or {@code null}
     * @param message the error message
     */
    void error(Element element, String message) {
        processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
    }
}
