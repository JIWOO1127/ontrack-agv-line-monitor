package com.sfaas3.team3.fms.common;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * JSON 읽기·쓰기 도우미. Spring Boot 4 는 Jackson 3(`tools.jackson`)를 쓴다.
 * Jackson API 차이를 이 클래스 한 곳에 모아, 파서들이 버전 세부에 흩어지지 않게 한다.
 */
public final class JsonSupport {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private JsonSupport() {}

    /** @throws IllegalArgumentException JSON 문법 오류 */
    public static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("JSON 이 아님: " + e.getMessage(), e);
        }
    }

    /** 객체가 아니면(배열·값·null) 예외. */
    public static JsonNode readObject(String json) {
        JsonNode n = read(json);
        if (n == null || !n.isObject()) {
            throw new IllegalArgumentException("JSON 객체가 아니다");
        }
        return n;
    }

    public static ObjectNode newObject() {
        return MAPPER.createObjectNode();
    }

    public static boolean has(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v != null && !v.isNull();
    }

    /** 필수 문자열. 없거나 비어 있거나 문자열이 아니면 예외. */
    public static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isString() || v.asString().isBlank()) {
            throw new IllegalArgumentException(field + " 가 없거나 문자열이 아니다");
        }
        return v.asString();
    }

    /** 선택 문자열. 없거나 null 이거나 비어 있으면 null. */
    public static String textOrNull(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isString()) {
            throw new IllegalArgumentException(field + " 는 문자열이어야 한다");
        }
        return v.asString().isBlank() ? null : v.asString();
    }

    /** 필수 정수(소수·문자열 불가). */
    public static int integer(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToInt()) {
            throw new IllegalArgumentException(field + " 가 없거나 정수가 아니다");
        }
        return v.asInt();
    }

    public static long longValue(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToLong()) {
            throw new IllegalArgumentException(field + " 가 없거나 정수가 아니다");
        }
        return v.asLong();
    }

    /** 필수 숫자. */
    public static double number(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isNumber()) {
            throw new IllegalArgumentException(field + " 가 없거나 숫자가 아니다");
        }
        return v.asDouble();
    }

    public static boolean bool(JsonNode n, String field, boolean defaultValue) {
        JsonNode v = n.get(field);
        return v == null || !v.isBoolean() ? defaultValue : v.asBoolean();
    }
}
