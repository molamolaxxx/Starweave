package com.mola.cmd.proxy.app.acp.team.talkto;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.talkto.ExternalTalkToContactProvider;
import com.mola.cmd.proxy.app.acp.talkto.TalkToContextInjector;
import com.mola.cmd.proxy.app.acp.talkto.model.ContactRef;
import com.mola.cmd.proxy.app.acp.talkto.model.ExternalTalkToContact;
import com.mola.cmd.proxy.app.acp.team.model.TeamContactRef;
import com.mola.cmd.proxy.app.acp.team.model.TeamDefinition;
import com.mola.cmd.proxy.app.acp.team.model.TeamMemberDefinition;
import com.mola.cmd.proxy.app.acp.team.runtime.TeamRuntime;

import java.util.*;

/**
 * 暴露当前 Team 其他 member 的临时通讯录，以及明确绑定到当前 member、
 * 已具备稳定发送目标的外部信道。
 *
 * <p>忽略来源 robot 的普通 contacts/global registry，防止 Team member
 * 通过普通 robotName 或 chatterId 绕过队内白名单；外部信道仍由 owner key
 * 做成员级授权。</p>
 */
public final class TeamTalkToContextInjector extends TalkToContextInjector {

    private static final Gson GSON =
            new GsonBuilder().disableHtmlEscaping().create();

    private final TeamRuntime runtime;
    private final String selfTeamMemberId;
    private final ExternalTalkToContactProvider externalContactProvider;
    private final String externalOwnerKey;

    public TeamTalkToContextInjector(TeamRuntime runtime, String selfTeamMemberId) {
        this(runtime, selfTeamMemberId, null, null);
    }

