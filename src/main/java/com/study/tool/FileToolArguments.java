package com.study.tool;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

final class FileToolArguments {
    private FileToolArguments() {}

    static void validateKeys(Map<String, Object> args, Set<String> allowed) {
        if (args == null) throw new IllegalArgumentException("参数必须是对象");
        for (String key : args.keySet()) {
            if (!allowed.contains(key)) throw new IllegalArgumentException("不支持的参数: " + key);
        }
    }

    static String requiredString(Map<String, Object> args, String key) {
        String value = optionalString(args, key, null);
        if (value == null || value.isBlank()) throw new IllegalArgumentException(key + " 必须是非空字符串");
        return value;
    }

    static String optionalString(Map<String, Object> args, String key, String fallback) {
        if (!args.containsKey(key)) return fallback;
        if (!(args.get(key) instanceof String value)) throw new IllegalArgumentException(key + " 必须是字符串");
        return value;
    }

    static long nonNegativeLong(Map<String, Object> args, String key, long fallback) {
        if (!args.containsKey(key)) return fallback;
        long value = integer(args.get(key), key);
        if (value < 0) throw new IllegalArgumentException(key + " 必须是非负整数");
        return value;
    }

    static OptionalLong positiveLong(Map<String, Object> args, String key) {
        if (!args.containsKey(key)) return OptionalLong.empty();
        long value = integer(args.get(key), key);
        if (value <= 0) throw new IllegalArgumentException(key + " 必须是正整数");
        return OptionalLong.of(value);
    }

    static int nonNegativeInt(Map<String, Object> args, String key, int fallback) {
        long value = nonNegativeLong(args, key, fallback);
        if (value > Integer.MAX_VALUE) throw new IllegalArgumentException(key + " 必须是 int 范围内的非负整数");
        return (int) value;
    }

    private static long integer(Object value, String key) {
        try {
            if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
                return ((Number) value).longValue();
            if (value instanceof BigInteger n) return n.longValueExact();
            if (value instanceof BigDecimal n) return n.longValueExact();
        } catch (ArithmeticException ignored) {
            throw new IllegalArgumentException(key + " 必须是 long 范围内的整数");
        }
        throw new IllegalArgumentException(key + " 必须是 long 范围内的整数，不能是字符串、小数或 null");
    }

    static Map<String, Object> integerProperty(String description, long minimum) {
        return Map.of("type", "integer", "description", description, "minimum", minimum);
    }

    static Map<String, Object> integerProperty(String description, long minimum, long defaultValue) {
        return Map.of("type", "integer", "description", description, "minimum", minimum, "default", defaultValue);
    }

    static Map<String, Object> schema(Map<String, Object> properties, String... required) {
        Map<String, Object> schema = ToolSupport.objectSchema(properties, required);
        schema.put("additionalProperties", false);
        return schema;
    }
}
