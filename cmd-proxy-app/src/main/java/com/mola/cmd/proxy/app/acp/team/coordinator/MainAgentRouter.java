package com.mola.cmd.proxy.app.acp.team.coordinator;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.action.AgentDirectoryService;
import com.mola.cmd.proxy.app.acp.starweave.StarweaveIdentity;
import com.mola.cmd.proxy.app.acp.talkto.TalkToCircuitBreaker;
import java.util.*;
import static com.mola.cmd.proxy.app.acp.team.coordinator.MixedTeamCoordinator.object;

/** Only the center resolves environment names. The caller's instance comes from its lease. */
final class MainAgentRouter {
    static final String LIST = "mainAgents", SEND = "mainTalk", RECEIVE = "mainInbound";
    private final MixedTeamCoordinator teams;
    private final MixedTeamCoordinator.Transport transport;
    private final Map<String, ReturnRoute> returns = new LinkedHashMap<>();

    MainAgentRouter(MixedTeamCoordinator teams, MixedTeamCoordinator.Transport transport) {
        this.teams = teams;
        this.transport = transport;
    }

    static boolean handles(String op) { return LIST.equals(op) || SEND.equals(op); }

    JSONObject execute(String home, String owner, String op, JSONObject body, Map<String,String> names) {
        if (!StarweaveIdentity.ownerId(home).equals(owner)) throw denied();
        if (LIST.equals(op)) {
            JSONArray agents = new JSONArray();
            for (Object item : sources(home)) {
                JSONObject source = (JSONObject) item;
                String id = source.getString("participantInstanceId");
                String environment = names.get(id);
                if (!available(source) || !unique(names, environment)) continue;
                String name = source.getString("robotName");
                JSONObject row = object("instance_id", id, "environment", environment);
                row.put("agent", name);
                row.put("display_name", name);
                row.put("agent_id", source.getString("sourceRobotId"));
                row.put("description", source.getString("remark"));
                row.put("scope", "main");
                row.put("enabled", true);
                row.put("is_self", false);
                row.put("execution_location", "REMOTE");
                row.put("connection_state", "CONNECTED");
                row.put("state", "UNKNOWN");
                row.put("task_assignable", false);
                row.put("agent_ref", AgentDirectoryService.remoteReference(home, id, name));
                agents.add(row);
            }
            return object("agents", agents);
        }
        String env = required(body,"environment");
        if (!unique(names,env) || !unique(names,names.get(home)))
            throw new CoordinationException("REMOTE_UNAVAILABLE","环境离线、不存在或名称冲突");
        String dest = names.entrySet().stream().filter(e -> env.equals(e.getValue())).findFirst().get().getKey();
        if (dest.equals(home)) throw denied();
        String sender = required(body,"sender"), target = required(body,"target");
        String group = required(body,"senderGroup");
        String message = required(body,"messageId");
        String cascade = required(body,"cascadeId");
        ReturnRoute route = lookup(body.getString("parentMessageId"));
        boolean reply = route != null && route.matches(home,dest,sender,target,cascade);
        if (reply) {
            if (!shared(dest, home, sender)) throw denied();
        } else if (!shared(home, dest, target)) throw denied();

        JSONObject delivery = new JSONObject(new LinkedHashMap<>(body));
        delivery.remove("teamId");
        delivery.remove("replyGroup");
        delivery.put("sourceId", home);
        delivery.put("sourceEnvironment", names.get(home));
        delivery.put("destinationId", dest);
        if (reply) delivery.put("replyGroup", route.group);
        // Register before the RPC: the peer may answer before admission returns.
        if (!reply) remember(message, new ReturnRoute(home, dest, sender, target, group, cascade));
        JSONObject result = transport.command(dest, RECEIVE, delivery);
        if (!reply && "REJECTED".equals(result.getString("status"))) {
            synchronized (this) { returns.remove(message); }
        }
        return result;
    }

    private JSONArray sources(String home) {
        return teams.sources(StarweaveIdentity.ownerId(home), home).getJSONArray("sources");
    }
    private boolean shared(String home, String dest, String name) {
        for (Object item : teams.sourcesFrom(home, dest)) {
            JSONObject s = (JSONObject)item;
            if (available(s) && dest.equals(s.getString("participantInstanceId"))
                    && name.equals(s.getString("robotName"))) return true;
        }
        return false;
    }
    private static boolean available(JSONObject source) {
        return "REMOTE".equals(source.getString("sourceType")) && "AVAILABLE".equals(source.getString("status"))
                && !source.getBooleanValue("onlyTeamMember");
    }
    private static boolean unique(Map<String,String> names, String env) {
        return env != null && !env.trim().isEmpty() && !"本地".equals(env)
                && Collections.frequency(names.values(), env) == 1;
    }
    private static String required(JSONObject body, String key) {
        String value = body.getString(key);
        if (value == null || value.trim().isEmpty()) throw denied();
        return value;
    }
    private static CoordinationException denied() {
        return new CoordinationException("UNAUTHORIZED","目标未授权、已撤权或回复路径无效");
    }
    private synchronized ReturnRoute lookup(String id) {
        returns.values().removeIf(r -> r.expires <= System.currentTimeMillis());
        return returns.get(id);
    }
    private synchronized void remember(String id, ReturnRoute route) {
        if (returns.containsKey(id)) throw denied();
        if (returns.size() >= 4096) returns.remove(returns.keySet().iterator().next());
        returns.put(id,route);
    }
    private static final class ReturnRoute {
        final String home, dest, sender, target, group, cascade;
        final long expires = System.currentTimeMillis() + TalkToCircuitBreaker.CASCADE_TTL_MS;
        ReturnRoute(String home,String dest,String sender,String target,String group,String cascade) {
            this.home=home; this.dest=dest; this.sender=sender; this.target=target; this.group=group; this.cascade=cascade;
        }
        boolean matches(String from,String to,String author,String recipient,String chain) {
            return home.equals(to) && dest.equals(from) && sender.equals(recipient)
                    && target.equals(author) && cascade.equals(chain);
        }
    }
}
