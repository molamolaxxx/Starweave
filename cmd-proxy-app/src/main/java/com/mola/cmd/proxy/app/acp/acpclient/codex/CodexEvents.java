package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;
import java.util.*;
import static com.mola.cmd.proxy.app.acp.acpclient.codex.Json.*;

/** State belongs to a single turn. Do not replay text already delivered by a delta. */
final class CodexEvents {
    private final Set<String> streamed = new HashSet<>();
    private final Map<String,JsonObject> tools = new LinkedHashMap<>();
    private final Set<String> completedTools = new HashSet<>();
    private final Set<String> terminalOutput = new HashSet<>();

    // Interruption and process failure can end a turn without item/completed.
    void finishTools(java.util.function.Consumer<JsonObject> publish) {
        for (JsonObject update : tools.values()) {
            JsonObject end = update.deepCopy();
            end.addProperty("sessionUpdate","tool_call_update");
            end.addProperty("status","failed");
            if ("exec_command".equals(str(end,"name"))) terminalExit(end,JsonNull.INSTANCE);
            publish.accept(end);
        }
        tools.clear();
    }
    private boolean compacting;
    private boolean compacted;

    boolean compacting() { return compacting; }

    JsonObject update(String method, JsonObject p) {
        String id = str(p,"itemId");
        switch (method) {
            case "item/agentMessage/delta":
                if (str(p,"delta").isEmpty()) return null;
                streamed.add(id);
                return text("agent_message_chunk",str(p,"delta"));
            case "item/reasoning/summaryTextDelta":
                return text("agent_thought_chunk",str(p,"delta"));
            case "thread/tokenUsage/updated":
                JsonObject usage = child(p,"tokenUsage");
                return obj("sessionUpdate","usage_update","used",child(usage,"last").get("totalTokens"),
                        "size",usage.get("modelContextWindow"));
            case "thread/compacted":
                return compaction(true);
            case "item/started":
            case "item/completed":
                return item(child(p,"item"),method.endsWith("completed"));
            case "item/fileChange/patchUpdated":
                JsonObject patch = obj("id",id,"type","fileChange","changes",array(p,"changes"));
                JsonObject change = item(patch,false);
                if (change == null) return null;
                change.addProperty("sessionUpdate","tool_call_update");
                return change;
            case "item/commandExecution/outputDelta":
            case "item/fileChange/outputDelta":
            case "item/mcpToolCall/progress":
                JsonObject original = tools.get(id);
                if (original == null) return null;
                String delta = str(p,"delta") + str(p,"message");
                JsonObject meta = child(original,"_meta").deepCopy();
                if ("item/commandExecution/outputDelta".equals(method) && !delta.isEmpty()) {
                    terminalOutput.add(id);
                    meta.add("terminal_output_delta",obj("data",delta,"terminal_id",id));
                }
                return obj("sessionUpdate","tool_call_update","toolCallId",id,"title",original.get("title"),
                        "kind",original.get("kind"),"_meta",meta,"status","in_progress",
                        "rawOutput",obj("delta",delta),"content",content(delta));
            default: return null;
        }
    }

    private JsonObject compaction(boolean done) {
        if (done && compacted || !done && compacting) return null;
        compacting = !done;
        compacted = done;
        return obj("sessionUpdate","compaction_update","status",done ? "completed" : "in_progress");
    }

