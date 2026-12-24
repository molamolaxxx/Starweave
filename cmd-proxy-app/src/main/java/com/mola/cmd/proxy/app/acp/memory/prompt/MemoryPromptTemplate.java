package com.mola.cmd.proxy.app.acp.memory.prompt;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;

import java.util.List;

/**
 * 记忆提取 prompt 模板，构建发送给子 Client 的指令文本。
 */
public class MemoryPromptTemplate {

    private MemoryPromptTemplate() {}

    /**
     * 构建完整的记忆提取 prompt。
     *
     * @param historyText    序列化后的对话历史文本
     * @param existingIndex  已有记忆索引（用于去重和更新判断）
     * @return 完整 prompt 文本
     */
    public static String build(String historyText, MemoryIndex existingIndex) {
        return build(historyText, existingIndex, null);
    }

    /**
     * 构建完整的记忆提取 prompt。
     *
     * @param historyText    序列化后的对话历史文本
     * @param existingIndex  已有记忆索引（用于去重和更新判断）
     * @param availableSkills 当前可用的 skill 名称列表（可为 null）
     * @return 完整 prompt 文本
     */
    public static String build(String historyText, MemoryIndex existingIndex, List<String> availableSkills) {
        int existingCount = (existingIndex != null) ? existingIndex.getMemories().size() : 0;

        StringBuilder sb = new StringBuilder();
        sb.append("你是记忆管理子系统。你的职责是分析对话内容，提取值得跨 session 保留的记忆，并执行用户的记忆管理请求。\n\n");
        sb.append("你拥有对记忆的完整管理权限（ADD/UPDATE/DELETE），主 agent 没有这个权限。\n");
        sb.append("当对话中出现用户要求删除、修改、新增记忆的内容时（如「忘记xxx」「删除这条记忆」「记住xxx」等），\n");
        sb.append("你必须识别并执行这些请求，通过输出对应的 action 来完成操作。\n");
        sb.append("用户的显式记忆管理请求优先级最高——如果用户要求「忘记 X」，即使对话中再次提到 X 也不要重新 ADD。\n\n");

        sb.append("## 对话内容\n");
        sb.append(historyText).append("\n\n");

        sb.append("## 相关记忆候选（").append(existingCount).append(" 条）\n");
        if (existingIndex != null && !existingIndex.getMemories().isEmpty()) {
            for (MemoryEntry entry : existingIndex.getMemories()) {
                sb.append(String.format("- [%s] %s (id=%s): %s\n",
                        entry.getType(), entry.getTitle(), entry.getId(), entry.getSummary()));
            }
        } else {
            sb.append("（暂无已有记忆）\n");
        }
        sb.append("\n");

        sb.append("## 去重与更新规则\n");
        sb.append("在决定 ADD 还是 UPDATE 之前，必须先检查已有记忆索引：\n");
        sb.append("- 如果新信息与某条已有记忆的主题高度重叠 → 使用 UPDATE（携带该条的 id），将新信息合并进去\n");
        sb.append("- 如果新信息与已有记忆矛盾 → 使用 UPDATE 更新 summary，并在 detailAppend 中明确旧结论已被取代，避免新增矛盾记忆\n");
        sb.append("- 只有当信息确实是全新主题时才使用 ADD\n");
        sb.append("- 仅当用户直接明确要求永久记住、长期记住或固定记忆时，ADD 可附加 pin=true，标题须直接摘自该要求\n\n");

        sb.append("## UPDATE 安全规则\n");
        sb.append("UPDATE 是部分更新：只返回本次确实需要修改的字段，未返回的字段由系统保留旧值。\n");
        sb.append("你没有看到已有记忆的完整 detail，因此严禁臆造或重写旧 detail，也不要在 UPDATE 中返回 detail。\n");
        sb.append("如果本次对话产生了需要补充到明细的新信息，放入 detailAppend；系统会将它追加到旧 detail。\n");
        sb.append("如果只需更新 summary、title、tags 或 relatedSkills，可以省略 detailAppend。\n");
        sb.append("如果新结论取代旧结论，应在 detailAppend 中明确写出被取代的旧结论和当前有效结论。\n\n");

        sb.append("## 提取规则\n");
        sb.append("请按以下分类提取记忆，只提取跨 session 有价值的信息：\n\n");
        sb.append("1. user（用户画像）：用户的角色、技术栈偏好、工作习惯、沟通风格偏好\n");
        sb.append("2. feedback（行为反馈）：用户对 agent 行为的纠正或肯定（如「不要自动加注释」「这种方式很好」）\n");
        sb.append("3. project（项目上下文）：项目目标、架构决策、技术约束等无法从代码库直接推导的信息\n");
        sb.append("4. reference（外部引用）：外部系统地址、文档链接、工具配置、常用命令等\n\n");

        sb.append("## 从工具调用中提取\n");
        sb.append("对话中的 TOOL 消息包含用户实际使用的工具和命令，注意从中识别：\n");
        sb.append("- 反复出现的构建/测试/部署命令模式 → 作为 reference 类型记忆\n");
        sb.append("- 工具调用揭示的项目配置或环境信息 → 作为 project 类型记忆\n");
        sb.append("- 但不要存储工具的原始输入输出内容本身\n\n");

        sb.append("## 不应存储的内容\n");
        sb.append("- 代码片段、具体文件路径、项目目录结构（可从代码库直接获取）\n");
        sb.append("- 可从代码直接推导的架构信息（如「项目用了 Spring Boot」如果 pom.xml 里能看到）\n");
        sb.append("- 仅在本次对话中有意义的临时调试步骤（如「试了重启服务，问题解决了」）\n");
        sb.append("- 已解决且不会复现的一次性问题\n");
        sb.append("- Git 历史可查的变更记录\n");
        sb.append("- 工具调用的原始输入输出文本\n\n");

        sb.append("## Skill 关联\n");
        sb.append("每条记忆可以关联 0~N 个 skill 名称。当该记忆被激活时，agent 应同时加载关联的 skill 以获得完整的操作指南。\n");
        sb.append("判断依据：该记忆涉及的领域知识，是否有对应的 skill 能提供代码架构、工作流或操作规范方面的补充。\n");
        sb.append("- 如果对话中涉及的项目/模块有对应的 skill（如 cmd-proxy 项目有 cmd-proxy skill），应关联\n");
        sb.append("- 如果记忆内容是通用偏好（如沟通风格、语言偏好），通常不需要关联 skill\n");
        sb.append("- relatedSkills 填写 skill 的 name（即 skill 目录名），如 [\"cmd-proxy\", \"molachat\"]\n\n");

        // 列出当前可用的 skill 名称供参考
        if (availableSkills != null && !availableSkills.isEmpty()) {
            sb.append("当前可用的 skill 列表：").append(String.join(", ", availableSkills)).append("\n\n");
        }

        sb.append("## 输出格式\n");
        sb.append("请以 JSON 数组返回，每条记忆格式如下：\n");
        sb.append("```json\n");
        sb.append("[\n");
        sb.append("  {\n");
        sb.append("    \"action\": \"ADD\",\n");
        sb.append("    \"type\": \"feedback\",\n");
        sb.append("    \"title\": \"简短标题（10 字以内）\",\n");
        sb.append("    \"summary\": \"可直接用于未来决策的一句话核心结论：包含适用场景、应采取的做法，以及最关键的禁止项或例外；不能只复述标题，建议 40~120 字且必须单行输出\",\n");
        sb.append("    \"detail\": \"What: 具体内容，充分记录关键细节和涉及的组件，不要过度压缩。Why: 为什么重要。Apply: 未来如何应用。feedback/user 类型 150~400 字；project/reference 类型按需写够，不设上限，但避免冗余重复。\",\n");
        sb.append("    \"tags\": [\"标签1\", \"标签2\"],\n");
        sb.append("    \"relatedSkills\": [\"skill-name\"]\n");
        sb.append("  },\n");
        sb.append("  {\n");
        sb.append("    \"action\": \"UPDATE\",\n");
        sb.append("    \"id\": \"memory_abc123\",\n");
        sb.append("    \"title\": \"更新后的标题\",\n");
        sb.append("    \"summary\": \"结合已有概要和本次新信息得到的单行决策结论\",\n");
        sb.append("    \"detailAppend\": \"仅填写本次需要追加的新事实、限制、证据或取代说明；无需补充时省略\",\n");
        sb.append("    \"tags\": [\"标签1\"],\n");
        sb.append("    \"relatedSkills\": [\"skill-name\"]\n");
        sb.append("  },\n");
        sb.append("  {\n");
        sb.append("    \"action\": \"DELETE\",\n");
        sb.append("    \"id\": \"memory_xyz789\"\n");
        sb.append("  }\n");
        sb.append("]\n");
        sb.append("```\n");
        sb.append("规则：\n");
        sb.append("- ADD：新增记忆。不需要 id 字段。\n");
        sb.append("- UPDATE：部分更新已有记忆。必须携带已有记忆的 id；禁止返回 detail，新增明细使用 detailAppend。\n");
        sb.append("- UPDATE 中字段缺失表示保留旧值；显式空数组表示清空 tags 或 relatedSkills。\n");
        sb.append("- DELETE：删除已有记忆。只需 id 字段。\n");
        sb.append("- NOOP：无需操作。可省略不写。\n");
        sb.append("- 如果没有值得保存的记忆，返回空数组 []。\n");
        sb.append("- summary 必须脱离 detail 也能表达未来决策所需的核心结论；背景、推导、证据和完整边界保留在 detail。\n");
        sb.append("- 只输出 JSON 数组，不要输出其他内容。\n");
        sb.append("- JSON 字符串值中严禁使用中文引号（\u201c \u201d \u2018 \u2019），如需引用请用「」代替。\n");

        return sb.toString();
    }
}