    public TeamTalkToContextInjector(TeamRuntime runtime, String selfTeamMemberId,
                                     ExternalTalkToContactProvider externalContactProvider,
                                     String externalOwnerKey) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.selfTeamMemberId = requireText(selfTeamMemberId, "selfTeamMemberId");
        this.externalContactProvider = externalContactProvider;
        this.externalOwnerKey = externalContactProvider == null
                ? null : requireText(externalOwnerKey, "externalOwnerKey");
        if (findContact(runtime.getDefinition(), selfTeamMemberId) == null) {
            throw new IllegalArgumentException("selfTeamMemberId does not belong to Team");
        }
    }

    @Override
    public String buildContext(List<ContactRef> ignoredContacts,
                               Map<String, AcpRobotParam> ignoredRobotRegistry,
                               String ignoredSelfName) {
        TeamDefinition team = runtime.getDefinition();
        TeamContactRef self = findContact(team, selfTeamMemberId);
        if (self == null) {
            throw new IllegalStateException("current Team member is missing from roster");
        }
        List<TeamContactRef> contacts = contacts();
        StringBuilder sb = new StringBuilder();
        sb.append("\n<agent-team>\n");
        sb.append("你处于 Fast Team「").append(team.getName()).append("」中。\n");
        if (team.isCaptainMode()) {
            boolean captain = selfTeamMemberId.equals(team.getCaptainTeamMemberId());
            sb.append("当前团队使用队长模式；当前成员是")
                    .append(captain ? "该团队唯一队长" : "普通队员")
                    .append("。\n");
            if (captain) {
                sb.append("你负责协调、拆分、派发与汇总工作，可以联系所有普通队员。\n");
            } else {
                sb.append("队内消息只能发送给队长；不得猜测、查找或尝试联系其他普通队员。\n");
            }
        } else {
            sb.append("当前团队使用普通模式，成员之间可以直接协作。\n");
        }
        Map<String, String> selfCard = new LinkedHashMap<>();
        selfCard.put("teamMemberId", self.getTargetTeamMemberId());
        selfCard.put("displayName", self.getDisplayName());
        selfCard.put("remark", self.getRemark());
        sb.append("当前成员身份（这是你自己，不是可路由联系人）：\n");
        sb.append("- ").append(GSON.toJson(selfCard)).append("\n");
        sb.append("请将 remark 视为你在当前 Team 中的角色与职责并据此行动；")
                .append("不要对自己调用 talk_to。\n");
        if (contacts.isEmpty()) {
            sb.append("当前 Team 没有其他队员，队内 talk_to 不可用；绑定的外部信道仍可使用。");
        } else {
            sb.append("队内 talk_to 只能发送给下列同队成员，并且 target 必须使用不可变 teamMemberId。");
        }
        sb.append("除下方明确列出的外部信道 target 外，禁止使用来源 robotName、displayName、");
        sb.append("acpClientId、chatterId:robotName 或未列出的名称路由。\n");
        sb.append("同一发送者的兼容队列消息可能合并为一个批量 turn；")
                .append("请统一处理，不要逐条发送确认。\n\n");
        appendRuntimeConstraints(sb);
        sb.append("同队联系人卡片（target 是唯一可用于路由的值）：\n");
        for (TeamContactRef contact : contacts) {
            Map<String, String> card = new LinkedHashMap<>();
            card.put("target", contact.getTargetTeamMemberId());
            card.put("displayName", contact.getDisplayName());
            card.put("remark", contact.getRemark());
            sb.append("- ").append(GSON.toJson(card)).append("\n");
        }
        List<ExternalTalkToContact> externalContacts = externalContacts(team);
        boolean hasExternalChannel = externalContactProvider != null
                && externalOwnerKey != null
                && externalContactProvider.hasEnabledChannelForGroup(externalOwnerKey);
        sb.append("\n发送 Agent 消息时使用 talk_to MCP 工具，并填写上方列出的准确 target。\n");
        sb.append("\nTeam talk_to 限制不适用于 dispatch_subagent、schedule、memory 或其他 ACP 能力；");
        sb.append("这些能力仍按正常模式工作。\n");
        sb.append("</agent-team>\n");
        if (hasExternalChannel) appendExternalChannelContext(sb, externalContacts);
        return sb.toString();
    }

    public List<TeamContactRef> contacts() {
        TeamDefinition team = runtime.getDefinition();
        List<TeamContactRef> members = new ArrayList<>(team.getRoster());
        members.sort(Comparator.comparingInt(TeamContactRef::getOrder));
        List<TeamContactRef> result = new ArrayList<>();
        for (TeamContactRef member : members) {
            if (selfTeamMemberId.equals(member.getTargetTeamMemberId())) continue;
            if (team.isCaptainMode()
                    && !selfTeamMemberId.equals(team.getCaptainTeamMemberId())
                    && !member.getTargetTeamMemberId().equals(
                    team.getCaptainTeamMemberId())) continue;
            result.add(member);
        }
        return Collections.unmodifiableList(result);
    }

    private List<ExternalTalkToContact> externalContacts(TeamDefinition team) {
        if (team.isCaptainMode()
                && !selfTeamMemberId.equals(team.getCaptainTeamMemberId())) {
            return Collections.emptyList();
        }
        if (externalContactProvider == null) return Collections.emptyList();
        List<ExternalTalkToContact> provided =
                externalContactProvider.contactsForGroup(externalOwnerKey);
        if (provided == null || provided.isEmpty()) return Collections.emptyList();
        List<ExternalTalkToContact> result = new ArrayList<>();
        for (ExternalTalkToContact contact : provided) {
            if (contact == null || contact.getTarget() == null
                    || contact.getTarget().trim().isEmpty()) continue;
            result.add(contact);
        }
        result.sort(Comparator.comparing(ExternalTalkToContact::getTarget));
        return Collections.unmodifiableList(result);
    }

    private static TeamMemberDefinition findMember(TeamDefinition definition,
                                                   String memberId) {
        for (TeamMemberDefinition member : definition.getMembers()) {
            if (member.getTeamMemberId().equals(memberId)) {
                return member;
            }
        }
        return null;
    }

    private static TeamContactRef findContact(TeamDefinition definition, String memberId) {
        for (TeamContactRef contact : definition.getRoster()) {
            if (contact.getTargetTeamMemberId().equals(memberId)) return contact;
        }
        return null;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
