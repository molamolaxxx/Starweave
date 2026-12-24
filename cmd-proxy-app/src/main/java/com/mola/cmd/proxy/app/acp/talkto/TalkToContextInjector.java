package com.mola.cmd.proxy.app.acp.talkto;

import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.talkto.model.ContactRef;
import com.mola.cmd.proxy.app.acp.talkto.model.ExternalTalkToContact;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * TalkTo 上下文注入器。
 * <p>
 * 在主 Agent 的 sendPrompt() 中，将通讯录信息和 talkTo 能力描述
 * 注入到 prompt 前缀中，让 LLM 知道可以联系哪些 robot。
 * <p>Agent 团队规则始终注入；外部信道规则仅在当前 owner 绑定了
 * 已启用信道时注入。
 */
public class TalkToContextInjector {

    private static final Logger logger = LoggerFactory.getLogger(TalkToContextInjector.class);
    private final ExternalTalkToContactProvider externalContactProvider;
    private final String groupId;

    public TalkToContextInjector() {
        this(null, null);
    }

    public TalkToContextInjector(ExternalTalkToContactProvider externalContactProvider,
                                 String groupId) {
        this.externalContactProvider = externalContactProvider;
        this.groupId = groupId;
    }

    /**
     * 构建通讯录上下文，注入到 prompt 中。
     *
     * @param contacts      当前 robot 的通讯录配置（可为 null）
     * @param robotRegistry 全局 robot 注册表
     * @param selfName      当前 robot 名称
     * @return 格式化的上下文文本，无通讯录时返回 ""
     */
    public String buildContext(List<ContactRef> contacts,
                               Map<String, AcpRobotParam> robotRegistry,
                               String selfName) {

        StringBuilder sb = new StringBuilder();
        sb.append("\n<agent-team>\n");
        sb.append("你是 Agent 团队的一员。你可以通过 ACP harness 的 talk_to MCP 工具向团队中的其他 Agent 发送消息。\n\n");
        sb.append("同一发送者的兼容队列消息可能被合并为一个批量 turn；")
                .append("请统一处理，不要为每条消息分别发送确认。\n\n");
        appendRuntimeConstraints(sb);

        boolean hasAgentContacts = false;
        if (contacts != null && !contacts.isEmpty()) {
            sb.append("可联系的 Agent（仅供参考，你也可以向未列出的 Agent 发送消息）：\n");
            for (ContactRef contact : contacts) {
                if (contact.getName() == null || contact.getName().isEmpty()) continue;
                if (contact.getName().equals(selfName)) continue;

                if (contact.isRemote() || (contact.getChatterId() != null && !contact.getChatterId().isEmpty())) continue;
                if (!robotRegistry.containsKey(contact.getName())) {
                    logger.warn("通讯录引用 '{}' 在 robot 注册表中不存在，跳过", contact.getName());
                    continue;
                }
                sb.append("- ").append(contact.getName());
                String description = ContactRemarkResolver.resolve(
                        contact.getRemark(), robotRegistry.get(contact.getName()));
                if (description != null && !description.isEmpty()) {
                    sb.append(": ").append(description);
                }
                sb.append("\n");
                hasAgentContacts = true;
            }
        }

        if (hasAgentContacts) {
            sb.append("\n发送 Agent 消息时使用 talk_to MCP 工具，并填写准确的 Agent target。\n");
        } else {
            sb.append("当前未配置 Agent 联系人，但其他已注册的 Agent 仍可能向你发送消息。\n");
            sb.append("回复 Agent 来信时调用 talk_to，并使用来信中标注的发送者名称。\n");
        }
        sb.append("跨环境联系时请使用 list_agents 中的 environment 和 agent，回复远程来信时按来信指定的 environment 和 target 调用 talk_to。\n");
        sb.append("</agent-team>\n");

        List<ExternalTalkToContact> externalContacts = java.util.Collections.emptyList();
        boolean hasExternalChannel = false;
        if (externalContactProvider != null && groupId != null) {
            hasExternalChannel = externalContactProvider.hasEnabledChannelForGroup(groupId);
            List<ExternalTalkToContact> provided =
                    externalContactProvider.contactsForGroup(groupId);
            if (provided != null) externalContacts = provided;
        }
        if (hasExternalChannel) appendExternalChannelContext(sb, externalContacts);
        return sb.toString();
    }

