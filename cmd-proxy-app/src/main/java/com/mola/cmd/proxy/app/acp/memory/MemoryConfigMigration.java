package com.mola.cmd.proxy.app.acp.memory;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.channel.ChannelConfigFileStore;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Startup-only upgrade of configured memory blocks. Never enable an absent block. */
public final class MemoryConfigMigration {
    private static final List<String> OBSOLETE = Arrays.asList(
            "maxEntriesPerProject", "maxColdEntries", "projectExpireDays", "indexMaxLines");

    private MemoryConfigMigration() {}

    public static void upgrade(Path path) throws IOException {
        ChannelConfigFileStore.updateConfig(path, root -> {
            JSONArray robots = root.getJSONArray("robots");
            if (robots == null) return;
            MemoryConfig defaults = new MemoryConfig();
            for (int i = 0; i < robots.size(); i++) {
                JSONObject robot = robots.getJSONObject(i);
                if (robot == null || !(robot.get("memory") instanceof JSONObject)) continue;
                JSONObject memory = robot.getJSONObject("memory");
                boolean legacy = !memory.containsKey("capacity") || OBSOLETE.stream().anyMatch(memory::containsKey);
                if (memory.getIntValue("recallPolicyVersion") < defaults.getRecallPolicyVersion()) {
                    if (!memory.containsKey("recallLimit") || memory.getIntValue("recallLimit") == 10) {
                        memory.put("recallLimit", defaults.getRecallLimit());
                    }
                    memory.put("recallPolicyVersion", defaults.getRecallPolicyVersion());
                }
                if (!legacy) continue;
                OBSOLETE.forEach(memory::remove);
                if (memory.containsKey("enabled")) {
                    Boolean enabled = memory.getBoolean("enabled");
                    memory.remove("enabled");
                    memory.putIfAbsent("readEnabled", enabled);
                    memory.putIfAbsent("writeEnabled", enabled);
                }
                memory.put("capacity", defaults.getCapacity());
                memory.put("recallLimit", defaults.getRecallLimit());
                memory.put("recallTokenBudget", defaults.getRecallTokenBudget());
                memory.put("dynamicRecallEnabled", defaults.isDynamicRecallEnabled());
                memory.put("extractIntervalTurns", defaults.getExtractIntervalTurns());
                memory.put("subClientTimeout", defaults.getSubClientTimeout());
                memory.put("dreamMinHours", defaults.getDreamMinHours());
                memory.put("dreamMinSessions", defaults.getDreamMinSessions());
            }
        });
    }
}