    private JsonObject item(JsonObject item, boolean done) {
        String type = str(item,"type"), id = str(item,"id");
        if ("agentMessage".equals(type)) {
            return done && streamed.add(id) ? text("agent_message_chunk",str(item,"text")) : null;
        }
        if ("contextCompaction".equals(type)) return compaction(done);
        if (completedTools.contains(id)) return null;
        JsonObject saved = tools.get(id);
        JsonObject update = saved == null ? obj("toolCallId",id,"kind","other") : saved.deepCopy();
        JsonObject output = obj();
        switch (type) {
            case "commandExecution":
                if (saved == null || item.has("command")) command(update,item);
                output = obj("output",item.get("aggregatedOutput"),"exitCode",item.get("exitCode"),"exit_code",item.get("exitCode"));
                if (done) {
                    String aggregate = str(item,"aggregatedOutput");
                    if (!aggregate.isEmpty()) {
                        update.add("content",content(aggregate));
                        if (!terminalOutput.remove(id)) child(update,"_meta").add("terminal_output_delta",
                                obj("data",aggregate,"terminal_id",id));
                    }
                    terminalExit(update,item.get("exitCode"));
                }
                break;
            case "fileChange":
                if (saved == null || array(item,"changes").size() > 0) files(update,array(item,"changes"));
                output.add("changes",array(child(update,"rawInput"),"changes"));
                break;
            case "mcpToolCall":
                if (saved == null || item.has("server")) {
                    update.addProperty("title",str(item,"server") + ": " + str(item,"tool"));
                    update.add("rawInput",obj("server",item.get("server"),"tool",item.get("tool"),"arguments",item.get("arguments")));
                    update.addProperty("kind","execute");
                    update.add("_meta",obj("is_mcp_tool_call",true,"server",item.get("server"),"tool",item.get("tool")));
                }
                output = obj("result",item.get("result"),"error",item.get("error"));
                break;
            case "webSearch":
                update.addProperty("kind","search");
                update.addProperty("title",searchTitle(item));
                update.add("rawInput",item.deepCopy());
                break;
            case "dynamicToolCall":
                update.addProperty("title",str(item,"tool"));
                update.add("rawInput",child(item,"arguments"));
                output.add("contentItems",array(item,"contentItems"));
                break;
            case "subAgentActivity":
                String path = str(item,"agentPath");
                String name = path.substring(path.lastIndexOf('/') + 1);
                String kind = str(item,"kind");
                String verb = "started".equals(kind) ? "Start" : "interacted".equals(kind) ? "Interact with"
                        : "interrupted".equals(kind) ? "Interrupt" : "Complete";
                update.addProperty("title",verb + " subagent " + name);
                update.add("rawInput",obj("agentThreadId",item.get("agentThreadId"),"agentPath",path,"activityKind",kind));
                break;
            case "collabAgentToolCall":
                update.addProperty("title",str(item,"tool"));
                update.add("rawInput",item.deepCopy());
                output.add("agentsStates",child(item,"agentsStates"));
                break;
            case "imageView":
                update.addProperty("name","view_image");
                update.addProperty("title","View Image " + str(item,"path"));
                JsonArray locations = new JsonArray();
                locations.add(obj("path",item.get("path")));
                update.add("locations",locations);
                JsonArray links = new JsonArray();
                links.add(obj("type","content","content",obj("type","resource_link","name",item.get("path"),"uri",item.get("path"))));
                update.add("content",links);
                done = true;
                update.addProperty("kind","read");
                update.add("rawInput",obj("path",item.get("path")));
                break;
            case "imageGeneration": update.addProperty("title","Image generation"); break;
            default: return null;
        }
        String status = str(item,"status");
        boolean failed = "failed".equals(status) || "declined".equals(status) || "cancelled".equals(status)
                || "false".equals(str(item,"success")) || "true".equals(str(child(item,"result"),"isError"));
        update.addProperty("sessionUpdate",saved != null ? "tool_call_update" : "tool_call");
        update.addProperty("status",done ? (failed ? "failed" : "completed") : "in_progress");
        if (done) {
            completedTools.add(id);
            tools.remove(id);
            if (item.has("error")) output.add("error",item.get("error"));
            update.add("rawOutput",output);
        } else tools.put(id,update);
        return update;
    }

