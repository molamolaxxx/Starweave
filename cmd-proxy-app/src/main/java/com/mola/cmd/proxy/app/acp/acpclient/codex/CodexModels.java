package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.model.AgentModelCatalog;
import java.util.*;
import static com.mola.cmd.proxy.app.acp.acpclient.codex.Json.*;

public final class CodexModels {
    private final Map<String,JsonObject> models = new LinkedHashMap<>();

    void add(JsonArray data) {
        for (JsonElement e : data) {
            JsonObject model = e.getAsJsonObject();
            String id = str(model, "id");
            if (id.isEmpty()) id = str(model, "model");
            if (!id.isEmpty()) models.put(id, model);
        }
    }

    String defaultModel() {
        for (Map.Entry<String,JsonObject> entry : models.entrySet()) {
            if ("true".equals(str(entry.getValue(),"isDefault"))) return entry.getKey();
        }
        return "";
    }

    boolean supports(String id, String modality) {
        JsonObject model = models.get(id);
        if (model == null) {
            for (JsonObject m : models.values()) if (id.equals(str(m,"model"))) model = m;
        }
        if (model == null || !model.has("inputModalities")) return "image".equals(modality);
        return array(model,"inputModalities").contains(new JsonPrimitive(modality));
    }

    public List<AgentModelCatalog.ModelEntry> entries() {
        List<AgentModelCatalog.ModelEntry> result = new ArrayList<>();
        models.forEach((id, model) -> {
            String name = str(model, "displayName");
            if (name.isEmpty()) name = id;
            result.add(new AgentModelCatalog.ModelEntry(id, name));
            for (JsonElement option : array(model, "supportedReasoningEfforts")) {
                String effort = str(option.getAsJsonObject(), "reasoningEffort");
                if (!effort.isEmpty()) result.add(new AgentModelCatalog.ModelEntry(
                        id + "[" + effort + "]", name + " · " + effort));
            }
        });
        return result;
    }

    JsonObject choices(String current) {
        JsonArray available = new JsonArray();
        for (AgentModelCatalog.ModelEntry e : entries()) available.add(obj("modelId",e.id,"name",e.name));
        return obj("currentModelId",current,"availableModels",available);
    }
}
