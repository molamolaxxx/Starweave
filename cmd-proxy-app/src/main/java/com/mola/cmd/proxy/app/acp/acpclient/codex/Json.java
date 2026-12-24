package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;

final class Json {
    private Json() {}
    static JsonObject obj(Object... pairs) {
        JsonObject out = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            String key = (String) pairs[i];
            Object value = pairs[i+1];
            if (value instanceof JsonElement) out.add(key, (JsonElement)value);
            else if (value instanceof Number) out.addProperty(key, (Number)value);
            else if (value instanceof Boolean) out.addProperty(key, (Boolean)value);
            else if (value != null) out.addProperty(key, (String)value);
        }
        return out;
    }
    static JsonObject child(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : new JsonObject();
    }
    static JsonArray array(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : new JsonArray();
    }
    static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }
}
