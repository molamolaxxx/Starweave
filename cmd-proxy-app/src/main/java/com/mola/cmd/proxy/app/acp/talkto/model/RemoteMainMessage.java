package com.mola.cmd.proxy.app.acp.talkto.model;

import com.mola.cmd.proxy.app.acp.mcpauth.AuthPrincipalContext;
import java.util.Collections;

/** A remote turn has one causal parent and one exact return address. */
public final class RemoteMainMessage extends TalkToMessage {
    private final String environment;
    private final String agent;
    private final String target;
    private final String requiredGrant;

    public RemoteMainMessage(String environment, String agent, String target, String requiredGrant, String content,
                             AuthPrincipalContext principal, TalkToTrace trace) {
        super(environment + " / " + agent, content, trace.getHopCount(), Collections.emptyList(), principal, trace);
        this.environment = environment;
        this.agent = agent;
        this.target = target;
        this.requiredGrant = requiredGrant;
    }

    public String getTarget() { return target; }
    public String getRequiredGrant() { return requiredGrant; }
    @Override public String channelResponderKey() {
        // Only the center can attach the validated return group.
        return requiredGrant == null ? "remote:" + getSender() : null;
    }

    @Override public boolean isBatchable() { return false; }
    @Override public String buildPrompt() {
        return "\n📨 [ACP 路由消息] 来源环境 " + environment + "，发送者 " + agent
                + "\n\n" + getContent() + "\n\n如需回复，请调用 talk_to，原样使用 environment="
                + com.alibaba.fastjson.JSON.toJSONString(environment) + " 和 target="
                + com.alibaba.fastjson.JSON.toJSONString(agent) + "。\n";
    }
}
