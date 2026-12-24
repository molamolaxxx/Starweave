package com.mola.cmd.proxy.app.acp.acpclient.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import org.junit.Test;
import static org.junit.Assert.*;

public class JavaPiAgentProviderTest {
    @Test public void routesProviderAndPreservesLegacyDefaults() {
        assertSame(AgentProviderRouter.getInstance().resolve("JAVA_PI_ACP"),
                AgentProviderRouter.getInstance().resolve("  embedded_pi_acp  "));
        AcpRobotParam legacy = com.alibaba.fastjson.JSON.parseObject(
                "{\"agentProvider\":\"EMBEDDED_PI_ACP\",\"embeddedPi\":{\"stateId\":\"existing\"}}", AcpRobotParam.class);
        assertEquals("JAVA_PI_ACP", legacy.getAgentProvider());
        assertEquals("existing", legacy.getEmbeddedPi().getStateId());
        assertEquals(AgentProviderType.KIRO_CLI, AgentProviderType.fromString(null));
        assertEquals("KIRO_CLI", new AcpRobotParam().getAgentProvider());
    }
    @Test public void compactionAndUsageReachExistingProjection() {
        JavaPiAgentProvider provider = new JavaPiAgentProvider();
        for (String status : new String[]{"in_progress", "completed", "failed"}) {
            JsonObject event = JsonParser.parseString("{\"method\":\"session/update\",\"params\":{\"update\":{\"sessionUpdate\":\"tool_call_update\",\"_meta\":{\"starweaveCompaction\":{\"status\":\"" + status + "\"}}}}}").getAsJsonObject();
            AgentProvider.CompactionSignal signal = provider.detectCompactionSignal(event);
            assertEquals(status.equals("in_progress") ? AgentProvider.CompactionSignal.STARTED : status.equals("completed") ? AgentProvider.CompactionSignal.COMPLETED : AgentProvider.CompactionSignal.FAILED, signal);
        }
        JsonObject usage = JsonParser.parseString("{\"method\":\"session/update\",\"params\":{\"update\":{\"sessionUpdate\":\"usage_update\",\"used\":4000,\"size\":16000}}}").getAsJsonObject();
        assertEquals(25, provider.extractContextUsage(usage), .001);
        assertEquals("session/close", provider.getSessionCloseMethod()); assertTrue(provider.closeInputAfterSessionClose());
    }
    @Test public void invalidBudgetsAndStatePathsFailBeforeLaunch() {
        EmbeddedPiConfig config = new EmbeddedPiConfig(); config.setApiKey("test"); config.setContextWindow(4096);
        try { config.validate("model"); fail(); } catch (IllegalArgumentException expected) { }
        config.setContextWindow(128000); config.setStateId("../escape");
        try { config.validate("model"); fail(); } catch (IllegalArgumentException expected) { }
    }
}
