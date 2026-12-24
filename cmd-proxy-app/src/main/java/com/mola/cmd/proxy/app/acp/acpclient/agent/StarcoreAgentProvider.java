package com.mola.cmd.proxy.app.acp.acpclient.agent;

import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.utils.CmdProxyHome;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public abstract class StarcoreAgentProvider implements AgentProvider {
    public boolean needsInlineImages() { return true; }
    public boolean supportsCompactionUpdates() { return true; }
    public String getSessionCloseMethod() { return "session/close"; }
    public boolean closeInputAfterSessionClose() { return true; }
    public String getSkillsRelativePath() { return ".agents/skills"; }
    public List<Path> getMcpConfigPaths(String workspace) { return appendSharedMcpConfigPaths(Collections.emptyList(), workspace); }
    public List<Path> getSkillPaths(String workspace, AcpRobotParam robot) {
        List<Path> paths = new ArrayList<>(); paths.add(agentHome(robot == null ? null : robot.runtimeSource()).resolve("skills"));
        if (workspace != null && !workspace.trim().isEmpty()) paths.add(Paths.get(workspace, ".agents", "skills"));
        return paths;
    }
    public static Path agentHome(AcpRobotParam robot) {
        String id = robot != null && robot.getEmbeddedPi() != null ? robot.getEmbeddedPi().getStateId() : null;
        if (id == null || id.trim().isEmpty()) {
            id = fallbackStateId(robot);
        }
        if (!id.matches("[a-zA-Z0-9_-]{1,80}")) throw new IllegalArgumentException("星核 stateId 无效");
        // Keep the original directory so StarCore can load existing sessions and skills.
        return CmdProxyHome.resolve("agents", id, "embedded-pi");
    }
    static String fallbackStateId(AcpRobotParam robot) {
        String seed = robot == null ? "default" : robot.getName() + "\n" + robot.getWorkDir();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder stateId = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                stateId.append(String.format("%02x", digest[i] & 0xff));
            }
            return stateId.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public CompactionSignal detectCompactionSignal(JsonObject message) {
        JsonObject update = update(message); if (update == null) return CompactionSignal.NONE;
        String status;
        if ("compaction_update".equals(text(update, "sessionUpdate"))) status = text(update, "status");
        else {
            JsonObject meta = update.has("_meta") && update.get("_meta").isJsonObject() ? update.getAsJsonObject("_meta") : null;
            if (meta == null || !meta.has("starweaveCompaction") || !meta.get("starweaveCompaction").isJsonObject()) return CompactionSignal.NONE;
            status = text(meta.getAsJsonObject("starweaveCompaction"), "status");
        }
        switch (status) {
            case "in_progress": return CompactionSignal.STARTED;
            case "completed": return CompactionSignal.COMPLETED;
            case "failed": case "cancelled": return CompactionSignal.FAILED;
            default: return CompactionSignal.NONE;
        }
    }
    public double extractContextUsage(JsonObject message) {
        JsonObject update = update(message);
        if (update == null || !"usage_update".equals(text(update, "sessionUpdate")) || !update.has("size") || !update.has("used")) return -1;
        double size = update.get("size").getAsDouble(); return size > 0 ? Math.min(100, update.get("used").getAsDouble() * 100 / size) : -1;
    }
    private static JsonObject update(JsonObject message) {
        if (message == null || !"session/update".equals(text(message, "method"))) return null;
        JsonObject params = message.has("params") && message.get("params").isJsonObject() ? message.getAsJsonObject("params") : null;
        return params != null && params.has("update") && params.get("update").isJsonObject() ? params.getAsJsonObject("update") : null;
    }
    private static String text(JsonObject value, String key) { return value.has(key) && value.get(key).isJsonPrimitive() ? value.get(key).getAsString() : ""; }
}
