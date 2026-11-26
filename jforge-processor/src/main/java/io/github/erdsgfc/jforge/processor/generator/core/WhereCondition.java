package io.github.erdsgfc.jforge.processor.generator.core;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.TypeName;
import io.github.erdsgfc.jforge.annotation.Condition;
import io.github.erdsgfc.jforge.annotation.Op;
import io.github.erdsgfc.jforge.processor.EntityModel;
import io.github.erdsgfc.jforge.processor.JForgeProcessor;
import io.github.erdsgfc.jforge.processor.utils.Nullability;
import io.github.erdsgfc.jforge.processor.utils.SqlCodegen;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.*;
import javax.tools.Diagnostic;
import java.util.List;
import java.util.Objects;
import java.util.Map;

/**
 * 已解析的 WHERE 条件节点，供 {@code @Select}/{@code @Update}/{@code @Delete}/{@code @Query}
 * 生成器复用——覆盖普通列条件、{@code Optional}（IS NULL）、{@code rawSql} 原生片段、
 * 数组/集合（{@code IN}/{@code NOT IN}）与转换器绑定五类形态。
 *
 * @param columnName      WHERE 中使用的列名（已按方言引用符包裹；{@code null} = rawSql 条件）
 * @param op              操作符 SQL 片段（{@code "="}/{@code ">"}/{@code "IN"}/{@code "NOT IN"}/{@code "LIKE"}…）
 * @param paramName       参数名（绑定表达式）
 * @param typeName        绑定类型——数组/集合为元素类型、Optional 剥离类型实参后、普通参数为声明类型
 * @param dynamic         参数可空（JSpecify {@code @Nullable} 或非 {@code @NullMarked} 作用域默认）
 *                        → 运行时为 {@code null} 时整段跳过
 * @param optional        {@code Optional} 参数：{@code isPresent} → 条件；{@code isEmpty} → IS NULL
 * @param valueExpr       Optional 的绑定值表达式（{@code param.get()}/{@code getAsInt()}…）
 * @param rawSql          原生 SQL 条件片段（非 null 替代 column/op 拼装；含 {@code ?} 绑定参数）
 * @param converterField  宿主列 {@code @Convert} 转换器静态字段名（{@code null} = 无转换器）
 * @param collection      {@code Iterable} 参数（{@code List}/{@code Set}/…）→ {@code 列 IN/NOT IN (?,...)}
 * @param array           数组参数（如 {@code Long[]}）→ {@code 列 IN/NOT IN (?,...)}
 * @param elementTypeName 数组/集合的元素类型（生成 IN/NOT IN 绑定局部变量声明的 JavaPoet 类型；
 *                        非集合条件时为 {@code null}）
 */
