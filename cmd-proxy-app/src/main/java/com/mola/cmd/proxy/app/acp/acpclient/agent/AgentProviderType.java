package com.mola.cmd.proxy.app.acp.acpclient.agent;

import java.util.Locale;

/**
 * Agent 提供者类型枚举。
 * 每种类型对应一个 {@link AgentProvider} 实现。
 */
public enum AgentProviderType {

    JAVA_PI_ACP,
    REMOTE_STARCORE_ACP,

    KIRO_CLI,
    OPENCODE,
    CLAUDE_AGENT_ACP,
    CODEX_ACP,
    CODEX,
    DEEPSEEK_HARNESS_ACP;

    public static boolean isPi(String value) {
        AgentProviderType type = fromString(value);
        return type == JAVA_PI_ACP || type == REMOTE_STARCORE_ACP;
    }

    public static String migrateLegacyProvider(String value) {
        return isLegacyPi(value) ? JAVA_PI_ACP.name() : value;
    }

    static boolean isLegacyPi(String value) {
        return value != null && "EMBEDDED_PI_ACP".equalsIgnoreCase(value.trim());
    }

    /**
     * 从字符串解析，不区分大小写，无法匹配时返回默认值 KIRO_CLI。
     */
    public static AgentProviderType fromString(String value) {
        if (value == null || value.trim().isEmpty()) {
            return KIRO_CLI;
        }
        try {
            return valueOf(migrateLegacyProvider(value).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return KIRO_CLI;
        }
    }
}
