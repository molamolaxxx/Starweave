package com.mola.cmd.proxy.app.acp.acpclient.agent;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import java.util.UUID;
import java.util.HashSet;
import java.util.Set;

/** Masking and credential merging performed under the existing configuration store lock. */
public final class EmbeddedPiConfigStore {
    private EmbeddedPiConfigStore() { }
    public static void mask(JSONObject root, String mask) {
        JSONArray robots = root.getJSONArray("robots"); if (robots == null) return;
        for (int i = 0; i < robots.size(); i++) {
            JSONObject robot = robots.getJSONObject(i); if (robot == null) continue;
            String provider = robot.getString("agentProvider");
            JSONObject pi = robot.getJSONObject("embeddedPi");
            if (AgentProviderType.isLegacyPi(provider)) {
                if (pi != null && blank(pi.getString("stateId"))) pi.put("stateId", storedStateId(robot));
                robot.put("agentProvider", AgentProviderType.JAVA_PI_ACP.name());
            }
            if (pi != null && !blank(pi.getString("apiKey"))) pi.put("apiKey", mask);
        }
    }
    public static void merge(JSONObject submitted, JSONObject previous, String mask) {
        JSONArray robots = submitted.getJSONArray("robots"), oldRobots = previous.getJSONArray("robots");
        if (robots == null) return;
        Set<String> identities = new HashSet<>();
        for (int i = 0; i < robots.size(); i++) {
            JSONObject robot = robots.getJSONObject(i); if (robot == null) continue;
            JSONObject old = find(oldRobots, robot.getString("name"), null);
            String provider = AgentProviderType.migrateLegacyProvider(robot.getString("agentProvider"));
            if (blank(provider)) provider = old == null ? "JAVA_PI_ACP" : "KIRO_CLI";
            robot.put("agentProvider", provider);
            JSONObject pi = robot.getJSONObject("embeddedPi");
            String copySource = robot.getString("_piCopyFromStateId"); robot.remove("_piCopyFromStateId");
            if (pi == null) {
                if (!AgentProviderType.isPi(provider)) continue;
                pi = new JSONObject(true); robot.put("embeddedPi", pi);
            }
            String id = pi.getString("stateId");
            JSONObject source = !blank(copySource) ? find(oldRobots, null, copySource)
                    : !blank(id) ? find(oldRobots, null, id) : old;
            JSONObject oldPi = source == null ? null : source.getJSONObject("embeddedPi");
            if (blank(id) || !blank(copySource)) {
                String previousId = blank(copySource) ? storedStateId(source) : null;
                pi.put("stateId", blank(previousId) ? UUID.randomUUID().toString() : previousId);
            }
            if (!identities.add(pi.getString("stateId"))) throw new IllegalArgumentException("星核智能体不能共享 stateId");
            if (mask.equals(pi.getString("apiKey"))) {
                if (oldPi == null || blank(oldPi.getString("apiKey"))) throw new IllegalArgumentException("请重新输入星核 API Key");
                pi.put("apiKey", oldPi.getString("apiKey"));
            }
            if (!pi.containsKey("baseUrl")) pi.put("baseUrl", "https://api.deepseek.com");
            if (!pi.containsKey("contextWindow")) pi.put("contextWindow", 1000000);
            if (!pi.containsKey("maxTokens")) pi.put("maxTokens", 64000);
            if (AgentProviderType.isPi(provider)
                    && !("REMOTE_STARCORE_ACP".equals(provider) && (blank(robot.getString("model")) || blank(pi.getString("apiKey"))))) {
                pi.toJavaObject(EmbeddedPiConfig.class).validate(robot.getString("model"));
            }
        }
    }
    private static JSONObject find(JSONArray robots, String name, String id) {
        if (robots != null) for (int i = 0; i < robots.size(); i++) {
            JSONObject robot = robots.getJSONObject(i); if (robot == null) continue;
            if (name != null && name.equals(robot.getString("name")) || id != null && id.equals(storedStateId(robot))) return robot;
        }
        return null;
    }
    private static String storedStateId(JSONObject robot) {
        if (robot == null) return null;
        JSONObject pi = robot.getJSONObject("embeddedPi");
        String id = pi == null ? null : pi.getString("stateId");
        if (blank(id) && AgentProviderType.isLegacyPi(robot.getString("agentProvider"))) {
            return StarcoreAgentProvider.fallbackStateId(robot.toJavaObject(AcpRobotParam.class));
        }
        return id;
    }
    private static boolean blank(String value) { return value == null || value.trim().isEmpty(); }
}
