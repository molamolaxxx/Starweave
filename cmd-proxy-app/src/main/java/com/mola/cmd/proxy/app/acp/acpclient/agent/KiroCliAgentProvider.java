package com.mola.cmd.proxy.app.acp.acpclient.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.List;

/**
 * Kiro CLI 的 AgentProvider 实现。
 * <p>
 * 封装 kiro-cli 特有的命令路径、参数和 MCP 配置文件约定。
 */
public class KiroCliAgentProvider implements AgentProvider {

    private static final String HOME = System.getProperty("user.home");
    private static final String[] DEFAULT_ARGS = {"acp"};

    private final String command;
    private final String[] args;

    public KiroCliAgentProvider() {
        this("kiro-cli", DEFAULT_ARGS);
    }

    public KiroCliAgentProvider(String command, String[] args) {
        this.command = command;
        this.args = args;
    }

    @Override
    public String getCommand() {
        return command;
    }

    @Override
    public String[] getArgs() {
        return args;
    }

    @Override
    public List<Path> getMcpConfigPaths(String workspacePath) {
        List<Path> paths = new ArrayList<>();
        // 用户级配置（低优先级）
        paths.add(Paths.get(HOME, ".kiro", "settings", "mcp.json"));
        // 工作目录级配置（高优先级）
        if (workspacePath != null && !workspacePath.trim().isEmpty()) {
            paths.add(Paths.get(workspacePath, ".kiro", "settings", "mcp.json"));
        }
        // 统一共享配置（.cmd-proxy/mcp.json）优先级最低，同名时优先 Kiro 自身配置。
        return appendSharedMcpConfigPaths(paths, workspacePath);
    }

    @Override
    public List<Path> getSkillPaths(String workspacePath, AcpRobotParam robotParam) {
        List<Path> paths = new ArrayList<>();
        paths.add(Paths.get(HOME, ".kiro", "skills"));
        if (workspacePath != null && !workspacePath.trim().isEmpty()) {
            paths.add(Paths.get(workspacePath, ".kiro", "skills"));
        }
        return paths;
    }

    @Override
    public String getName() {
        return "kiro-cli";
    }

    @Override
    public double extractContextUsage(JsonObject msg) {
        String method = getString(msg, "method");
        if ("_kiro.dev/metadata".equals(method)) {
            return readPercentage(getObject(msg, "params"), "contextUsagePercentage");
        }
        JsonObject kiro = getKiroSessionInfo(msg);
        return "context_usage".equals(getString(kiro, "kind")) ? readPercentage(kiro, "usagePercentage") : -1;
    }

    @Override
    public boolean supportsCompactionUpdates() {
        return true;
    }

    @Override
    public CompactionSignal detectCompactionSignal(JsonObject msg) {
        if ("session/update".equals(getString(msg, "method"))) {
            JsonObject update = getObject(getObject(msg, "params"), "update");
            if ("compaction_update".equals(getString(update, "sessionUpdate"))) {
                return compactionStatus(getString(update, "status"));
            }
            switch (getString(getKiroSessionInfo(msg), "kind")) {
                case "summarization_started": return CompactionSignal.STARTED;
                case "summarization_completed": return CompactionSignal.COMPLETED;
                case "summarization_failed": return CompactionSignal.FAILED;
                default: return CompactionSignal.NONE;
            }
        }
        if (!"_kiro.dev/compaction/status".equals(getString(msg, "method"))) {
            return CompactionSignal.NONE;
        }

        JsonObject params = getObject(msg, "params");
        // Kiro 的扩展文档只约定该 notification 用于报告压缩进度，未固定公开
        // payload schema。兼容已知的 status/state/phase/result 字段，并保留原始
        // notification 日志，方便在不同 CLI 版本中收紧判断。
        String status = firstNonEmpty(
                getCompactionStatus(params),
                getString(params, "state"),
                getString(params, "phase"),
                getString(params, "result"))
                .toLowerCase(java.util.Locale.ROOT);
        return compactionStatus(status);
    }