    private static String searchTitle(JsonObject item) {
        JsonObject action = child(item,"action");
        String url = str(action,"url"), pattern = str(action,"pattern");
        switch (str(action,"type")) {
            case "openPage": return url.isEmpty() ? "Open page" : "Open page: " + url;
            case "findInPage": return "Find in page" + (pattern.isEmpty() ? "" : " for '" + pattern + "'")
                    + (url.isEmpty() ? "" : " in " + url);
            case "other": return "Web search";
            default:
                String query = str(action,"query");
                if (query.isEmpty()) {
                    StringJoiner queries = new StringJoiner(", ");
                    for (JsonElement q : array(action,"queries"))
                        if (q.isJsonPrimitive() && !q.getAsString().isEmpty()) queries.add(q.getAsString());
                    query = queries.toString();
                }
                if (query.isEmpty()) query = str(item,"query");
                return query.isEmpty() ? "Web search" : "Web search: " + query;
        }
    }

    private static void terminalExit(JsonObject update, JsonElement code) {
        child(update,"_meta").add("terminal_exit",obj("terminal_id",update.get("toolCallId"),
                "exit_code",code == null ? JsonNull.INSTANCE : code,"signal",JsonNull.INSTANCE));
    }

    private static void command(JsonObject update, JsonObject item) {
        String title = str(item,"command"), kind = "execute";
        JsonArray actions = array(item,"commandActions");
        if (actions.size() == 1) {
            JsonObject action = actions.get(0).getAsJsonObject();
            if (!str(action,"command").isEmpty()) title = str(action,"command");
            String path = str(action,"path");
            switch (str(action,"type")) {
                case "read": kind = "read"; title = "Read file '" + path + "'"; break;
                case "listFiles": kind = "read"; title = path.isEmpty() ? "List files" : "List files in '" + path + "'"; break;
                case "search": kind = "search"; title = "Search " + str(action,"query") + " " + path; break;
                default: break;
            }
            if (!path.isEmpty()) {
                JsonArray locations = new JsonArray();
                locations.add(obj("path",path));
                update.add("locations",locations);
            }
        }
        update.addProperty("kind",kind);
        update.addProperty("title",title);
        String command = actions.size() == 1 ? str(actions.get(0).getAsJsonObject(),"command") : "";
        update.add("rawInput",obj("command",command.isEmpty() ? str(item,"command") : command,
                "cwd",item.get("cwd"),"commandActions",actions));
        update.addProperty("name","exec_command");
        JsonElement id = update.get("toolCallId");
        update.add("_meta",obj("terminal_info",obj("terminal_id",id,"cwd",item.get("cwd"))));
        JsonArray terminal = new JsonArray();
        terminal.add(obj("type","terminal","terminalId",id));
        update.add("content",terminal);
    }

    private static void files(JsonObject update, JsonArray changes) {
        JsonArray locations = new JsonArray(), content = new JsonArray();
        for (JsonElement e : changes) {
            JsonObject change = e.getAsJsonObject(), kind = child(change,"kind");
            String path = str(change,"path"), diff = str(change,"diff"), move = str(kind,"move_path");
            locations.add(obj("path",path));
            if (!move.isEmpty()) locations.add(obj("path",move));
            // The protocol supplies a unified patch for edits. Avoid reading unrelated local files.
            if ("update".equals(str(kind,"type"))) content.add(block(diff));
            else content.add(obj("type","diff","path",path,
                    "oldText","delete".equals(str(kind,"type")) ? diff : JsonNull.INSTANCE,
                    "newText","add".equals(str(kind,"type")) ? diff : ""));
        }
        update.addProperty("title","Editing files");
        update.addProperty("kind","edit");
        update.add("rawInput",obj("changes",changes));
        update.add("locations",locations);
        update.add("content",content);
    }

    private static JsonObject block(String value) {
        return obj("type","content","content",obj("type","text","text",value));
    }

    private static JsonArray content(String value) {
        JsonArray blocks = new JsonArray();
        blocks.add(block(value));
        return blocks;
    }

    static JsonObject text(String type, String value) {
        return obj("sessionUpdate",type,"content",obj("type","text","text",value));
    }
}
