package com.mola.cmd.proxy.app.acp.channel.model;

/** A private or group conversation allowed to send messages to this channel. */
public class ChannelInboundConversation {
    private String chatType;
    private String conversationId;

    public String getChatType() { return chatType; }
    public void setChatType(String chatType) { this.chatType = chatType; }
    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }
}
