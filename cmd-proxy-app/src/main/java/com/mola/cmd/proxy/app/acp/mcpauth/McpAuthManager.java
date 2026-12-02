package com.mola.cmd.proxy.app.acp.mcpauth;

import com.alibaba.fastjson.JSON;
import com.mola.cmd.proxy.app.utils.ConfigVersion;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.mola.cmd.proxy.app.utils.CmdProxyHome;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Authoritative channel-neutral runtime and persisted policy state for MCP authorization. */
public final class McpAuthManager {
    public static final String AUTH_SESSION_HEADER = "X-Cmd-Proxy-Auth-Session-Id";
    public static final String AUTH_BASE_URL_HEADER = "X-Cmd-Proxy-Auth-Base-Url";
    public static final String AUTH_SESSION_ENV = "CMD_PROXY_AUTH_SESSION_ID";
    public static final String AUTH_BASE_URL_ENV = "CMD_PROXY_AUTH_BASE_URL";
    public static final String HARNESS_SERVER_ID = "acp-harness-runtime";
    public static final String TASK_SERVER_ID = "starweave-tasks";
    private static final long BINDING_TTL_MS = 30L * 60L * 1000L;
    private static final McpAuthManager INSTANCE =
            new McpAuthManager(CmdProxyHome.resolve("mcpAuthConfig.json"));

    private final SecureRandom random = new SecureRandom();
    private final Path configPath;
    private final Object configLock = new Object();
    private final ConcurrentHashMap<String, String> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ActivePrincipal> activePrincipals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> principalExpectedTurns = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Registration> registrations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Registration> builtInServers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JSONArray> knownTools = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Policy> policies = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, KnownPrincipal> knownPrincipals = new ConcurrentHashMap<>();
    private volatile String baseUrl = "";

    public static McpAuthManager getInstance() { return INSTANCE; }

    McpAuthManager(Path configPath) {
        this.configPath = configPath;
        load();
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = clean(baseUrl);
    }

    public String getBaseUrl() { return baseUrl; }

    public void clearBaseUrl(String expectedBaseUrl) {
        String expected = clean(expectedBaseUrl);
        if (baseUrl.equals(expected)) baseUrl = "";
    }

