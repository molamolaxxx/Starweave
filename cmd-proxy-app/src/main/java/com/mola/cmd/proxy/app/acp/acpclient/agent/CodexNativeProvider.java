package com.mola.cmd.proxy.app.acp.acpclient.agent;

import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.codex.CodexAppServerTransport;
import com.mola.cmd.proxy.app.acp.acpclient.codex.CodexRpc;
import com.mola.cmd.proxy.app.acp.acpclient.model.AgentModelCatalog;
import com.mola.cmd.proxy.app.acp.common.PathResolver;
import com.mola.starweave.agent.transport.TransportProcess;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Shares Codex Home, skills, MCP and event conventions with the legacy provider only. */
public final class CodexNativeProvider extends CodexAcpProvider {
    private static final NpmProviderRuntimeManager RUNTIME = NpmProviderRuntimeManager.getInstance();

    @Override public String getName() { return "codex"; }
    @Override public String getCommand() { return "codex"; }
    @Override public String[] getArgs() { return new String[]{"app-server"}; }
    @Override public boolean hasFallbackCommand() { return false; }
    @Override public boolean closeInputAfterSessionClose() { return true; }
    @Override public boolean waitsForLoginCompletion() { return true; }
    @Override public boolean acceptsLocalMedia() { return true; }
    @Override public PermissionPolicy getPermissionPolicy(AcpRobotParam robot) {
        return PermissionPolicy.fromString(robot == null ? null : robot.getPermissionPolicy(), PermissionPolicy.REJECT);
    }

    @Override public void prepareLaunch(AcpRobotParam robot, Map<String,String> env) throws IOException {
        if (!useSystem(robot,env)) RUNTIME.prepareLaunch(AgentProviderType.CODEX, robot, env);
    }

    @Override public RuntimeLease prepareRuntimeLaunch(AcpRobotParam robot, Map<String,String> env)
            throws IOException {
        if (useSystem(robot,env)) return RuntimeLease.NONE;
        return RUNTIME.prepareRuntimeLaunch(AgentProviderType.CODEX, robot, env);
    }

    private static boolean useSystem(AcpRobotParam robot, Map<String,String> env) throws IOException {
        if (robot == null || !"system".equals(robot.getProviderVersion())) return false;
        String executable = File.separatorChar == '\\' ? "codex.exe" : "codex";
        for (String directory : env.getOrDefault("PATH","").split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            Path dir = Paths.get(directory);
            if (!dir.isAbsolute()) continue;
            Path candidate = dir.resolve(executable);
            if (!Files.isRegularFile(candidate) || !Files.isExecutable(candidate)) continue;
            Path binary = candidate.toRealPath();
            // Resolve npm's symlink directly to its platform binary when possible.
            if (binary.endsWith("codex.js") && binary.getParent().endsWith("bin")) {
                Path packageRoot = binary.getParent().getParent();
                Path platform = nativeBinary(packageRoot.resolve("node_modules"));
                if (!Files.isRegularFile(platform)) platform = nativeBinary(packageRoot.getParent().getParent());
                if (!Files.isExecutable(platform)) continue;
                binary = platform;
            }
            env.put(NpmProviderRuntimeManager.ENV_EXECUTABLE,binary.toString());
            env.put(NpmProviderRuntimeManager.ENV_VERSION,"system");
            return true;
        }
        throw new IOException("系统 PATH 中没有可执行的 Codex CLI");
    }

    static Path nativeBinary(Path modules) throws IOException {
        String pkg = NpmProviderRuntimeManager.requiredCodexPlatformPackage();
        String arch = pkg.endsWith("-arm64") ? "aarch64" : "x86_64";
        boolean windows = pkg.contains("-win32-");
        String os = windows ? "-pc-windows-msvc" : pkg.contains("-darwin-") ? "-apple-darwin" : "-unknown-linux-musl";
        Path vendor = modules.resolve(pkg).resolve("vendor").resolve(arch + os);
        String exe = windows ? "codex.exe" : "codex";
        Path bin = vendor.resolve("bin").resolve(exe);
        return Files.isRegularFile(bin) ? bin : vendor.resolve("codex").resolve(exe);
    }

    @Override public Map<String,String> getExtraEnv(AcpRobotParam robot) {
        Map<String,String> env = super.getExtraEnv(robot);
        env.remove("INITIAL_AGENT_MODE");
        if (robot != null && robot.getApiKey() != null && !robot.getApiKey().trim().isEmpty()) {
            env.remove("CODEX_API_KEY");
            env.remove("OPENAI_API_KEY");
        }
        return env;
    }

    @Override public Process startPreparedProcess(ProcessBuilder builder, String workspace, AcpRobotParam robot)
            throws IOException {
        if (workspace != null) builder.directory(new File(workspace));
        return new TransportProcess(new CodexAppServerTransport(builder, getPermissionPolicy(robot),
                robot == null ? null : robot.getApiKey()));
    }

    public static List<AgentModelCatalog.ModelEntry> discover(JSONObject request) throws IOException {
        return probe(request, null);
    }

    public static JSONObject testConnection(JSONObject request) throws IOException {
        JSONObject status = new JSONObject();
        status.put("choices",probe(request,status).size());
        return status;
    }

    private static List<AgentModelCatalog.ModelEntry> probe(JSONObject request, JSONObject status) throws IOException {
        CodexNativeProvider provider = new CodexNativeProvider();
        AcpRobotParam robot = new AcpRobotParam();
        robot.setProviderVersion(request.getString("providerVersion"));
        robot.setCodexHome(request.getString("codexHome"));
        robot.setApiKey(request.getString("apiKey"));
        ProcessBuilder pb = new ProcessBuilder();
        Map<String,String> env = pb.environment();
        env.put("PATH", PathResolver.enrichPath(System.getProperty("user.home"), env.getOrDefault("PATH","")));
        env.putAll(provider.getExtraEnv(robot));
        if (request.getBooleanValue("proxyEnabled")) {
            String proxy = request.getString("httpProxy");
            if (proxy != null && !proxy.trim().isEmpty()) {
                if (!proxy.contains("://")) proxy = "http://" + proxy;
                for (String key : Arrays.asList("HTTP_PROXY","HTTPS_PROXY","http_proxy","https_proxy")) env.put(key, proxy);
            }
        }
        String cwd = request.getString("workDir");
        if (cwd != null && new File(cwd).isDirectory()) pb.directory(new File(cwd));
        // Opening the model picker must not start a background install.
        String version = robot.getProviderVersion();
        if (version != null && !version.isEmpty() && !"system".equals(version) && !RUNTIME.status(AgentProviderType.CODEX).getInstalledVersions().contains(version))
            throw new IOException("请先安装所选 Codex CLI 版本");
        try (RuntimeLease ignored = provider.prepareRuntimeLaunch(robot, env)) {
            pb.command(provider.getCommand(robot, env), "app-server");
            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
            try (CodexRpc rpc = new CodexRpc(pb, event -> {}, robot.getApiKey())) {
                rpc.initialize();
                if (status != null) status.put("account",rpc.accountType());
                return rpc.models().entries();
            }
        }
    }
}
