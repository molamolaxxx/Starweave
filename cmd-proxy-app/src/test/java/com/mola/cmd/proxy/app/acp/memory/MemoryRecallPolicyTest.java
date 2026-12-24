package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState.Mode;
import com.mola.cmd.proxy.app.acp.memory.model.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class MemoryRecallPolicyTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final MemoryPromptState state = new MemoryPromptState();
    private final MemoryIndex index = new MemoryIndex();
    private final MemoryConfig config = new MemoryConfig();
    private MemoryFileStore store;
    private MemoryLoader loader;

    @Before public void setup() {
        store = new MemoryFileStore(folder.getRoot().getAbsolutePath());
        loader = new MemoryLoader(store,config);
    }

    private MemoryEntry add(String title, String... tags) {
        MemoryEntry entry = new MemoryEntry();
        entry.setId("id" + index.getMemories().size());
        entry.setTitle(title);
        entry.setType("project");
        entry.setTags(Arrays.asList(tags));
        entry.setSummary("操作条件");
        index.getMemories().add(entry);
        return entry;
    }

    private String prompt(Mode mode, String text) {
        String query = state.query("session",text,mode);
        return loader.buildMemoryPrompt("ws",query,state,mode != Mode.INCREMENTAL);
    }

    @Test public void onlyNewSessionsFillFromAllTypes() {
        add("部署验收");
        for (int i=0;i<24;i++) add("个人习惯"+i).setType(i%2 == 0 ? "project" : "feedback");
        add("固定规则").setRetention("PINNED");
        store.saveIndex("ws",index);
        String initial = prompt(Mode.NEW,"执行部署");
        assertEquals(21,initial.split("📄",-1).length-1);
        assertTrue(initial.contains("部署验收") && initial.contains("固定规则"));
        for (Mode mode : Arrays.asList(Mode.COMPACT,Mode.RESTORE,Mode.NEW)) {
            String reopened = prompt(mode,"继续");
            assertTrue(reopened.contains("部署验收"));
            assertTrue(reopened.contains("固定规则"));
            assertFalse(reopened.contains("个人习惯"));
        }
        assertEquals("",prompt(Mode.INCREMENTAL,"执行部署"));
        MemoryPromptState cold = new MemoryPromptState();
        String query = cold.query("cold","部署",Mode.RESTORE);
        assertFalse(loader.buildMemoryPrompt("ws",query,cold,true).contains("个人习惯"));
    }

    @Test public void newSessionRanksAllEvenWithoutMatchesOrBudget() {
        config.setRecallTokenBudget(1);
        config.setRecallLimit(3);
        add("低优先级").setImportance(1);
        add("同一标题").setImportance(80);
        add("同一标题").setImportance(90);
        add("目标部署").setImportance(10);
        add("首选").setImportance(99);
        store.saveIndex("ws",index);
        String first = prompt(Mode.NEW,"你好");
        assertEquals(3,first.split("📄",-1).length-1);
        assertTrue(first.indexOf("[id4]") < first.indexOf("[id2]"));
        assertTrue(first.indexOf("[id2]") < first.indexOf("[id1]"));
        assertFalse(first.contains("目标部署"));
        assertEquals("",prompt(Mode.INCREMENTAL,"目标部署"));
        String query = state.query("another","目标部署",Mode.NEW);
        String next = loader.buildMemoryPrompt("ws",query,state,true);
        assertTrue(next.indexOf("[id3]") >= 0 && next.indexOf("[id3]") < next.indexOf("[id4]"));
        assertEquals(3,next.split("📄",-1).length-1);
    }

    @Test public void oneDistinctiveTagTermIsEnoughForIncrementalRecall() {
        add("记忆系统V2改造","记忆召回").setSummary("记忆召回规则");
        add("交接触发与保护","打断策略");
        add("浏览器连接与宿主MCP调用策略");
        store.saveIndex("ws",index);
        String hit = prompt(Mode.INCREMENTAL,"你现在的召回策略是什么");
        assertTrue(hit.contains("记忆系统V2改造"));
        assertFalse(hit.contains("浏览器连接"));
        assertEquals("",prompt(Mode.INCREMENTAL,"你现在的召回策略是什么"));
        assertEquals("",prompt(Mode.INCREMENTAL,"谢谢"));
    }

    @Test public void upgradeOldDefaultOnceAndRespectSubsequentManualLimit() throws Exception {
        java.nio.file.Path file = folder.newFile().toPath();
        java.nio.file.Files.write(file, "{\"robots\":[{\"memory\":{\"capacity\":2000,\"recallLimit\":10}}]}".getBytes("UTF-8"));
        MemoryConfigMigration.upgrade(file);
        String migrated = new String(java.nio.file.Files.readAllBytes(file),"UTF-8");
        com.alibaba.fastjson.JSONObject root = com.alibaba.fastjson.JSON.parseObject(migrated);
        com.alibaba.fastjson.JSONObject memory = root.getJSONArray("robots").getJSONObject(0).getJSONObject("memory");
        assertEquals(20, memory.getIntValue("recallLimit"));
        memory.put("recallLimit",10);
        String manual = root.toJSONString();
        java.nio.file.Files.write(file,manual.getBytes("UTF-8"));
        MemoryConfigMigration.upgrade(file);
        assertEquals(manual,new String(java.nio.file.Files.readAllBytes(file),"UTF-8"));
    }

    @Test public void followUpsKeepTheirTaskAndExplicitSwitchesReplaceIt() {
        String topic = state.query("s","记忆召回率",Mode.NEW);
        for (String follow : Arrays.asList("修复一下问题","哪20条","你的方案再输出一下","现在你最优先应该做什么，投入产出比最高","继续"))
            assertEquals(follow,topic,state.query("s",follow,Mode.INCREMENTAL));
        assertEquals("",state.query("s","好的",Mode.INCREMENTAL));
        assertEquals("部署",state.query("s","执行部署",Mode.INCREMENTAL));
        assertEquals(topic,state.inherited());
        assertEquals("部署",state.query("s","继续",Mode.INCREMENTAL));
        assertEquals("请检查企微权限",state.query("s","请检查企微权限",Mode.INCREMENTAL));
        assertEquals("请检查企微权限",state.query("s","继续",Mode.INCREMENTAL));
        assertEquals("继续",state.query("other","继续",Mode.NEW));
        assertEquals("",state.inherited());
    }

    @Test public void aRevisionAloneCannotTriggerIncrementalInjection() {
        MemoryEntry deploy = add("中心部署与验收");
        add("记忆系统改造","记忆召回");
        add("Agent描述字段规则");
        add("配置版本校验");
        store.saveIndex("ws",index);
        assertTrue(prompt(Mode.INCREMENTAL,"执行部署").contains("中心部署"));
        deploy.setRevision(2);
        deploy.setSummary("更新后的部署要求");
        store.saveIndex("ws",index);
        String next = prompt(Mode.INCREMENTAL,"如何优化记忆召回率");
        assertTrue(next.contains("记忆系统改造"));
        assertFalse(next.contains("部署要求"));
        assertEquals("",prompt(Mode.INCREMENTAL,"配置一下"));
        assertEquals("",prompt(Mode.INCREMENTAL,"谢谢"));
        assertTrue(prompt(Mode.INCREMENTAL,"执行部署").contains("更新后的部署要求"));
    }

    @Test public void scopeLocalCompoundTermsAndTechnicalIdentifiers() {
        add("星舟引擎","远航计划","浏览器插件");
        MemoryTokenizer tokens = new MemoryTokenizer(index.getMemories());
        Map<String,Double> terms = tokens.terms("远航计划浏览器插件 thread/resume channelDeliveryContext last_session");
        for (String term : Arrays.asList("远航计划","浏览器插件","浏览器","thread/resume","thread","resume",
                "channeldeliverycontext","delivery","last_session")) assertTrue(term,terms.containsKey(term));
        assertTrue(terms.get("浏览器插件") > terms.get("器插"));
        assertFalse(new MemoryTokenizer(Collections.emptyList()).terms("远航计划").containsKey("远航计划"));
        assertTrue(new MemoryTokenizer(Collections.emptyList()).terms("远航计划").containsKey("远航"));
    }

    @Test public void exactIdentifiersInSummaryAndDuplicateContents() {
        add("身份校验").setSummary("使用 channelDeliveryContext");
        add("身份校验").setSummary("使用 channelDeliveryContext");
        add("系统配置").setSummary("配置内容");
        store.saveIndex("ws",index);
        String hit = prompt(Mode.INCREMENTAL,"channelDeliveryContext");
        assertEquals(1,hit.split("身份校验",-1).length-1);
        assertEquals("",prompt(Mode.INCREMENTAL,"channelDeliveryContext"));
        assertEquals("",prompt(Mode.INCREMENTAL,"配置一下"));
        assertFalse(loader.search("ws","配置",10).isEmpty());
    }

    @Test public void aliasesAndRareSummaryTermsCanRecoverParaphrases() {
        add("离线同名接管");
        add("空状态居中");
        add("描述字段").setSummary("从智能体签名读取");
        add("空会话恢复");
        store.saveIndex("ws",index);
        assertTrue(prompt(Mode.INCREMENTAL,"环境重名了，原来的已下线").contains("离线同名"));
        assertTrue(prompt(Mode.INCREMENTAL,"把空的提示放在正中间").contains("空状态居中"));
        assertTrue(prompt(Mode.INCREMENTAL,"签名从哪来").contains("描述字段"));
        assertEquals("",prompt(Mode.INCREMENTAL,"系统的配置如何使用"));
    }

    @Test public void weakEvidenceRescuesAtMostOneAndDoesNotBackfillAfterDedup() {
        add("桌面操作先征得同意","用户授权");
        add("远端操作安全","用户授权");
        add("权限配置");
        store.saveIndex("ws",index);
        String prompt = prompt(Mode.INCREMENTAL,"我授权你操作电脑前要做什么");
        assertEquals(1,prompt.split("\\[id",-1).length-1);
        assertEquals("",prompt(Mode.INCREMENTAL,"我授权你操作电脑前要做什么"));
        assertEquals("",prompt(Mode.INCREMENTAL,"操作一下"));
    }

    @Test public void shortProtocolAndUnknownCompoundNeedIndependentEvidence() {
        add("公网延迟与线程池定位","SSE");
        add("通知仅推送一次","SSE");
        store.saveIndex("ws",index);
        String hit = prompt(Mode.INCREMENTAL,"SSE 卡顿和线程池问题");
        assertTrue(hit.contains("线程池"));
        assertFalse(hit.contains("通知仅推送一次"));
    }

    @Test public void relevantCandidatesSurviveAFullPageOfUnrelatedSiblings() {
        for (int i=0;i<15;i++) add("页面配置"+i);
        add("中心部署与验收");
        add("Codex空会话恢复","rollout");
        add("记忆系统V2改造","相关性召回");
        store.saveIndex("ws",index);
        String first = prompt(Mode.RESTORE,"Codex no rollout found for thread id");
        assertTrue(first.contains("Codex空会话恢复"));
        assertFalse(first.contains("页面配置"));
        assertEquals("",prompt(Mode.INCREMENTAL,"修复一下问题"));
        String deploy = prompt(Mode.INCREMENTAL,"执行部署");
        assertTrue(deploy.contains("中心部署"));
        assertFalse(deploy.contains("记忆系统"));
        assertTrue(prompt(Mode.INCREMENTAL,"召回了几条记忆").contains("记忆系统"));
        assertEquals("",prompt(Mode.INCREMENTAL,"哪20条"));
    }
}
