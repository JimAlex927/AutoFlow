package com.auto.master.agent;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;

/** Strictly parse one action. Never extract a convenient object from prose or a batch. */
final class AgentJsonProtocol {
    private AgentJsonProtocol() {}
    static JsonObject object(String text) throws Exception {
        if (text == null || text.length() > 32768) throw new IllegalArgumentException();
        JsonReader reader = new JsonReader(new StringReader(text));
        reader.setLenient(false);
        JsonElement value = read(reader, 0);
        if (!value.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException();
        return value.getAsJsonObject();
    }
    private static JsonElement read(JsonReader reader, int depth) throws Exception {
        if (depth > 16) throw new IllegalArgumentException();
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                JsonObject object = new JsonObject(); Set<String> keys = new HashSet<>();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (!keys.add(name)) throw new IllegalArgumentException();
                    object.add(name, read(reader, depth + 1));
                }
                reader.endObject(); return object;
            case BEGIN_ARRAY:
                JsonArray array = new JsonArray(); reader.beginArray();
                while (reader.hasNext()) array.add(read(reader, depth + 1));
                reader.endArray(); return array;
            case STRING: return new JsonPrimitive(reader.nextString());
            case NUMBER: return new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
            case NULL: reader.nextNull(); return JsonNull.INSTANCE;
            default: throw new IllegalArgumentException();
        }
    }
    static AgentEngine.Action action(String text) throws Exception {
        String answer = text.trim();
        if (answer.startsWith("```")) {
            if (!answer.endsWith("```")) throw new IllegalArgumentException();
            answer = answer.replaceFirst("^```(?:json)?\\s*", "");
            answer = answer.substring(0, answer.length() - 3).trim();
        }
        JsonObject object = object(answer);
        Set<String> strings = new HashSet<>(java.util.Arrays.asList("tool", "observation_id", "element_id", "package_name",
                "text", "summary", "reason_code", "target", "memory"));
        for (String key : object.keySet()) {
            JsonElement value = object.get(key);
            if (!strings.contains(key) && !java.util.Arrays.asList("x", "y", "end_x", "end_y", "duration_ms", "result").contains(key)) {
                throw new IllegalArgumentException();
            }
            if (value.isJsonNull()) continue;
            if (strings.contains(key)) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
            } else if (java.util.Arrays.asList("x", "y", "end_x", "end_y", "duration_ms").contains(key)) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException();
                if ("duration_ms".equals(key)) value.getAsBigDecimal().intValueExact();
            } else if (!"result".equals(key) || !value.isJsonObject()) throw new IllegalArgumentException();
        }
        if (!object.has("tool") || object.get("tool").isJsonNull()
                || !object.has("observation_id") || object.get("observation_id").isJsonNull()) throw new IllegalArgumentException();
        return new Gson().fromJson(object, AgentEngine.Action.class);
    }
}