public record WhereCondition(String columnName, String op, String paramName, String typeName, boolean dynamic,
                      boolean optional, String valueExpr, String rawSql, String converterField,
                      boolean collection, boolean array, TypeName elementTypeName,
                      List<RawSqlSupport.Binding> rawBindings) {

    /**
     * 解析绑定到实体列的 {@code @Condition} 参数：字段名取 {@link Condition#value()}
     * （缺省按参数名）、操作符取 {@link Condition#op()}、rawSql 直接透传。参数类型分派：
     * 数组/集合 → IN/NOT IN 条件（支持 EQ/NE；多维数组与 rawSql 组合报错）；Optional → IS NULL
     * 语义；其余 → 普通列条件。动态性按参数 JSpecify 空性判定（基本类型恒静态）。
     * 唯一全量入口——调用方显式传实体映射与查询上下文（不设便捷重载，避免多参歧义）。
     *
     * @param entities         可按 {@code @Condition(entity)} 引用的实体模型表（键 = 实体全限定名）；
     *                         宿主实体必须在内，连接实体由 {@code @Select} 返回类型及其字段上的
     *                         {@code @Join} 解析加入
     * @param queryContext     {@code @Query} 场景：{@code @Condition} 的 value 指原生 SQL 列名
     *                         而非实体属性（必须显式填写）
     * @return 解析结果；校验失败已报错并返回 {@code null}（调用方跳过方法生成）
     */
    public static WhereCondition resolveHost(JForgeProcessor.DaoInfo info, ExecutableElement method,
                                      VariableElement parameter, ProcessingEnvironment env,
                                      String diagnosticPrefix, Map<String, AbstractGenerator.JoinRef> entities,
                                      boolean queryContext) {
        String paramName = parameter.getSimpleName().toString();
        Condition condition = parameter.getAnnotation(Condition.class);
        // @query 原生sql 必须填 value
        if (queryContext && (condition == null || condition.value().isEmpty())) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    diagnosticPrefix + " @Condition must specify a non-empty value", parameter);
            return null;
        }
        String fieldName = condition != null && !condition.value().isEmpty()
                ? condition.value() : paramName;
        // 字段归属：宿主实体（无 @Condition/无 entity 指定）→ 表名限定；否则按 entity/entityAlias 定位连接。
        EntityModel fieldEntity = info.model;
        String qualifier = SqlCodegen.quoteIdentifier(info.model.dialectSupport(), info.model.tableName());
        // @Delete @Update 不支持关联其他 entity
        if (condition != null && !entities.isEmpty()) {
            String entityAlias = condition.entityAlias();
            TypeMirror entityType = conditionEntity(condition);
            if (!entityAlias.isEmpty() && entityType != null) {
                env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        diagnosticPrefix + " @Condition cannot specify both entity and entityAlias",
                        parameter);
                return null;
            }
            // 别名优先：同表多次连接时实体类型无法区分是哪一次，必须按别名定位。
            String key = !entityAlias.isEmpty() ? entityAlias : (entityType != null ? entityType.toString() : null);
            if (key != null) {
                AbstractGenerator.JoinRef ref = entities.get(key);
                if (ref == null) {
                    env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                            diagnosticPrefix + (entityAlias.isEmpty()
                                    ? " @Condition(entity) must reference the host entity or a @Join entity"
                                    : " @Condition(entityAlias) must reference a @Join alias: " + entityAlias),
                            parameter);
                    return null;
                }
                fieldEntity = ref.model();
                qualifier = ref.qualifier();
            }
        }
        String op = condition != null ? condition.op().sql() : "=";
        String rawSql = condition != null ? condition.rawSql() : "";
        boolean optional = CriteriaGenerator.isOptional(parameter.asType());
        TypeMirror type = env.getTypeUtils().stripAnnotations(parameter.asType());
        boolean array = type.getKind() == TypeKind.ARRAY;
        boolean collection = !optional && AbstractGenerator.isIterable(type, env.getTypeUtils());
        if ((array || collection) && condition != null
                && condition.op() != Op.EQ && condition.op() != Op.NE) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "Iterable/array WHERE parameters only support @Condition(op = EQ) or @Condition(op = NE)", parameter);
            return null;
        }
        if (array && ((ArrayType) type).getComponentType().getKind() == TypeKind.ARRAY) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "Multi-dimensional array WHERE parameters are not supported", parameter);
            return null;
        }
        boolean primitive = type.getKind().isPrimitive();
        boolean dynamic = !primitive && Nullability.isNullableParameter(parameter);
        // 数组/集合的元素类型（生成 IN 绑定局部变量声明用）。
        TypeName elementType = null;
        if (array) {
            elementType = TypeName.get(env.getTypeUtils().stripAnnotations(
                    ((ArrayType) type).getComponentType()));
        } else if (collection) {
            elementType = iterableElementType(type, env);
        }
        if (array || collection) {
            op = condition != null && condition.op() == Op.NE ? "NOT IN" : "IN";
        }
        String bindType = optional ? CriteriaGenerator.optionalValueType(type, env.getTypeUtils())
                : elementType != null ? elementType.toString() : type.toString();
        String valueExpr = optional ? paramName + CriteriaGenerator.optionalValueMethod(type) : null;
        if (!rawSql.isEmpty()) {
            if (collection || array) {
                env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        "Iterable/array parameters cannot be used with @Condition(rawSql)", parameter);
                return null;
            }
            RawSqlSupport.Plan plan = RawSqlSupport.resolve(rawSql, parameter.asType(), parameter,
                    paramName, condition.requireJForgeSql(), env.getMessager(), env.getTypeUtils(), method,
                    info.model.dialectSupport());
            if (plan == null) return null;
            return new WhereCondition(null, op, paramName, bindType, dynamic, optional, valueExpr,
                    plan.sql(), null, false, false, null, plan.bindings());
        }
        if (queryContext) {

            String qualified = condition.value();
            return new WhereCondition(qualified, op, paramName, bindType, dynamic, optional, valueExpr,
                    null, null, collection, array, elementType, List.of());
        }
        for (EntityModel.ColumnModel column : fieldEntity.columns()) {
            if (column.fieldName.equals(fieldName)) {
                String converter = column.converter != null
                        ? SqlCodegen.converterFieldName(info.model, column) : null;
                // 宿主实体不加限定（与既有行为一致）；连接实体用其限定符（别名或表名）。
                String qualified = fieldEntity == info.model
                        ? SqlCodegen.quoteIdentifier(info.model.dialectSupport(), column.columnName)
                        : qualifier + "."
                                + SqlCodegen.quoteIdentifier(info.model.dialectSupport(), column.columnName);
                return new WhereCondition(qualified,
                        op, paramName, bindType, dynamic, optional, valueExpr, null, converter,
                        collection, array, elementType, List.of());
            }
        }
        env.getMessager().printMessage(Diagnostic.Kind.ERROR,
                diagnosticPrefix + " parameter field '" + fieldName + "' does not match any field of entity "
                        + fieldEntity.entityQualifiedName(), method);
        return null;
    }

    private static TypeMirror conditionEntity(Condition condition) {
        try {
            condition.entity();
            return null;
        } catch (MirroredTypeException e) {
            return e.getTypeMirror().getKind() == TypeKind.VOID ? null : e.getTypeMirror();
        }
    }

    private static TypeName iterableElementType(TypeMirror type, ProcessingEnvironment env) {
        if (type.getKind() != TypeKind.DECLARED) return ClassName.get(Object.class);
        List<? extends TypeMirror> args = ((DeclaredType) type).getTypeArguments();
        return args.isEmpty() ? ClassName.get(Object.class)
                : TypeName.get(env.getTypeUtils().stripAnnotations(args.getFirst()));
    }

    /**
     * 条件是否兼容静态 SQL 常量形态（编译期确定 WHERE 子句与绑定索引）：无 null 守卫、
     * 非 Optional、非数组/集合（IN 的占位符数量运行时才知）。注意 Optional 条件不一定
     * "动态"（可能无 null 守卫），但 IS NULL 分支需要运行时判断——同样不兼容静态常量。
     */
    public boolean staticCompatible() {
        return !dynamic && !collection && !array && !optional;
    }

    /**
     * 生成一个条件的动态 SQL 拼接代码（动态形态）。
     *
     * <p>IN/NOT IN 条件（数组/集合）的空值语义：元素数为 0 时，IN 拼 {@code 1 = 0}、
     * NOT IN 拼 {@code 1 = 1}；非空时拼 {@code 列 IN/NOT IN (?,?,...)}。集合直接遍历入参拼占位符
     * （零临时内存）——占位符先入局部缓冲，空集判定在循环后才知道（不能先拼
     * {@code "IN ("} 再回退，{@code IN ()} 是非法 SQL）。</p>
     */
    public static void appendSql(MethodSpec.Builder spec, WhereCondition c) {
        if (c.dynamic) spec.beginControlFlow("if ($N != null)", c.paramName);
        if (c.collection || c.array) {
            // @NonNull 契约的数组/集合(dynamic=false,无 null 守卫)在这里快速失败——
            // 否则 null 会于 param.length/遍历处抛模糊 NPE;@Nullable 集合被上方守卫
            // 拦截,null 不会执行到此。
            spec.addStatement("$T.requireNonNull($L, $S)", Objects.class, c.paramName,
                    c.paramName + " must not be null");
            if (c.collection) {
                // 集合:直接遍历入参拼占位符,零临时内存。占位符先拼入局部缓冲
                // inSql_xxx(空集判定在循环后才知道，不能先拼 IN/NOT IN 的左括号。
                spec.addStatement("$T inSql_$L = new $T()", ClassName.get(StringBuilder.class),
                        c.paramName, ClassName.get(StringBuilder.class));
                spec.addStatement("int idx_$L = 0", c.paramName);
                spec.beginControlFlow("for ($T value : $N)", c.elementTypeName, c.paramName);
                spec.beginControlFlow("if (idx_$L > 0)", c.paramName);
                spec.addStatement("inSql_$L.append($S)", c.paramName, ",?");
                spec.nextControlFlow("else");
                spec.addStatement("inSql_$L.append($S)", c.paramName, "?");
                spec.endControlFlow();
                spec.addStatement("idx_$L++", c.paramName);
                spec.endControlFlow();
                spec.beginControlFlow("if (idx_$L == 0)", c.paramName);
                spec.addStatement("sql.append(where).append($S)", CriteriaGenerator.emptyCollectionSql(c.op));
                spec.nextControlFlow("else");
                spec.addStatement("sql.append(where).append($S).append(inSql_$L).append($S)",
                        " " + c.columnName + " " + c.op + " (", c.paramName, ")");
                spec.endControlFlow();
            } else {
                // 数组:长度循环前可知(无快照)——判空后首项外提拼占位符。
                spec.beginControlFlow("if ($L == 0)", c.paramName + ".length");
                spec.addStatement("sql.append(where).append($S)", CriteriaGenerator.emptyCollectionSql(c.op));
                spec.nextControlFlow("else");
                spec.addStatement("sql.append(where).append($S)", " " + c.columnName + " " + c.op + " (?");
                spec.beginControlFlow("for (int j = 1; j < $L; j++)", c.paramName + ".length");
                spec.addStatement("sql.append($S)", ",?");
                spec.endControlFlow();
                spec.addStatement("sql.append($S)", ")");
                spec.endControlFlow();
            }
        } else if (c.rawSql != null) {
            spec.addStatement("sql.append(where).append($S)", " " + c.rawSql);
        } else if (c.optional) {
            spec.beginControlFlow("if ($N.isPresent())", c.paramName);
            spec.addStatement("sql.append(where).append($S)", " " + c.columnName + " " + c.op + " ?");
            spec.nextControlFlow("else");
            spec.addStatement("sql.append(where).append($S)", " " + c.columnName + " IS NULL");
            spec.endControlFlow();
        } else {
            spec.addStatement("sql.append(where).append($S)", " " + c.columnName + " " + c.op + " ?");
        }
        spec.addStatement("where = $S", " AND ");
        if (c.dynamic) spec.endControlFlow();
    }


    /**
     * 生成一个条件的动态参数绑定代码（与 {@link #appendSql} 同条件展开，索引递增）。
     * IN/NOT IN 条件按元素逐个绑定（元素可空走 setObject）；rawSql 无 {@code ?} 的纯常量
     * 条件不绑定；Optional 只在 {@code isPresent} 分支绑定（IS NULL 无占位符）。
     */
    public static void appendBind(MethodSpec.Builder spec, WhereCondition c) {
        if (c.dynamic) spec.beginControlFlow("if ($N != null)", c.paramName);
        if (c.collection || c.array) {
            // 集合/数组都直接遍历入参绑值(零临时内存;空集时循环 0 次,与拼接阶段
            // 的 1 = 0 分支一致——无占位符可绑)。
            // 元素为基本类型时不可能为 null,走类型精确的 setXxx——long[] 之类的入参
            // 若一律 setObject,每个元素都要装箱成 Long(千个 id 即千次分配)。引用元素
            // 保留 setObject:集合/数组中的 null 元素是合法输入,由驱动绑定 SQL NULL。
            boolean elementNullable = !c.elementTypeName.isPrimitive();
            spec.beginControlFlow("for ($T value : $N)", c.elementTypeName, c.paramName);
            spec.addCode(SqlCodegen.bindParam(c.typeName, "value", "i++", elementNullable, false,
                    c.converterField));
            spec.addCode("\n");
            spec.endControlFlow();
        } else if (c.rawSql != null) {
            for (RawSqlSupport.Binding binding : c.rawBindings) {
                spec.addCode(SqlCodegen.bindParam(binding.typeName(), binding.expression(), "i++",
                        binding.nullable(), false, null));
                spec.addCode("\n");
            }
        } else if (c.optional) {
            spec.beginControlFlow("if ($N.isPresent())", c.paramName);
            spec.addCode(SqlCodegen.bindParam(c.typeName, c.valueExpr, "i++", false, false, c.converterField));
            spec.addCode("\n");
            spec.endControlFlow();
        } else {
            spec.addCode(SqlCodegen.bindParam(c.typeName, c.paramName, "i++", false, false, c.converterField));
            spec.addCode("\n");
        }
        if (c.dynamic) spec.endControlFlow();
    }

    public static void appendStaticWhereSql(StringBuilder sql, List<WhereCondition> conditions) {
        if (conditions.isEmpty()) return;
        sql.append(" WHERE ");
        for (int i = 0; i < conditions.size(); i++) {
            if (i > 0) sql.append(" AND ");
            WhereCondition c = conditions.get(i);
            sql.append(c.rawSql != null ? c.rawSql : c.columnName + " " + c.op + " ?");
        }
    }

    public static void appendStaticBinds(MethodSpec.Builder spec, List<WhereCondition> conditions, int index) {
        for (WhereCondition c : conditions) {
            if (c.rawSql != null) {
                for (RawSqlSupport.Binding binding : c.rawBindings) {
                    spec.addCode(SqlCodegen.bindParam(binding.typeName(), binding.expression(), index++,
                            binding.nullable(), false, null));
                    spec.addCode("\n");
                }
                continue;
            }
            spec.addCode(SqlCodegen.bindParam(c.typeName, c.valueExpr != null ? c.valueExpr : c.paramName,
                    index++, false, false, c.converterField));
            spec.addCode("\n");
        }
    }

    /**
     * 静态条件序列的占位符数量（rawSql 条件按其绑定表计数，其余恒 1 个 {@code ?}）——
     * 供条件对象静态绑定接续起始索引（条件绑定先于条件对象组，与占位符顺序一致）。
     *
     * @param conditions 全静态条件序列（须先经 {@link #staticCompatible} 判定）
     * @return 占位符总数
     */
    public static int staticBindCount(List<WhereCondition> conditions) {
        int count = 0;
        for (WhereCondition c : conditions) {
            count += c.rawSql != null ? c.rawBindings.size() : 1;
        }
        return count;
    }

    /**
     * 非空契约参数是否需要方法顶部的 {@code Objects.requireNonNull} 快速失败：
     * 非基本类型、无 {@code @Nullable} 且非数组/集合。null 直送会静默绑 NULL 或在
     * 深处抛模糊 NPE；数组/集合的动态路径在占位符拼接处已有快速失败（静态路径不含
     * 集合），顶层不再重复。{@code Optional} 非空契约同样要求（{@code isPresent()}
     * 调用需要非空接收者）。
     *
     * @param parameter 方法参数
     * @param env       处理环境（isIterable 判定）
     * @return 需要 requireNonNull 时返回 {@code true}
     */
    public static boolean needsRequireNonNull(VariableElement parameter, ProcessingEnvironment env) {
        TypeMirror type = env.getTypeUtils().stripAnnotations(parameter.asType());
        if (type.getKind().isPrimitive() || type.getKind() == TypeKind.ARRAY) {
            return false;
        }
        if (AbstractGenerator.isIterable(type, env.getTypeUtils())) {
            return false; // 动态路径的 IN 占位符拼接处已有 requireNonNull
        }
        return !Nullability.isNullableParameter(parameter);
    }
}
