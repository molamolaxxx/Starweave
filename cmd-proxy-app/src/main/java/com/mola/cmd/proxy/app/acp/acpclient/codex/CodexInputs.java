package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import static com.mola.cmd.proxy.app.acp.acpclient.codex.Json.*;

final class CodexInputs {
    private CodexInputs() {}

    static JsonObject mcp(JsonArray servers) throws IOException {
        JsonObject result = new JsonObject();
        for (JsonElement entry : servers) {
            JsonObject s = entry.getAsJsonObject();
            String name = str(s,"name");
            if (name.isEmpty() || result.has(name)) throw new IOException("Missing or duplicate MCP name: " + name);
            if (s.has("url")) {
                result.add(name, obj("url",str(s,"url"),"http_headers",named(array(s,"headers"))));
            } else if (s.has("command")) {
                result.add(name, obj("command",str(s,"command"),"args",array(s,"args"),"env",named(array(s,"env"))));
            } else throw new IOException("Unsupported MCP transport: " + name);
        }
        return result;
    }

    private static JsonObject named(JsonArray items) {
        JsonObject result = new JsonObject();
        for (JsonElement e : items) {
            JsonObject pair = e.getAsJsonObject();
            result.addProperty(str(pair,"name"), str(pair,"value"));
        }
        return result;
    }

    static JsonArray prompt(JsonArray blocks, CodexModels models, String model) throws IOException {
        JsonArray input = new JsonArray();
        for (JsonElement element : blocks) {
            JsonObject block = element.getAsJsonObject();
            String type = str(block,"type");
            if ("text".equals(type)) {
                input.add(obj("type","text","text",str(block,"text"),"text_elements",new JsonArray()));
                continue;
            }
            boolean audio = "localAudio".equals(type) || "audio".equals(type);
            if (!audio && !"localImage".equals(type) && !"image".equals(type))
                throw new IOException("Unsupported input: " + type);
            if (!models.supports(model, audio ? "audio" : "image")) {
                input.add(obj("type","text","text","[当前 CLI 或模型 " + model + " 未声明"
                        + (audio ? "音频" : "图片") + "能力，仅提供附件路径，请明确告知用户。]"));
                continue;
            }
            if (type.startsWith("local")) {
                Path file = Paths.get(str(block,"path"));
                if (!file.isAbsolute() || !Files.isRegularFile(file) || !Files.isReadable(file))
                    throw new IOException("无法读取附件: " + file);
                input.add(obj("type",type,"path",file.toString()));
            } else {
                input.add(obj("type",type,"url","data:" + str(block,"mimeType") + ";base64," + str(block,"data")));
            }
        }
        return input;
    }
}