    public String createSession(String clientIdentity) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.put(id, clean(clientIdentity));
        return id;
    }

    public void removeSession(String authSessionId) {
        sessions.remove(authSessionId);
        activePrincipals.remove(authSessionId);
        principalExpectedTurns.remove(authSessionId);
        registrations.keySet().removeIf(key -> key.startsWith(authSessionId + "\n"));
    }

    public void bind(String authSessionId, AuthPrincipalContext context, String turnId) {
        if (context == null) { clearBinding(authSessionId); return; }
        long now = System.currentTimeMillis();
        activePrincipals.put(authSessionId, new ActivePrincipal(
                context.getPrincipalId(), context.getDisplayName(), context.getSourceType(),
                context.getSourceId(), clean(turnId), now, now + BINDING_TTL_MS));
        principalExpectedTurns.put(authSessionId, clean(turnId));
    }

    public void unbind(String authSessionId, String turnId) {
        ActivePrincipal current = activePrincipals.get(authSessionId);
        if (current != null && current.turnId.equals(clean(turnId))) {
            activePrincipals.remove(authSessionId, current);
        }
        principalExpectedTurns.remove(authSessionId, clean(turnId));
    }

    public void clearBinding(String authSessionId) {
        activePrincipals.remove(authSessionId);
        principalExpectedTurns.remove(authSessionId);
    }

    public void recordPrincipal(AuthPrincipalContext context, String messagePreview) {
        if (context == null) return;
        String id = clean(context.getPrincipalId());
        if (id.isEmpty()) return;
        long now = System.currentTimeMillis();
        knownPrincipals.compute(id, (ignored, old) -> old == null
                ? new KnownPrincipal(id, clean(context.getDisplayName()), context.getSourceType(),
                        context.getSourceId(), now, now, clean(messagePreview))
                : old.seen(clean(context.getDisplayName()), context.getSourceType(),
                        context.getSourceId(), now, clean(messagePreview)));
        persistQuietly();
    }

    public JSONObject register(JSONObject request) {
        String authSessionId = text(request, "authSessionId");
        String serverId = text(request, "serverId");
        String name = text(request, "name");
        if (authSessionId.isEmpty() || serverId.isEmpty() || name.isEmpty()) {
            return failure("INVALID_REQUEST", "authSessionId, serverId and name are required");
        }
        if (!sessions.containsKey(authSessionId)) {
            return failure("AUTH_SESSION_NOT_FOUND", "auth session is not active");
        }
        if (HARNESS_SERVER_ID.equals(serverId) || TASK_SERVER_ID.equals(serverId)) {
            return failure("RESERVED_SERVER_ID", "serverId is reserved for a built-in MCP server");
        }
        long now = System.currentTimeMillis();
        JSONArray tools = request.getJSONArray("tools");
        Registration registration = new Registration(serverId, name,
                tools == null ? new JSONArray() : tools, now);
        registrations.put(key(authSessionId, serverId), registration);
        rememberServer(registration);
        JSONObject result = success();
        result.put("serverId", serverId);
        result.put("authEnabled", policies.get(serverId).authEnabled);
        result.put("registeredAt", now);
        result.put("serverTime", now);
        return result;
    }

    public JSONObject check(JSONObject request) {
        return check(text(request, "authSessionId"), text(request, "serverId"),
                text(request, "toolName"), false);
    }

    public Runnable registerBuiltIn(String serverId, JSONArray tools) {
        Registration registration = new Registration(serverId, serverId, tools, System.currentTimeMillis());
        builtInServers.put(serverId, registration);
        rememberServer(registration);
        return () -> builtInServers.remove(serverId, registration);
    }

    private void rememberServer(Registration registration) {
        synchronized (configLock) {
            policies.computeIfAbsent(registration.serverId, id -> new Policy(id, registration.name, false,
                    Collections.emptyList(), Collections.emptyList()));
            JSONArray merged = new JSONArray();
            toolsByName(knownTools.get(registration.serverId), registration.tools).values().forEach(merged::add);
            if (!merged.equals(knownTools.put(registration.serverId, merged))) persistQuietly();
        }
    }

    public JSONObject checkBuiltIn(String authSessionId, String serverId, String toolName) {
        return check(clean(authSessionId), serverId, clean(toolName), true);
    }

    private JSONObject check(String authSessionId, String serverId, String toolName, boolean builtIn) {
        if (authSessionId.isEmpty() || serverId.isEmpty()) {
            return decision(false, "INVALID_REQUEST", serverId, null,
                    "authSessionId and serverId are required");
        }
        if (!sessions.containsKey(authSessionId)) {
            return decision(false, "AUTH_SESSION_NOT_FOUND", serverId, null,
                    "auth session is not active");
        }
        Registration registration = builtIn ? builtInServers.get(serverId)
                : registrations.get(key(authSessionId, serverId));
        if (registration == null) {
            return decision(false, "SERVER_NOT_REGISTERED", serverId, null,
                    "MCP Server 尚未完成注册");
        }
        Policy policy = policies.get(serverId);
        if (policy == null || !policy.authEnabled) {
            return decision(true, "AUTH_DISABLED", serverId, null, null);
        }
        ActivePrincipal principal = activePrincipals.get(authSessionId);
        long now = System.currentTimeMillis();
        if (principal == null || principal.expiresAt <= now) {
            if (principal != null) activePrincipals.remove(authSessionId, principal);
            if (principalExpectedTurns.containsKey(authSessionId)) {
                return decision(false, "PRINCIPAL_BINDING_EXPIRED", serverId, null,
                        "当前用户身份绑定已过期");
            }
            return decision(true, "NO_PRINCIPAL_ALLOWED", serverId, null, null);
        }
        if (policy.requiredToolNames != null && registration.toolNames.contains(toolName)
                && !policy.requiredToolNames.contains(toolName)) {
            return decision(true, "TOOL_AUTH_NOT_REQUIRED", serverId, principal, null);
        }
        if (!policy.allowedPrincipalIds.contains(principal.principalId)) {
            return decision(false, "PRINCIPAL_NOT_ALLOWED", serverId, principal,
                    "当前用户无权访问该 MCP Server");
        }
        return decision(true, "PRINCIPAL_ALLOWED", serverId, principal, null);
    }

    public JSONArray serverSnapshot() {
        Map<String, JSONObject> result = new TreeMap<>();
        for (Policy policy : policies.values()) {
            JSONObject server = policy.toJson();
            server.put("editVersion", policy.version());
            server.put("tools", knownTools.getOrDefault(policy.serverId, new JSONArray()));
            result.put(policy.serverId, server);
        }
        List<Registration> active = new ArrayList<>(registrations.values());
        active.addAll(builtInServers.values());
        for (Registration registration : active) {
            JSONObject server = result.get(registration.serverId);
            if (server == null) continue;
            if (registration.lastSeenAt >= server.getLongValue("lastSeenAt")) {
                server.put("name", registration.name);
                server.put("lastSeenAt", registration.lastSeenAt);
                server.put("online", true);
            }
        }
        JSONArray array = new JSONArray();
        array.addAll(result.values());
        return array;
    }

    public JSONArray principalSnapshot() {
        List<KnownPrincipal> values = new ArrayList<>(knownPrincipals.values());
        values.sort((a, b) -> Long.compare(b.lastSeenAt, a.lastSeenAt));
        JSONArray array = new JSONArray();
        for (KnownPrincipal value : values) array.add(value.toJson());
        return array;
    }

    public JSONObject updatePolicyVersioned(JSONObject request) {
        synchronized (configLock) {
            String serverId = text(request, "serverId");
            if (serverId.isEmpty()) return failure("INVALID_REQUEST", "serverId is required");
            Policy current = policies.get(serverId);
            ConfigVersion.require(text(request, "expectedVersion"),
                    current == null ? ConfigVersion.of(serverId) : current.version());
            return replacePolicy(request, serverId, current);
        }
    }

    private JSONObject replacePolicy(JSONObject request, String serverId, Policy previous) {
        String name = previous == null ? serverId : previous.name;
        List<String> ids = stringList(request.getJSONArray("allowedPrincipalIds"));
        List<String> required = stringList(request.getJSONArray("requiredToolNames"));
        boolean enabled = request.getBooleanValue("authEnabled");
        if (enabled && required.isEmpty()) {
            return failure("REQUIRED_TOOLS_MISSING", "开启白名单前，请选择至少一个需要鉴权的工具");
        }
        if (!toolsByName(knownTools.get(serverId)).keySet().containsAll(required)) {
            return failure("UNKNOWN_TOOL", "请选择该服务已注册的工具");
        }
        Policy updated = new Policy(serverId, name, enabled, ids, required);
        try {
            persist(updated);
        } catch (IOException e) {
            return failure("POLICY_SAVE_FAILED", "工具权限配置写入失败");
        }
        policies.put(serverId, updated);
        JSONObject result = success();
        result.put("editVersion", updated.version());
        return result;
    }

    private JSONObject decision(boolean allowed, String code, String serverId,
                                ActivePrincipal principal, String message) {
        JSONObject result = success();
        result.put("allowed", allowed);
        result.put("code", code);
        result.put("serverId", serverId);
        result.put("principalId", principal == null ? null : principal.principalId);
        if (principal != null) {
            result.put("sourceType", principal.sourceType);
            result.put("sourceId", principal.sourceId);
            result.put("turnId", principal.turnId);
            result.put("expiresAt", principal.expiresAt);
        }
        if (message != null) result.put("message", message);
        result.put("serverTime", System.currentTimeMillis());
        return result;
    }

    private void load() {
        if (!Files.isRegularFile(configPath)) return;
        try {
            JSONObject root = JSON.parseObject(new String(Files.readAllBytes(configPath),
                    StandardCharsets.UTF_8));
            JSONArray serverArray = root.getJSONArray("servers");
            if (serverArray != null) for (int i = 0; i < serverArray.size(); i++) {
                JSONObject server = serverArray.getJSONObject(i);
                Policy policy = Policy.from(server);
                if (policy == null) continue;
                policies.put(policy.serverId, policy);
                JSONArray tools = server.getJSONArray("tools");
                if (tools != null) knownTools.put(policy.serverId, tools);
            }
            JSONArray principalArray = root.getJSONArray("principals");
            if (principalArray != null) for (int i = 0; i < principalArray.size(); i++) {
                KnownPrincipal principal = KnownPrincipal.from(principalArray.getJSONObject(i));
                if (principal != null) knownPrincipals.put(principal.principalId, principal);
            }
        } catch (Exception ignored) { }
    }

    private void persistQuietly() {
        synchronized (configLock) {
            try { persist(null); } catch (IOException ignored) { }
        }
    }

    private void persist(Policy updated) throws IOException {
        Map<String, Policy> savedPolicies = new TreeMap<>(policies);
        if (updated != null) savedPolicies.put(updated.serverId, updated);
        JSONArray servers = new JSONArray();
        for (Policy policy : savedPolicies.values()) {
            JSONObject server = policy.toJson();
            server.put("tools", knownTools.getOrDefault(policy.serverId, new JSONArray()));
            servers.add(server);
        }
        JSONObject root = new JSONObject(true);
        root.put("servers", servers);
        root.put("principals", principalSnapshot());
        Path parent = configPath.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, configPath.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, JSON.toJSONString(root, SerializerFeature.PrettyFormat,
                    SerializerFeature.SortField).getBytes(StandardCharsets.UTF_8));
            Files.move(temp, configPath, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static Map<String, Object> toolsByName(JSONArray... lists) {
        Map<String, Object> tools = new TreeMap<>();
        for (JSONArray list : lists) {
            if (list == null) continue;
            for (Object tool : list) {
                String name = tool instanceof String ? clean((String) tool)
                        : tool instanceof JSONObject ? text((JSONObject) tool, "name") : "";
                if (!name.isEmpty()) tools.put(name, tool);
            }
        }
        return tools;
    }

    private static List<String> stringList(JSONArray array) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        if (array != null) for (Object value : array) {
            if (value instanceof String && !clean((String) value).isEmpty()) values.add(clean((String) value));
        }
        return new ArrayList<>(values);
    }

    private static String key(String session, String server) { return session + "\n" + server; }
    private static String text(JSONObject object, String field) {
        return object == null ? "" : clean(object.getString(field));
    }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private static JSONObject success() { JSONObject o = new JSONObject(true); o.put("success", true); return o; }
    private static JSONObject failure(String code, String message) {
        JSONObject o = new JSONObject(true); o.put("success", false); o.put("code", code); o.put("message", message); return o;
    }

    private static final class ActivePrincipal {
        final String principalId, displayName, sourceType, sourceId, turnId;
        final long boundAt, expiresAt;
        ActivePrincipal(String principalId, String displayName, String sourceType,
                        String sourceId, String turnId,
                        long boundAt, long expiresAt) {
            this.principalId=principalId; this.displayName=displayName;
            this.sourceType=sourceType; this.sourceId=sourceId;
            this.turnId=turnId; this.boundAt=boundAt; this.expiresAt=expiresAt;
        }
    }
    private static final class Registration {
        final String serverId, name;
        final JSONArray tools;
        final Set<String> toolNames;
        final long lastSeenAt;
        Registration(String serverId, String name, JSONArray tools, long time) {
            this.serverId = serverId;
            this.name = name;
            this.tools = JSON.parseArray(tools.toJSONString());
            this.toolNames = toolsByName(this.tools).keySet();
            this.lastSeenAt = time;
        }
    }
    private static final class Policy {
        final String serverId, name;
        final boolean authEnabled;
        final List<String> allowedPrincipalIds;
        // Null preserves the server-wide policy of configurations saved before tool selection existed.
        final List<String> requiredToolNames;

        Policy(String serverId, String name, boolean enabled, List<String> ids, List<String> required) {
            this.serverId = serverId;
            this.name = name;
            this.authEnabled = enabled;
            this.allowedPrincipalIds = Collections.unmodifiableList(new ArrayList<>(ids));
            this.requiredToolNames = required == null ? null : Collections.unmodifiableList(new ArrayList<>(required));
        }
        String version() {
            return requiredToolNames == null
                    ? ConfigVersion.of(java.util.Arrays.asList(serverId, authEnabled, allowedPrincipalIds))
                    : ConfigVersion.of(java.util.Arrays.asList(serverId, authEnabled, allowedPrincipalIds, requiredToolNames));
        }

        JSONObject toJson() {
            JSONObject result = new JSONObject(true);
            result.put("serverId", serverId);
            result.put("name", name);
            result.put("authEnabled", authEnabled);
            result.put("allowedPrincipalIds", allowedPrincipalIds);
            if (requiredToolNames != null) result.put("requiredToolNames", requiredToolNames);
            return result;
        }
        static Policy from(JSONObject o) {
            if (o==null || clean(o.getString("serverId")).isEmpty()) return null;
            JSONArray tools = o.getJSONArray("requiredToolNames");
            boolean enabled = o.getBooleanValue("authEnabled");
            List<String> required = stringList(tools);
            if (tools == null || (enabled && required.isEmpty())) required = null;
            return new Policy(text(o, "serverId"), text(o, "name"), enabled,
                    stringList(o.getJSONArray("allowedPrincipalIds")), required);
        }
    }
    private static final class KnownPrincipal {
        final String principalId, displayName, lastMessagePreview;
        final LinkedHashSet<String> sources = new LinkedHashSet<>();
        final long firstSeenAt, lastSeenAt;

        KnownPrincipal(String id, String name, String type, String source, long first, long last, String preview) {
            this.principalId = id;
            this.displayName = name;
            this.firstSeenAt = first;
            this.lastSeenAt = last;
            this.lastMessagePreview = preview;
            addSource(type, source);
        }

        void addSource(String type, String id) {
            String value = clean(type) + (clean(id).isEmpty() ? "" : ":" + clean(id));
            if (!value.isEmpty()) sources.add(value);
        }

        KnownPrincipal seen(String name, String type, String id, long now, String preview) {
            KnownPrincipal updated = new KnownPrincipal(principalId, name.isEmpty() ? displayName : name,
                    type, id, firstSeenAt, Math.max(now, lastSeenAt), now >= lastSeenAt ? preview : lastMessagePreview);
            updated.sources.addAll(sources);
            return updated;
        }

        JSONObject toJson() {
            JSONObject result = new JSONObject(true);
            result.put("principalId", principalId);
            result.put("displayName", displayName);
            result.put("sources", sources);
            result.put("firstSeenAt", firstSeenAt);
            result.put("lastSeenAt", lastSeenAt);
            result.put("lastMessagePreview", lastMessagePreview);
            return result;
        }

        static KnownPrincipal from(JSONObject object) {
            String id = text(object, "principalId");
            if (id.isEmpty()) return null;
            KnownPrincipal principal = new KnownPrincipal(id, text(object, "displayName"), "", "",
                    object.getLongValue("firstSeenAt"), object.getLongValue("lastSeenAt"),
                    text(object, "lastMessagePreview"));
            principal.sources.addAll(stringList(object.getJSONArray("sources")));
            return principal;
        }
    }
}
