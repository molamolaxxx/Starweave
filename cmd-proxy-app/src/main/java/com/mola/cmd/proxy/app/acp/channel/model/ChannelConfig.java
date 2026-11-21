package com.mola.cmd.proxy.app.acp.channel.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ChannelConfig {
    public static final String TYPE_WECOM_WS = "WECOM_WS";
    public static final String USER_BEHAVIOR_QUEUE = "QUEUE";
    public static final String USER_BEHAVIOR_INTERRUPT = "INTERRUPT";

    private String id;
    /** Stable persistence identity; unlike id it survives a channel rename. */
    private String archiveId;
    private String type;
    private boolean enabled;
    /** Whether external messages may enter the bound ACP. Outbound remains available. */
    private volatile boolean inboundEnabled = true;
    /** Whether direct messages may enter the bound ACP. Group messages remain available. */
    private volatile boolean privateChatEnabled = true;
    private boolean inboundAllowlistEnabled;
    private List<ChannelInboundConversation> inboundAllowlist = Collections.emptyList();
    /** How a new inbound user message behaves while the bound ACP is busy. */
    private volatile String userBehavior = USER_BEHAVIOR_QUEUE;
    private String botId;
    private String secret;
    private String wsUrl = "wss://openws.work.weixin.qq.com";
    /** Explicit proactive target for schedules and other non-channel-originated turns. */
    private String defaultChatId;
    /** Explicit Agent-selectable proactive targets; null means a legacy defaultChatId config. */
    private List<ChannelOutboundTarget> outboundTargets;
    /** System-owned options discovered from inbound conversations. */
    private List<ChannelChatTarget> knownChatTargets = new ArrayList<>();
    private ChannelBinding binding;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getArchiveId() {
        return archiveId == null || archiveId.trim().isEmpty() ? id : archiveId;
    }
    public void setArchiveId(String archiveId) { this.archiveId = archiveId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isInboundEnabled() { return inboundEnabled; }
    public void setInboundEnabled(boolean inboundEnabled) { this.inboundEnabled = inboundEnabled; }
    public boolean isPrivateChatEnabled() { return privateChatEnabled; }
    public void setPrivateChatEnabled(boolean privateChatEnabled) {
        this.privateChatEnabled = privateChatEnabled;
    }
    public boolean isInboundAllowlistEnabled() { return inboundAllowlistEnabled; }
    public void setInboundAllowlistEnabled(boolean enabled) { this.inboundAllowlistEnabled = enabled; }
    public List<ChannelInboundConversation> getInboundAllowlist() { return inboundAllowlist; }
    public void setInboundAllowlist(List<ChannelInboundConversation> conversations) {
        this.inboundAllowlist = conversations == null ? Collections.emptyList() : conversations;
    }

    public boolean isConversationAllowed(ChannelReplyRoute route) {
        if (!inboundAllowlistEnabled) return true;
        String type = route.getChatType();
        if (!"group".equals(type) && !"single".equals(type)) return false;
        String address = "group".equals(type) ? route.getChatId() : route.getUserId();
        if (address == null) return false;
        String id = address.trim();
        if (id.isEmpty()) return false;
        for (ChannelInboundConversation conversation : inboundAllowlist) {
            if (conversation != null && type.equals(conversation.getChatType())
                    && id.equals(conversation.getConversationId())) {
                return true;
            }
        }
        return false;
    }

    public String getUserBehavior() { return userBehavior; }
    public void setUserBehavior(String userBehavior) {
        this.userBehavior = USER_BEHAVIOR_INTERRUPT.equals(userBehavior)
                ? USER_BEHAVIOR_INTERRUPT : USER_BEHAVIOR_QUEUE;
    }
    public String getBotId() { return botId; }
    public void setBotId(String botId) { this.botId = botId; }
    public String getSecret() { return secret; }
    public void setSecret(String secret) { this.secret = secret; }
    public String getWsUrl() { return wsUrl; }
    public void setWsUrl(String wsUrl) { this.wsUrl = wsUrl; }
    public String getDefaultChatId() { return defaultChatId; }
    public void setDefaultChatId(String defaultChatId) { this.defaultChatId = defaultChatId; }
    public List<ChannelOutboundTarget> getOutboundTargets() { return outboundTargets; }
    public void setOutboundTargets(List<ChannelOutboundTarget> outboundTargets) {
        this.outboundTargets = outboundTargets;
    }

    /** Keeps legacy channel:&lt;channelId&gt; routing until the new list is explicitly saved. */
    public List<ChannelOutboundTarget> effectiveOutboundTargets() {
        if (outboundTargets != null) return outboundTargets;
        if (defaultChatId == null || defaultChatId.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.singletonList(new ChannelOutboundTarget(
                id, defaultChatId, "企业微信默认主动推送目标"));
    }
    public List<ChannelChatTarget> getKnownChatTargets() { return knownChatTargets; }
    public void setKnownChatTargets(List<ChannelChatTarget> knownChatTargets) {
        this.knownChatTargets = knownChatTargets == null ? new ArrayList<>() : knownChatTargets;
    }
    public ChannelBinding getBinding() { return binding; }
    public void setBinding(ChannelBinding binding) { this.binding = binding; }
}
