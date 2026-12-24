package com.mola.cmd.proxy.app.acp.memory;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import com.mola.cmd.proxy.app.acp.memory.model.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class MemoryUnifiedTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final String ws = "workspace";
    private final MemoryConfig config = new MemoryConfig();
    private MemoryFileStore store;
    private Path path;

    @Before public void setup() throws Exception {
        config.setBaseDir(folder.getRoot().getAbsolutePath());
        store = new MemoryFileStore(config.getBaseDir());
        path = Paths.get(store.getIndexPath(ws));
        Files.createDirectories(path.getParent());
    }

    private MemoryEntry entry(int id, String title, String ref) {
        MemoryEntry e = new MemoryEntry();
        e.setId("memory_" + id);
        e.setType("project");
        e.setTitle(title);
        e.setSummary("结论");
        e.setDetail("正文");
        e.setSessionRefs(Collections.singletonList(ref));
        e.setSourceType("EXTRACTED");
        store.writeDetail(ws, e);
        return e;
    }

    private String read(Path file) throws Exception {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    @Test public void startupCleansLegacyOnceAndKeepsScopeAndDisabledRobots() throws Exception {
        Path file = folder.getRoot().toPath().resolve("acpConfig.json");
        String json = "{\"untouched\":42,\"robots\":[{\"memory\":{\"enabled\":false,\"scope\":\"robot\","
                + "\"baseDir\":\"old\",\"model\":\"abc\",\"maxEntriesPerProject\":30,\"projectExpireDays\":30,"
                + "\"maxColdEntries\":4,\"indexMaxLines\":10,\"recallLimit\":3,\"recallTokenBudget\":11,"
                + "\"dynamicRecallEnabled\":false}},{\"name\":\"off\"},{\"memory\":{\"capacity\":57,\"recallLimit\":4}}]}";
        Files.write(file,json.getBytes(StandardCharsets.UTF_8));
        MemoryConfigMigration.upgrade(file);
        JsonObject root = JsonParser.parseString(read(file)).getAsJsonObject();
        assertEquals(42, root.get("untouched").getAsInt());
        JsonArray robots = root.getAsJsonArray("robots");
        JsonObject m = robots.get(0).getAsJsonObject().getAsJsonObject("memory");
        for (String key : Arrays.asList("enabled","indexMaxLines","maxEntriesPerProject","maxColdEntries","projectExpireDays"))
            assertFalse(m.has(key));
        assertEquals(2000,m.get("capacity").getAsInt());
        assertEquals(20,m.get("recallLimit").getAsInt());
        assertEquals(2000,m.get("recallTokenBudget").getAsInt());
        assertTrue(m.get("dynamicRecallEnabled").getAsBoolean());
        assertFalse(m.get("readEnabled").getAsBoolean());
        assertFalse(m.get("writeEnabled").getAsBoolean());
        assertEquals("old",m.get("baseDir").getAsString());
        assertEquals("abc",m.get("model").getAsString());
        assertEquals("robot",m.get("scope").getAsString());
        assertFalse(robots.get(1).getAsJsonObject().has("memory"));
        assertEquals(4,robots.get(2).getAsJsonObject().getAsJsonObject("memory").get("recallLimit").getAsInt());
        m.addProperty("recallLimit",7);
        Files.write(file,root.toString().getBytes(StandardCharsets.UTF_8));
        MemoryConfigMigration.upgrade(file);
        assertEquals(root.toString(),read(file));
    }

    @Test public void legacyStatusesDisappearWithoutRewritingDetails() throws Exception {
        MemoryIndex index = new MemoryIndex();
        index.getMemories().add(entry(1,"旧知识","source"));
        index.getMemories().add(entry(2,"新知识","source"));
        store.saveIndex(ws,index);
        JsonObject json = JsonParser.parseString(read(path)).getAsJsonObject();
        JsonArray rows = json.getAsJsonArray("memories");
        rows.get(0).getAsJsonObject().addProperty("status","COLD");
        rows.get(1).getAsJsonObject().addProperty("status","ACTIVE");
        Files.write(path,json.toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(2,store.listMemories(ws).size());
        assertFalse(read(path).contains("\"status\""));
        MemoryManager manager = new MemoryManager(config,null);
        JsonObject args = new JsonObject();
        args.addProperty("id","memory_1");
        JsonObject result = JsonParser.parseString(manager.memoryTool(ws,"memory_read",args)).getAsJsonObject();
        assertEquals("正文",result.get("detail").getAsString());
        assertEquals("source",result.getAsJsonArray("session_refs").get(0).getAsString());
        assertEquals(2,manager.health(ws).get("total"));
    }

    @Test public void fiveHitsFillOnlyOnNewSessionAndPinsAreExtra() {
        MemoryIndex index = new MemoryIndex();
        for (int i=1;i<=22;i++) index.getMemories().add(entry(i,(i<=5?"构建":"其他")+i,"s"+i));
        MemoryEntry pinned = entry(23,"规则","here");
        pinned.setRetention("PINNED");
        index.getMemories().add(pinned);
        store.saveIndex(ws,index);
        MemoryLoader loader = new MemoryLoader(store,config);
        assertEquals(5,loader.search(ws,"构建",20).size());
        MemoryPromptState state = new MemoryPromptState();
        state.query("sid","构建",true);
        state.setSource("here",true);
        String first = loader.buildMemoryPrompt(ws,"构建",state,true);
        assertEquals(21,first.split("📄",-1).length-1);
        assertTrue(first.contains("[memory_23]"));
        for (int i=1;i<=5;i++) assertTrue(first.contains("[memory_"+i+"]"));
        assertEquals("",loader.buildMemoryPrompt(ws,"构建",state,false));
        assertEquals("",loader.buildMemoryPrompt(ws,"没有匹配",state,false));
        state.query("sid","构建",true);
        String compressed = loader.buildMemoryPrompt(ws,"构建",state,true);
        assertTrue(compressed.contains("记忆使用规则"));
        assertEquals(6,compressed.split("📄",-1).length-1);
        state.query("new","构建",true);
        assertEquals(first,loader.buildMemoryPrompt(ws,"构建",state,true));
    }

    @Test public void zeroMatchesStillFillOnFirstTurnAndAllowExplicitMcpSearchAndRead() throws Exception {
        MemoryIndex index = new MemoryIndex();
        index.getMemories().add(entry(1,"部署中心","source"));
        store.saveIndex(ws,index);
        MemoryManager manager = new MemoryManager(config,null);
        assertTrue(manager.canReadMemory());
        assertTrue(manager.buildMemoryPrompt(ws,"你好",new MemoryPromptState(),true).contains("部署中心"));
        assertTrue(manager.buildMemoryPrompt(ws).contains("部署中心"));
        JsonObject args = new JsonObject();
        args.addProperty("query","部署");
        JsonArray hits = JsonParser.parseString(manager.memoryTool(ws,"memory_search",args)).getAsJsonArray();
        assertEquals(1,hits.size());
        JsonObject read = new JsonObject();
        read.add("id",hits.get(0).getAsJsonObject().get("id"));
        JsonObject result = JsonParser.parseString(manager.memoryTool(ws,"memory_read",read)).getAsJsonObject();
        assertEquals("正文",result.get("detail").getAsString());
        assertEquals("source",result.getAsJsonArray("session_refs").get(0).getAsString());
    }

    @Test public void laterMatchesContainOnlyNewContentAndRestoresNeverFill() {
        MemoryIndex index = new MemoryIndex();
        MemoryEntry entry = entry(1,"部署中心","past");
        entry.setRelatedSkills(Collections.singletonList("cmd-proxy"));
        index.getMemories().add(entry);
        index.getMemories().add(entry(2,"其他记录","another"));
        store.saveIndex(ws,index);
        MemoryManager manager = new MemoryManager(config,null);
        MemoryPromptState state = new MemoryPromptState();
        state.query("restored","无关",MemoryPromptState.Mode.RESTORE);
        state.setSource("restored-ref",false);
        assertEquals("",manager.buildMemoryPrompt(ws,"无关",state,true));
        String query = state.query("restored","部署中心",false);
        state.setSource("restored-ref",true);
        assertEquals("<memory-update>\n新增记忆\n[memory_1] 部署中心：结论\n</memory-update>\n",
                manager.buildMemoryPrompt(ws,query,state,false));
        assertEquals("",manager.buildMemoryPrompt(ws,query,state,false));
    }

    @Test public void historicalSiblingNeedsItsOwnEvidenceAndCurrentSessionDoesNotExpand() {
        MemoryIndex index = new MemoryIndex();
        index.getMemories().add(entry(1,"代理隧道","past"));
        index.getMemories().add(entry(2,"排查方法","past"));
        index.getMemories().add(entry(3,"代理隧道","current"));
        index.getMemories().add(entry(5,"代理隧道诊断","past"));
        MemoryEntry preference = entry(4,"编辑规则","another");
        preference.setImportance(95);
        index.getMemories().add(preference);
        store.saveIndex(ws,index);
        config.setRecallLimit(2);
        MemoryLoader loader = new MemoryLoader(store,config);
        MemoryPromptState state = new MemoryPromptState();
        state.query("s","代理隧道",MemoryPromptState.Mode.RESTORE);
        state.setSource("current",true);
        String prompt = loader.buildMemoryPrompt(ws,"代理隧道",state,true);
        assertTrue(prompt.contains("[memory_1]"));
        assertFalse(prompt.contains("[memory_2]"));
        assertTrue(prompt.contains("[memory_5]"));
        assertFalse(prompt.contains("[memory_3]") || prompt.contains("[memory_4]"));
        state.setSource("current",false);
        assertTrue(loader.buildMemoryPrompt(ws,"代理隧道",state,true).contains("[memory_3]"));
    }

    @Test public void multipleSourcesRemainEligibleAndNewRevisionCanReturn() {
        MemoryIndex index = new MemoryIndex();
        MemoryEntry entry = entry(1,"多来源","current");
        entry.setSessionRefs(Arrays.asList("current","past"));
        store.writeDetail(ws,entry);
        index.getMemories().add(entry);
        store.saveIndex(ws,index);
        MemoryPromptState state = new MemoryPromptState();
        state.setSource("current",true);
        MemoryLoader loader = new MemoryLoader(store,config);
        assertTrue(loader.buildMemoryPrompt(ws,"多来源",state,false).contains("[memory_1]"));
        assertEquals("",loader.buildMemoryPrompt(ws,"多来源",state,false));
        store.updateMemory(ws,index,entry,next -> next.setSummary("已经更新"));
        assertTrue(loader.buildMemoryPrompt(ws,"多来源",state,false).contains("已经更新"));
    }

    @Test public void oversizedHitIsSkippedWithoutUnrelatedFiller() {
        MemoryIndex index = new MemoryIndex();
        MemoryEntry longEntry = entry(1,"构建","a");
        longEntry.setSummary(String.join("",Collections.nCopies(200,"超长")));
        index.getMemories().add(longEntry);
        index.getMemories().add(entry(2,"候选","b"));
        store.saveIndex(ws,index);
        config.setRecallTokenBudget(80);
        config.setRecallLimit(1);
        MemoryPromptState state = new MemoryPromptState();
        state.query("s","构建",MemoryPromptState.Mode.RESTORE);
        String prompt = new MemoryLoader(store,config).buildMemoryPrompt(ws,"构建",state,true);
        assertEquals("",prompt);
    }
}
