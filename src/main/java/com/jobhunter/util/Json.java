package com.jobhunter.util;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Small, forgiving helpers over Jackson 3 trees: missing or odd fields never throw. */
public final class Json {

    public static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private Json() {}

    public static JsonNode parse(String text) {
        if (text == null || text.isBlank()) return MAPPER.missingNode();
        return MAPPER.readTree(text);
    }

    /** Follows a path of field names; returns a missing node when anything is absent. */
    public static JsonNode at(JsonNode node, String... path) {
        JsonNode cur = node == null ? MAPPER.missingNode() : node;
        for (String p : path) cur = cur.path(p);
        return cur;
    }

    /** Text of a scalar value at the path, or "" for missing / null / objects / arrays. */
    public static String str(JsonNode node, String... path) {
        JsonNode n = at(node, path);
        if (n == null || n.isMissingNode() || n.isNull() || n.isContainer()) return "";
        return n.asString("");
    }

    /** Number at the path (decimals are truncated), or null when absent or not a number. Never throws. */
    public static Long num(JsonNode node, String... path) {
        JsonNode n = at(node, path);
        if (n == null || n.isMissingNode() || n.isNull() || n.isContainer()) return null;
        if (n.isNumber()) {
            // Jackson 3's longValue() throws for integers too big for a long: those are no usable number here
            if (n.isIntegralNumber()) return n.canConvertToLong() ? n.longValue() : null;
            // and it refuses fractions such as 52000.5, so go through double for those (truncated, as always);
            // a fraction outside the long range (or not finite) is no usable number either
            double d = n.doubleValue(Double.NaN);
            return Double.isFinite(d) && d >= -0x1p63 && d < 0x1p63 ? (Long) (long) d : null;
        }
        String s = n.asString("").trim();
        if (s.matches("-?\\d{1,18}")) return Long.parseLong(s);
        if (s.matches("-?\\d{1,15}\\.\\d+")) return (long) Double.parseDouble(s);
        return null;
    }

    public static boolean bool(JsonNode node, String... path) {
        JsonNode n = at(node, path);
        if (n == null || n.isMissingNode() || n.isNull()) return false;
        if (n.isBoolean()) return n.booleanValue();
        return "true".equalsIgnoreCase(n.isContainer() ? "" : n.asString(""));
    }

    /** Elements of an array at the path (empty list when not an array). */
    public static List<JsonNode> list(JsonNode node, String... path) {
        JsonNode n = at(node, path);
        List<JsonNode> out = new ArrayList<>();
        if (n != null && n.isArray()) for (JsonNode e : n.values()) out.add(e);
        return out;
    }

    /** First non-blank text among several paths given as "a.b.c". */
    public static String firstStr(JsonNode node, String... dottedPaths) {
        for (String p : dottedPaths) {
            String v = str(node, p.split("\\."));
            if (!v.isBlank()) return v;
        }
        return "";
    }

    public static String write(Object o) {
        return MAPPER.writeValueAsString(o);
    }
}