    protected static void appendExternalChannelContext(
            StringBuilder sb, List<ExternalTalkToContact> contacts) {
        sb.append("\n<external-channel>\n");
        sb.append("外部信道连接企业微信等外部消息平台，用于与其中的人员或群聊通信；")
                .append("发送消息使用 talk_to。\n\n");
        sb.append("处理外部信道来信时，将 target 设为“回复”，例如：\n");
        sb.append("{\"target\":\"回复\",\"content\":\"处理结果\"}\n");
        sb.append("同一轮处理中，可按需多次调用“回复”。\n\n");
        List<ExternalTalkToContact> usableContacts = new ArrayList<>();
        if (contacts != null) {
            for (ExternalTalkToContact contact : contacts) {
                if (contact != null && contact.getTarget() != null
                        && !contact.getTarget().trim().isEmpty()) {
                    usableContacts.add(contact);
                }
            }
        }
        if (!usableContacts.isEmpty()) {
            sb.append("可主动通知的目标：\n");
            for (ExternalTalkToContact contact : usableContacts) {
                sb.append("- ").append(contact.getDisplayName())
                        .append("（target: ").append(contact.getTarget()).append("）");
                if (contact.getRemark() != null && !contact.getRemark().isEmpty()) {
                    sb.append(": ").append(contact.getRemark());
                }
                sb.append("\n");
            }
            String exampleTarget = usableContacts.get(0).getTarget().trim();
            sb.append("\n只有用户明确要求通知其他人员或群聊时，才可选择上方对应 target。例如：\n")
                    .append("{\"target\":\"").append(exampleTarget)
                    .append("\",\"content\":\"通知内容\"}\n");
            sb.append("必须使用列表中完整、准确的 target，禁止猜测或自行拼接。\n");
        } else {
            sb.append("当前未配置主动通知目标。\n");
        }
        sb.append("</external-channel>\n");
    }

    /**
     * 追加普通与 Fast Team talkTo 必须保持一致的运行时约束。
     *
     * <p>Team 注入器会覆写 {@link #buildContext(List, Map, String)} 以隔离通讯录和
     * 路由身份，因此约束集中在这里复用，避免两种模式的安全语义发生漂移。</p>
     */
    protected static void appendRuntimeConstraints(StringBuilder sb) {
        sb.append("重要运行时约束：发出 talk_to 后，不要使用 Bash、PowerShell、Python 或其他脚本通过 wait、sleep、while 循环、轮询文件/日志/进程状态等方式等待对方回复。"
                + "这类等待会占用当前 turn；在等待脚本结束前，已入队的 Agent 消息无法被处理。\n\n");
        sb.append("Agent 间通信约束：\n")
                .append("以下规则仅约束通过 talk_to 向其他 Agent 发送的消息，不适用于向真实用户回复，也不限制企微等外部信道的回复次数和时机。")
                .append("用户要求先确认、处理中同步进度或分多次回复时，应遵循用户要求；“好的收到”等面向真实用户的确认回复允许发送。\n\n")
                .append("与其他 Agent 通信时，收到消息不代表必须回复。")
                .append("禁止向其他 Agent 发送“收到”、“好的”、“谢谢”、“我会处理”等纯确认消息，")
                .append("除非发送方明确要求确认收到或作答。")
                .append("向其他 Agent 的回复应包含最终结果、新事实、明确阻塞或对问题的必要回答；发送最终结果后，默认结束与该 Agent 的本次通信链。\n\n");
    }

}
