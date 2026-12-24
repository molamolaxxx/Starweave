package com.mola.cmd.proxy.app.acp.team.coordinator;

import com.alibaba.fastjson.JSONObject;
import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.*;
import com.mola.cmd.proxy.app.acp.starweave.StarweaveIdentity;
import com.mola.cmd.proxy.app.acp.talkto.TalkToDispatcher;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToRequest;
import java.util.*;

/** Test-only model in each isolated registry fixture JVM. */
final class MainAgentProbe extends AcpClient {
    private final String instance;
    private final TalkToDispatcher dispatcher;

    @SuppressWarnings("unchecked")
    MainAgentProbe(String instance, AcpRobotParam robot) throws Exception {
        super(robot.getWorkDir(), StarweaveIdentity.identity(instance, robot.getName()), robot);
        this.instance = instance;
        state.set(State.READY);
        AcpClientRegistry clients = AcpClientRegistry.getInstance();
        java.lang.reflect.Field field = AcpClientRegistry.class.getDeclaredField("clients");
        field.setAccessible(true);
        ((Map<String,AcpClient>)field.get(clients)).put(getClientIdentity().getLogicalId(), this);
        dispatcher = new TalkToDispatcher(Collections.singletonMap(robot.getName(), robot), clients, Collections.emptyMap());
        TeamCoordinationBridge.participant().setMainReceiver(data -> dispatcher.receiveRemote(data, instance));
        setAgentDirectory(() -> {
            JsonObject local = new JsonObject();
            local.add("agents", new com.google.gson.JsonArray());
            return local;
        }, namespace -> false);
    }

    void runProbe() throws Exception {
        java.lang.reflect.Method list = AcpClient.class.getDeclaredMethod("listAgents", JsonObject.class);
        list.setAccessible(true);
        JSONObject result = JSONObject.parseObject((String)list.invoke(this, new JsonObject()));
        JSONObject row = result.getJSONArray("agents").getJSONObject(0);
        if (!"center".equals(row.getString("environment")) || row.getBooleanValue("task_assignable")
                || row.containsKey("current_session")) throw new AssertionError(result);
        System.out.println("MAIN_LIST_OK");
        sendTo("center","main-probe",PromptOptions.defaults());
    }
    private void sendTo(String env, String content, PromptOptions options) {
        String status = dispatcher.sendRemote(env, new TalkToRequest("Agent",content,0,
                options.talkToParentFor("Agent")), "Agent", getClientIdentity().getOwnerId(),
                getClientIdentity().getLogicalId(), null);
        if (!status.contains("已成功")) throw new AssertionError(status);
    }
    @Override public void send(String text, List<Map<String,String>> files, PromptOptions options) {
        if ("center".equals(instance) && text.contains("main-probe") && text.contains("environment=\"remote\"")) {
            Thread reply = new Thread(() -> sendTo("remote","main-answer",options));
            reply.setDaemon(true);
            reply.start();
        } else if ("remote".equals(instance) && text.contains("main-answer")
                && text.contains("environment=\"center\"") && options.talkToParentFor("Agent").getHopCount() == 2) {
            System.out.println("MAIN_REPLY_OK");
        } else throw new AssertionError(text);
    }
}
