package io.github.erdsgfc.jforge.processor.utils;

import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.*;
import java.util.List;

/**
 * 通用工具：命名相关的纯字符串运算（从全限定名提取包名、camelCase 转 snake_case）
 * 以及诊断信息用的方法/类型简短展示（{@link #displayMethod}、{@link #displayType}）。
 *
 * <p>与类型转换工具({@link TypeNameUtils})、SQL 字符串工具({@link SqlCodegen})职责分离——
 * 本类不生成 JavaPoet 类型或 SQL；{@code display*} 系列只依赖 javac 类型模型做只读格式化，
 * 不修改模型。</p>
 */
public final class CommonUtils {

    private CommonUtils() {
    }

    /**
     * 从全限定名提取包名。
     *
     * @param qualifiedName 全限定名,如 {@code "com.example.UserEntity"}
     * @return 包名,如 {@code "com.example"};默认(未命名)包返回空字符串
     */
    public static String packageOf(String qualifiedName) {
        int dot = qualifiedName.lastIndexOf('.');
        return dot < 0 ? "" : qualifiedName.substring(0, dot);
    }

    /**
     * 把 camelCase 标识符转换为 snake_case,如 {@code userName} →
     * {@code user_name}:每个大写字母前加下划线(开头除外)并转小写。供列名推断
     * ({@code JForgeConfigHelper#columnName})与表名推断({@code EntityModel})共用。
     *
     * @param name camelCase 标识符,如 {@code "userName"}
     * @return snake_case 形式,如 {@code "user_name"}
     */
    public static String camelToSnake(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0, len = name.length(); i < len; i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) {
                    sb.append('_');
                }
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 方法签名简写（诊断信息用），使用元素自身的声明签名。
     *
     * @param method 方法元素
     * @return 如 {@code setTitle(String)}、{@code save(List<Book>)}
     */
    public static String displayMethod(ExecutableElement method) {
        return displayMethod(method, (ExecutableType) method.asType());
    }

    /**
     * 方法签名简写（诊断信息用），允许传入已做泛型替换的签名。
     * 参数类型使用 {@link #displayType} 的简短形式；变长参数显示为 {@code ...}。
     *
     * @param method    方法元素（提供方法名与是否变长参数）
     * @param signature 方法签名（可来自 {@code Types.asMemberOf}，类型变量已替换）
     * @return 如 {@code setTitle(String)}、{@code search(String, int)}
     */
    public static String displayMethod(ExecutableElement method, ExecutableType signature) {
        StringBuilder display = new StringBuilder(method.getSimpleName()).append('(');
        List<? extends TypeMirror> parameterTypes = signature.getParameterTypes();
        for (int i = 0; i < parameterTypes.size(); i++) {
            if (i > 0) {
                display.append(", ");
            }
            String type = displayType(parameterTypes.get(i));
            if (i == parameterTypes.size() - 1 && method.isVarArgs() && type.endsWith("[]")) {
                type = type.substring(0, type.length() - 2) + "...";
            }
            display.append(type);
        }
        return display.append(')').toString();
    }

    /**
     * 类型的简短可读名（诊断信息用）：声明类型用简单名并保留泛型实参，数组追加 {@code []}，
     * 通配符保留 {@code ? extends}/{@code ? super}，类型变量显示变量名。
     *
     * @param type 类型镜像（可带类型注解，展示时忽略声明类型上的注解）
     * @return 如 {@code String}、{@code List<Book>}、{@code String[]}、{@code ? extends Number}
     */
    public static String displayType(TypeMirror type) {
        return switch (type.getKind()) {
            case DECLARED -> {
                DeclaredType declared = (DeclaredType) type;
                StringBuilder name = new StringBuilder(
                        ((TypeElement) declared.asElement()).getSimpleName());
                List<? extends TypeMirror> typeArguments = declared.getTypeArguments();
                if (!typeArguments.isEmpty()) {
                    name.append('<');
                    for (int i = 0; i < typeArguments.size(); i++) {
                        if (i > 0) {
                            name.append(", ");
                        }
                        name.append(displayType(typeArguments.get(i)));
                    }
                    name.append('>');
                }
                yield name.toString();
            }
            case ARRAY -> displayType(((ArrayType) type).getComponentType()) + "[]";
            case WILDCARD -> {
                WildcardType wildcard = (WildcardType) type;
                if (wildcard.getExtendsBound() != null) {
                    yield "? extends " + displayType(wildcard.getExtendsBound());
                }
                if (wildcard.getSuperBound() != null) {
                    yield "? super " + displayType(wildcard.getSuperBound());
                }
                yield "?";
            }
            case TYPEVAR -> ((TypeVariable) type).asElement().getSimpleName().toString();
            default -> type.toString();
        };
    }
}
