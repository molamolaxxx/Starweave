package com.mola.cmd.proxy.app.acp.talkto;

import com.mola.cmd.proxy.app.acp.acpclient.AcpClientIdentity;
import org.junit.Test;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.talkto.model.RemoteMainMessage;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToTrace;
import java.util.Collections;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class TalkToDispatcherRouteKeyTest {

    @Test
    public void revokedRemoteGrantDropsQueuedMessageBeforeConsumption() {
        AcpRobotParam robot = new AcpRobotParam();
        robot.setSharedWithInstanceIds(Collections.singletonList("peer"));
        TalkToDispatcher dispatcher = new TalkToDispatcher(Collections.singletonMap("Agent",robot),
                null, Collections.emptyMap());
        RemoteMainMessage message = new RemoteMainMessage("乙", "Sender", "Agent", "peer",
                "queued", null, TalkToTrace.root());
        org.junit.Assert.assertTrue(dispatcher.offerToInbox("main-group",message));
        robot.setSharedWithInstanceIds(Collections.emptyList());
        assertNull(dispatcher.pollInbox("main-group"));
    }

    @Test
    public void molaChatLocalRouteIncludesExactChatterId() {
        AcpClientIdentity identity = AcpClientIdentity.main(
                "group-a", "Robot A", "Robot A");

        assertEquals("MOLACHAT:chatter-a:Robot B",
                TalkToDispatcher.localRouteKey(identity, "chatter-a", "Robot B"));
        assertEquals("MOLACHAT:chatter-b:Robot B",
                TalkToDispatcher.localRouteKey(identity, "chatter-b", "Robot B"));
    }

    @Test
    public void starweaveLocalRouteUsesStructuredOwnerInsteadOfMolaChatFallback() {
        AcpClientIdentity identity = AcpClientIdentity.starweave(
                "group-sw", "transport-sw", "starweave/robot-a",
                "starweave-instance-a", "Robot A");

        assertEquals("STARWEAVE:starweave-instance-a:Robot B",
                TalkToDispatcher.localRouteKey(identity, "mola-chat-user", "Robot B"));
    }

    @Test
    public void exactLocalResolutionNeverFallsBackToAnotherChatterOrSurface() {
        AcpClientIdentity sender = AcpClientIdentity.main(
                "sender-group", "Robot A", "Robot A");
        Map<String, String> routes = new HashMap<>();
        routes.put("Robot B", "legacy-first-group");
        routes.put("MOLACHAT:chatter-b:Robot B", "mola-b-group");
        routes.put("STARWEAVE:starweave-instance-a:Robot B", "starweave-group");

        assertNull(TalkToDispatcher.resolveLocalTargetGroupId(
                routes, sender, "chatter-a", "Robot B"));
        assertEquals("mola-b-group", TalkToDispatcher.resolveLocalTargetGroupId(
                routes, sender, "chatter-b", "Robot B"));
    }
}
