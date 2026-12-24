package com.mola.cmd.proxy.app.acp.acpclient.listener;


/**
 * ACP 回调监听器，用于接收 agent 的回答输出。
 */
public interface AcpResponseListener {

    /** Marks the next terminal callback as the boundary of an interrupted turn. */
    default void markNextTermination(String termination) {
        // Optional metadata for transports that support structured termination callbacks.
    }

    /** Clears a marker installed before a cancellation attempt that subsequently failed. */
    default void clearNextTermination() {
        // Optional metadata for transports that support structured termination callbacks.
    }

    /**
     * 收到 agent 文本消息时回调（agent_message_chunk）
     *
     * @param text agent 输出的文本片段
     */
    void onMessage(String text);

    /**
     * 收到工具调用事件时回调（tool_call / tool_call_update）
     *
     * @param toolCallId 工具调用 ID
     * @param title      工具调用标题，如 "Running: pwd"
     * @param status     状态: pending / in_progress / completed / cancelled
     * @param update     完整的 update JSON 对象，可从中提取 kind、rawInput、content 等
     */
    void onToolCall(String toolCallId, String title, String status, com.google.gson.JsonObject update);

    /**
     * 子 Agent 派发事件回调。
     * <p>
     * 与 onMessage 分离，让客户端可以用不同的 UI 展示子 Agent 状态。
     * 默认空实现，向后兼容已有的 Listener 实现。
     *
     * @param eventType  事件类型：DISPATCH_START / AGENT_START / AGENT_COMPLETE / AGENT_ERROR / DISPATCH_COMPLETE
     * @param agentName  子 Agent 名称，DISPATCH_START/DISPATCH_COMPLETE 时为 null
     * @param detail     事件详情（如耗时、错误信息、结果摘要）
     */
    default void onSubAgentEvent(String eventType, String agentName, String detail) {
        // 默认空实现，向后兼容
    }

    /**
     * 定时任务事件回调。
     * <p>
     * 与 onMessage 分离，让客户端可以用不同的 UI 展示定时任务操作状态。
     * 默认空实现，向后兼容已有的 Listener 实现。
     *
     * @param eventType  事件类型：SCHEDULE_CREATE / SCHEDULE_MANAGE / SCHEDULE_EXECUTE
     * @param detail     事件详情（JSON 原文或操作摘要）
     * @param expanded   是否默认展开明细
     */
    default void onScheduleEvent(String eventType, String detail, boolean expanded) {
        // 默认空实现，向后兼容
    }

    /** Begins an admitted observation turn before the observation prompt is sent. */
    default void onObservationInput(String content, String name, String summary) {
        // Optional structured projection for transports that expose observation cards.
    }

    /**
     * TalkTo 消息事件回调。
     * <p>
     * 与 onMessage 分离，让客户端可以用不同的 UI 展示 Agent 间通信状态。
     * 默认空实现，向后兼容已有的 Listener 实现。
     *
     * @param eventType  事件类型：TALK_TO_SEND / TALK_TO_RECEIVE
     * @param robotName  对方 robot 名称（发送时为目标，接收时为来源）
     * @param content    消息内容
     */
    default void onTalkToEvent(String eventType, String robotName, String content) {
        // 默认空实现，向后兼容
    }

    /**
     * Agent 上下文压缩事件回调。
     * <p>
     * 与 onMessage 分离，让客户端可以用独立卡片提示用户上下文已经压缩。
     * 默认空实现，向后兼容已有的 Listener 实现。
     *
     * @param eventType 事件类型：COMPACTION_COMPLETED
     * @param provider  触发上下文压缩的 provider 名称
     */
    default void onCompactionEvent(String eventType, String provider) {
        // 默认空实现，向后兼容
    }

    /**
     * UI-only Starweave task business event. Implementations must preserve the payload eventId
     * so live and historical projections can deduplicate the same task notification.
     */
    default void onTaskEvent(com.google.gson.JsonObject payload) {
        // Optional structured projection for transports that expose task cards.
    }

    /** Logical client lifecycle event, such as an automatic wake from SLEEP. */
    default void onLifecycleEvent(String eventType, String fromState, String toState,
                                  long durationMillis, boolean newSession) {
        // Optional structured projection for transports that expose lifecycle cards.
    }

    /**
     * agent 回答完成时回调
     *
     * @param fullResponse 完整的回答文本
     */
    void onComplete(String fullResponse);

    /**
     * 发生错误时回调
     *
     * @param error 异常信息
     */
    void onError(Exception error);
}
