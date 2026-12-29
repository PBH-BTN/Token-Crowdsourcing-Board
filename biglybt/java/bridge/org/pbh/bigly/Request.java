package org.pbh.bigly;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import static org.pbh.bigly.Problem.require;

record Request(JsonObject body) {
    private static String string(String name, JsonElement e) {
        require(e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString(), "Expected string: " + name);
        return e.getAsString();
    }

    String text(String name) { return string(name, body.get(name)); }

    String nonBlank(String name) {
        var value = text(name);
        require(!value.isBlank(), "Expected non-empty string: " + name);
        return value;
    }

    boolean flag(String name) {
        if (!body.has(name)) return false;
        var value = body.get(name);
        require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean(), "Expected boolean: " + name);
        return value.getAsBoolean();
    }

    long number(String name, long fallback, long min, long max) {
        long value = fallback;
        if (body.has(name)) {
            var e = body.get(name);
            require(e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber(), "Expected number: " + name);
            try {
                value = e.getAsBigDecimal().longValueExact();
            } catch (ArithmeticException | NumberFormatException ex) {
                throw new Problem(400, "INVALID_ARGUMENT", "Invalid integer: " + name);
            }
        }
        require(min <= value && value <= max, "Out of range: " + name);
        return value;
    }

    List<String> strings(String name) {
        var array = body.get(name);
        require(array != null && array.isJsonArray(), "Expected array: " + name);
        var strings = new ArrayList<String>();
        for (var item : array.getAsJsonArray()) strings.add(string(name, item));
        return strings;
    }

    String hash(String field) {
        var hex = text(field);
        require(hex.matches("[0-9A-Fa-f]{40}"), "Expected 40 hex digits: " + field);
        return hex.toUpperCase(Locale.ROOT);
    }

    String hash() { return hash("hash"); }

    private static byte[] binary(String encoded, int max) {
        try {
            var bytes = Base64.getDecoder().decode(encoded);
            require(bytes.length >= 1 && bytes.length <= max, "Expected 1–" + max + " bytes");
            require(Base64.getEncoder().encodeToString(bytes).equals(encoded), "Expected padded Base64");
            return bytes;
        } catch (IllegalArgumentException e) {
            throw new Problem(400, "INVALID_ARGUMENT", "Invalid Base64");
        }
    }

    byte[] key() { return binary(text("key"), 4096); }

    List<byte[]> values() {
        var list = strings("values");
        require(!list.isEmpty() && list.size() <= 64, "Expected 1–64 values");
        require(list.size() == 1 || !flag("anonymous"), "Multi-value records cannot use anonymous");
        return list.stream().map(value -> binary(value, list.size() == 1 ? 509 : 508)).toList();
    }

    int timeoutMs() { return (int) number("timeoutMs", 30_000, 1, 180_000); }
}