    private CompactionSignal compactionStatus(String status) {
        if ("started".equals(status) || "starting".equals(status)
                || "in_progress".equals(status) || "compacting".equals(status)) {
            return CompactionSignal.STARTED;
        }
        if ("completed".equals(status) || "complete".equals(status)
                || "success".equals(status) || "succeeded".equals(status)) {
            return CompactionSignal.COMPLETED;
        }
        if ("failed".equals(status) || "failure".equals(status)
                || "error".equals(status) || "cancelled".equals(status)) {
            return CompactionSignal.FAILED;
        }
        return CompactionSignal.NONE;
    }

    /**
     * Kiro CLI 既出现过字符串状态，也会发送 {"type":"started"} 形式的状态对象。
     */
    private String getCompactionStatus(JsonObject params) {
        if (params == null || !params.has("status") || params.get("status").isJsonNull()) {
            return "";
        }
        if (params.get("status").isJsonObject()) {
            return getString(params.getAsJsonObject("status"), "type");
        }
        return getString(params, "status");
    }

    private JsonObject getKiroSessionInfo(JsonObject msg) {
        if (!"session/update".equals(getString(msg, "method"))) return null;
        JsonObject update = getObject(getObject(msg, "params"), "update");
        return "session_info_update".equals(getString(update, "sessionUpdate"))
                ? getObject(getObject(update, "_meta"), "kiro") : null;
    }

    private JsonObject getObject(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private double readPercentage(JsonObject object, String key) {
        String value = getString(object, key);
        if (value.isEmpty()) return -1;
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    @Override
    public PermissionPolicy getPermissionPolicy(AcpRobotParam robotParam, JsonObject request) {
        PermissionPolicy policy = getPermissionPolicy(robotParam);
        JsonObject kiro = getObject(getObject(getObject(request, "params"), "_meta"), "kiro");
        // Kiro V3 requires an explicit scope and resource to persist consent.
        if (policy == PermissionPolicy.ALLOW_ALWAYS
                && ("v3".equals(configuredEngine(robotParam)) || getObject(kiro, "consent") != null)) {
            return PermissionPolicy.ALLOW_ONCE;
        }
        return policy;
    }

    private String getString(JsonObject object, String member) {
        return object != null && object.has(member) && object.get(member).isJsonPrimitive()
                ? object.get(member).getAsString() : "";
    }

    private String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private String configuredEngine(AcpRobotParam robotParam) {
        String value = robotParam == null ? null : robotParam.getKiroAgentEngine();
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public List<String> getExtraArgs(AcpRobotParam robotParam) {
        String engine = configuredEngine(robotParam);
        return "v2".equals(engine) || "v3".equals(engine)
                ? Arrays.asList("--agent-engine", engine) : Collections.emptyList();
    }

    @Override
    public Map<String, String> getInitialSessionConfigOptions(AcpRobotParam robotParam) {
        String model = robotParam == null ? null : robotParam.getModel();
        if ("v3".equals(configuredEngine(robotParam)) && model != null && !model.trim().isEmpty()) {
            return Collections.singletonMap("model", model);
        }
        return Collections.emptyMap();
    }

    @Override
    public String getInitialSessionModel(AcpRobotParam robotParam) {
        return robotParam == null || "v3".equals(configuredEngine(robotParam)) ? null : robotParam.getModel();
    }

    @Override
    public String getSessionCloseMethod() {
        return null;
    }

    @Override
    public boolean closeInputAfterSessionClose() {
        return true;
    }

    @Override
    public boolean isInformationalNotification(JsonObject message) {
        if (message.has("id")) return false;
        switch (getString(message, "method")) {
            case "_kiro/mcp/status":
            case "_kiro.dev/commands/available":
            case "_kiro.dev/mcp/server_initialized":
            case "_kiro.dev/subagent/list_update":
                return true;
            default:
                return false;
        }
    }
}
