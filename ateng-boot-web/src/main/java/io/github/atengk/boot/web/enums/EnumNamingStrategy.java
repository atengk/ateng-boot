package io.github.atengk.boot.web.enums;

import io.github.atengk.boot.core.util.StringUtil;

import java.util.Locale;

/**
 * 枚举类短名转对外字典别名命名策略枚举
 *
 * @author Ateng
 * @since 2026-10-28
 */
public enum EnumNamingStrategy {

    /**
     * 小驼峰命名（如 UserStatusEnum -> userStatus，OrderStatus -> orderStatus，HTTPStatusEnum -> httpStatus）
     */
    LOWER_CAMEL_CASE {
        @Override
        public String resolve(Class<?> clazz) {
            requireClass(clazz);
            String name = stripEnumSuffix(clazz.getSimpleName());
            return toLowerCamel(name);
        }
    },

    /**
     * 小写下划线命名（如 UserStatusEnum -> user_status，OrderStatus -> order_status，HTTPStatusEnum -> http_status）
     */
    SNAKE_CASE {
        @Override
        public String resolve(Class<?> clazz) {
            requireClass(clazz);
            String name = stripEnumSuffix(clazz.getSimpleName());
            return StringUtil.toSnakeCase(name);
        }
    },

    /**
     * 原始类名（如 UserStatusEnum -> UserStatusEnum）
     */
    ORIGINAL {
        @Override
        public String resolve(Class<?> clazz) {
            requireClass(clazz);
            return clazz.getSimpleName();
        }
    };

    /**
     * 根据当前策略解析目标枚举的对外默认别名
     *
     * @param clazz 枚举类 Class（非空）
     * @return 解析后的别名
     */
    public abstract String resolve(Class<?> clazz);

    private static void requireClass(Class<?> clazz) {
        if (clazz == null) {
            throw new IllegalArgumentException("枚举类 clazz 不能为空");
        }
    }

    /**
     * 将短类名转换为小驼峰（正确处理连续大写缩略词，如 HTTPStatus -> httpStatus，UserStatus -> userStatus）
     */
    private static String toLowerCamel(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        if (name.indexOf('_') >= 0 || name.indexOf('-') >= 0) {
            return StringUtil.toCamelCase(name);
        }
        int len = name.length();
        if (len == 1) {
            return name.toLowerCase(Locale.ROOT);
        }
        // 全大写缩略词（如 "HTTP" -> "http"）或前导连续大写（如 "HTTPStatus" -> "httpStatus"）
        int upperPrefixEnd = 0;
        while (upperPrefixEnd < len && Character.isUpperCase(name.charAt(upperPrefixEnd))) {
            upperPrefixEnd++;
        }
        if (upperPrefixEnd == 0) {
            return name;
        }
        if (upperPrefixEnd == 1) {
            return Character.toLowerCase(name.charAt(0)) + name.substring(1);
        }
        if (upperPrefixEnd == len) {
            return name.toLowerCase(Locale.ROOT);
        }
        int split = upperPrefixEnd - 1;
        return name.substring(0, split).toLowerCase(Locale.ROOT) + name.substring(split);
    }

    protected static String stripEnumSuffix(String name) {
        if (name == null || name.length() <= 4) {
            return name;
        }
        if (name.endsWith("Enum")) {
            return name.substring(0, name.length() - 4);
        }
        return name;
    }
}
