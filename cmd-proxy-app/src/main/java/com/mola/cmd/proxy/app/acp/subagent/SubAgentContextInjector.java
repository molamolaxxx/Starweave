package com.mola.cmd.proxy.app.acp.subagent;

import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.common.PathUtils;
import com.mola.cmd.proxy.app.acp.subagent.model.SubAgentRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * 子 Agent 上下文注入器。
 * <p>
 * 在主 Agent 的 sendPrompt() 中，将所有可用子 Agent 的能力描述
 * 注入到 prompt 前缀中，让 LLM 自主判断何时需要委托子 Agent。
 * <p>
 * 能力描述来源（优先级从高到低）：
 * <ol>
 *   <li>subAgents[].description（配置中的手动描述）</li>
 *   <li>目标 robot 的 ability.md（AbilityReflectionService 生成）</li>
 *   <li>目标 robot 的 signature（兜底）</li>
 * </ol>
 */
public class SubAgentContextInjector {

    private static final Logger logger = LoggerFactory.getLogger(SubAgentContextInjector.class);
    private static final String ABILITY_BASE_DIR =
            com.mola.cmd.proxy.app.utils.CmdProxyHome.pathOf("ability");
    private static final String ABILITY_FILE = "ability.md";
    private static final int ABILITY_SUMMARY_MAX_CHARS = 800;

    /**
     * 构建子 Agent 能力描述文本，注入到主 Agent prompt 中。
     *
     * @param subAgentRefs  当前 robot 配置的 subAgents 列表
     * @param robotRegistry 全局 robot 注册表 (name -> AcpRobotParam)
     * @param selfName      主 Agent 自身的 robot name，用于检测 self-fork
     * @return 格式化的能力描述文本，无可用子 Agent 时返回 ""
     */
    public String buildContext(List<SubAgentRef> subAgentRefs,
                               Map<String, AcpRobotParam> robotRegistry,
                               String selfName) {
        if (subAgentRefs == null || subAgentRefs.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        int validCount = 0;
        List<String> validNames = new java.util.ArrayList<>();

        for (SubAgentRef ref : subAgentRefs) {
            AcpRobotParam targetRobot = robotRegistry.get(ref.getName());
            if (targetRobot == null) {
                logger.warn("子 Agent 引用 '{}' 在 robot 注册表中不存在，跳过", ref.getName());
                continue;
            }

            boolean isSelf = ref.getName().equals(selfName);

            sb.append("- 名称（name）: `").append(ref.getName()).append("`");
            if (isSelf) {
                sb.append(" ⚡ (self-fork: 你自己的并行分身，拥有相同的能力，适合并行处理独立子任务)");
            } else {
                // 标注工作目录
                String workDir = targetRobot.getWorkDir();
                if (workDir != null && !workDir.isEmpty()) {
                    sb.append("\n  工作目录: ").append(workDir);
                }
                String desc = resolveDescription(ref, targetRobot);
                sb.append("\n  能力: ").append(desc);
            }
            sb.append("\n\n");
            validNames.add(ref.getName());
            validCount++;
        }

        if (validCount == 0) return "";

        // 组装完整上下文
        StringBuilder result = new StringBuilder();
        result.append("\n<available-sub-agents>\n");
        result.append("你可以通过 ACP harness 的 dispatch_subagent MCP 工具将任务委托给以下子 Agent。\n");
        result.append("当你判断某个子任务更适合由专业子 Agent 处理时，请使用此能力。\n");
        result.append("## 可用子 Agent 列表\n\n");
        result.append(sb);

        // 明确列出合法名称
        result.append("## 重要：agent 字段必须使用上面列出的「名称（name）」\n");
        result.append("合法的 agent 名称只有以下 ").append(validNames.size()).append(" 个：");
        for (String name : validNames) {
            result.append(" `").append(name).append("`");
        }
        result.append("\n");
        result.append("不要使用能力描述、工具名、技能名等作为 agent 字段的值。\n\n");

        // 派发注意事项
        result.append("## 派发注意事项\n");
        result.append("每个子 Agent 只能访问其标注的「工作目录」下的文件。派发任务前请确认目标 Agent 的工作目录与任务所需的文件路径一致。self-fork 继承你当前的工作目录。\n\n");

        result.append("</available-sub-agents>\n");
        return result.toString();
    }

    /**
     * 按优先级解析子 Agent 的能力描述。
     */
    private String resolveDescription(SubAgentRef ref, AcpRobotParam targetRobot) {
        // 1. 配置中的手动描述
        if (ref.getDescription() != null && !ref.getDescription().isEmpty()) {
            return ref.getDescription();
        }

        // 2. ability.md（带截断兜底）
        String abilityContent = loadAbilityMd(targetRobot.getName());
        if (abilityContent != null && !abilityContent.isEmpty()) {
            return truncateAbility(abilityContent);
        }

        // 3. 兜底 signature
        String sig = targetRobot.getSignature();
        return (sig != null && !sig.isEmpty()) ? sig : "（无能力描述）";
    }

    /**
     * 截断 ability 内容。在 ABILITY_SUMMARY_MAX_CHARS 附近按段落边界截断，
     * 避免截在句子中间。
     */
    private String truncateAbility(String content) {
        if (content.length() <= ABILITY_SUMMARY_MAX_CHARS) {
            return content;
        }
        // 在限制范围内找最后一个段落分隔符
        int cutoff = content.lastIndexOf("\n\n", ABILITY_SUMMARY_MAX_CHARS);
        if (cutoff <= 0) {
            // 没找到段落分隔，退而求其次找换行
            cutoff = content.lastIndexOf("\n", ABILITY_SUMMARY_MAX_CHARS);
        }
        if (cutoff <= 0) {
            cutoff = ABILITY_SUMMARY_MAX_CHARS;
        }
        logger.info("ability 内容超长（{}字符），截断至{}字符, robotName 见调用方",
                content.length(), cutoff);
        return content.substring(0, cutoff).trim() + "\n\n（...已截断，完整能力描述见 ability.md）";
    }

    /**
     * 读取目标 robot 的 ability.md 文件。
     * 路径: ~/.cmd-proxy/ability/{sanitized-robotName}/ability.md
     * <p>
     * 路径计算逻辑与 AbilityReflectionService 保持一致。
     */
    private String loadAbilityMd(String robotName) {
        if (robotName == null || robotName.isEmpty()) return null;
        try {
            Path abilityFile = Paths.get(ABILITY_BASE_DIR, PathUtils.sanitizePath(robotName), ABILITY_FILE);
            if (!Files.exists(abilityFile)) return null;
            return new String(Files.readAllBytes(abilityFile), StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn("读取 ability.md 失败, robotName={}", robotName, e);
            return null;
        }
    }
}
