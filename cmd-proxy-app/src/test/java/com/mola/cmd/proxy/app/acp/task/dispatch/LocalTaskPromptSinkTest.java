package com.mola.cmd.proxy.app.acp.task.dispatch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClientRegistry;
import com.mola.cmd.proxy.app.acp.task.service.TaskService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class LocalTaskPromptSinkTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test
    public void opensMissingStarweaveSessionAndKeepsReceiptPendingUntilReady() {
        AtomicInteger opens = new AtomicInteger();
        LocalTaskPromptSink sink = new LocalTaskPromptSink(AcpClientRegistry.getInstance(),
                null, (assignee, card) -> fail("Not ready: no card may be projected"),
                assignee -> opens.incrementAndGet());
        JSONObject assignee = new JSONObject();
        assignee.put("groupId", "task-test-missing-starweave");
        assignee.put("surface", "STARWEAVE");
        assertFalse(sink.submit(assignee, new JSONObject(), "test"));
        assertEquals(1, opens.get());
        assignee.put("surface", "MOLACHAT");
        assertFalse(sink.submit(assignee, new JSONObject(), "test"));
        assertEquals("Must not start another surface", 1, opens.get());
    }

    @Test public void selfStatusNotificationsProjectWithoutStartingAnotherTurn(){AtomicInteger projected=new AtomicInteger();LocalTaskPromptSink sink=new LocalTaskPromptSink(AcpClientRegistry.getInstance(),null,(assignee,card)->projected.incrementAndGet());JSONObject assignee=new JSONObject();assignee.put("groupId","missing-is-fine-for-projection");JSONObject card=new JSONObject();card.put("eventType","TASK_STATUS_CHANGED");card.put("status","COMPLETED");card.put("actorType","AGENT");assertTrue(sink.submit(assignee,card,"must not be sent"));assertEquals(1,projected.get());}
    @Test public void publisherCompletionOpensSessionInsteadOfOnlyProjectingAgentStatus() {
        AtomicInteger opens = new AtomicInteger();
        LocalTaskPromptSink sink = new LocalTaskPromptSink(AcpClientRegistry.getInstance(), null,
                (recipient, card) -> fail("Publisher notification must start a turn"),
                recipient -> opens.incrementAndGet());
        JSONObject recipient = new JSONObject();
        recipient.put("groupId", "missing-task-publisher");recipient.put("surface", "STARWEAVE");
        JSONObject card = new JSONObject();card.put("eventType", "TASK_STATUS_CHANGED");
        card.put("status", "COMPLETED");card.put("actorType", "AGENT");card.put("recipientRole", "PUBLISHER");
        com.mola.cmd.proxy.app.acp.acpclient.PromptOptions options = LocalTaskPromptSink.taskOptions(card);
        assertFalse(options.isTaskTurn());
        assertNull(options.getTaskId());
        assertTrue(options.isTaskNotification());
        assertFalse(options.isTaskControl());
        assertTrue(options.forNewSession().isTaskNotification());
        assertFalse(sink.submit(recipient, card, "completion"));
        assertEquals(1, opens.get());
    }

    @Test public void firstExecutionDeliveryRecordsTheSessionWithoutChangingTheRevision() throws Exception {
        try (TaskService service = new TaskService(temporary.newFolder().toPath(), "instance")) {
            JSONObject task = service.create(JSON.parseObject(
                    "{name:'Task',creatorName:'User',requestId:'task',target:{type:'AGENT',agentId:'worker'}}"))
                    .getJSONObject("task");
            String taskId = task.getString("id");
            service.getRepository().assign(taskId, JSON.parseObject("{agentId:'worker',surface:'STARWEAVE'}"));
            JSONObject assigned = service.get(taskId, new JSONObject()).getJSONObject("task");
            LocalTaskPromptSink sink = new LocalTaskPromptSink(AcpClientRegistry.getInstance(), null,
                    (recipient, card) -> {}, service, null);
            JSONObject card = JSON.parseObject("{eventType:'TASK_ASSIGNED',eventId:'assignment'}");
            card.put("taskId", taskId);
            sink.deliveryOptions(card).getTaskSessionRecorder().accept("delivered", "delivered-ref");
            card.put("eventType", "TASK_CONTENT_CHANGED");
            sink.deliveryOptions(card).getTaskSessionRecorder().accept("another-session", "another-ref");
            card.put("recipientRole", "PUBLISHER");
            assertNull(sink.deliveryOptions(card).getTaskSessionRecorder());
            JSONObject current = service.get(taskId, new JSONObject()).getJSONObject("task");
            assertEquals("delivered", current.getJSONObject("targetSession").getString("session_id"));
            assertEquals("delivered-ref", current.getJSONObject("targetSession").getString("session_ref"));
            assertEquals(assigned.getLong("revision"), current.getLong("revision"));
            assertEquals(assigned.getLong("contentVersion"), current.getLong("contentVersion"));
        }
    }
}
