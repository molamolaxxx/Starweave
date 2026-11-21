package com.mola.cmd.proxy.app.acp.acpclient;

import com.mola.cmd.proxy.app.acp.talkto.TalkToDispatcher;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToMessage;
import org.junit.Test;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class AcpClientTalkToInterruptTest {
    @Test public void defaultQueuesWithoutCancellingAndKeepsFifo() {
        TalkToDispatcher dispatcher = dispatcher(false);
        BusyClient client = new BusyClient();
        for (int i = 0; i < 3; i++) {
            assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.QUEUED,
                    dispatcher.deliverInbound("route", client, message(i)).getStatus());
        }
        assertEquals(0, client.cancels);
        for (int i = 0; i < 3; i++) assertEquals("message-" + i,
                dispatcher.pollInbox("route").getContent());
    }

    @Test public void simultaneousMessagesCancelOnceAndAllRemainQueued() throws Exception {
        TalkToDispatcher dispatcher = dispatcher(true);
        BusyClient client = new BusyClient();
        ExecutorService executor = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TalkToDispatcher.InboundDeliveryResult>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                final int index = i;
                results.add(executor.submit(() -> { start.await();
                    return dispatcher.deliverInbound("route", client, message(index)); }));
            }
            start.countDown();
            for (Future<TalkToDispatcher.InboundDeliveryResult> result : results) {
                assertTrue(result.get(5, TimeUnit.SECONDS).isInterruptRequested());
            }
            assertEquals(1, client.cancels);
            Set<String> received = new HashSet<>();
            TalkToMessage message;
            while ((message = dispatcher.pollInbox("route")) != null) received.add(message.getContent());
            assertEquals(8, received.size());
        } finally { executor.shutdownNow(); }
    }

    @Test public void cancellationFailureKeepsMessageAndAllowsRetry() {
        TalkToDispatcher dispatcher = dispatcher(true);
        BusyClient client = new BusyClient();
        client.failCancel = true;
        TalkToDispatcher.InboundDeliveryResult first = dispatcher.deliverInbound("route", client, message(1));
        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.QUEUED, first.getStatus());
        assertFalse(first.isInterruptRequested());
        client.failCancel = false;
        assertTrue(dispatcher.deliverInbound("route", client, message(2)).isInterruptRequested());
        assertEquals(2, client.cancels);
        assertEquals("message-1", dispatcher.pollInbox("route").getContent());
        assertEquals("message-2", dispatcher.pollInbox("route").getContent());
    }

    @Test public void fullInboxNeverCancelsCurrentTurn() {
        TalkToDispatcher dispatcher = dispatcher(false);
        BusyClient client = new BusyClient();
        for (int i = 0; i < 10; i++) dispatcher.deliverInbound("route", client, message(i));
        dispatcher.setInterruptWhenBusy(true);
        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.REJECTED,
                dispatcher.deliverInbound("route", client, message(11)).getStatus());
        assertEquals(0, client.cancels);
    }

    @Test public void readyClientReceivesDirectlyWithoutCancellation() {
        TalkToDispatcher dispatcher = dispatcher(true);
        BusyClient client = new BusyClient();
        client.state.set(AbstractAcpClient.State.READY);
        assertEquals(TalkToDispatcher.InboundDeliveryResult.Status.DIRECT,
                dispatcher.deliverInbound("route", client, message(1)).getStatus());
        assertEquals(0, client.cancels);
        assertEquals(1, client.sends);
    }

    private static TalkToMessage message(int index) { return new TalkToMessage("sender", "message-" + index, 0); }
    private static TalkToDispatcher dispatcher(boolean interrupt) {
        TalkToDispatcher dispatcher = new TalkToDispatcher(Collections.emptyMap(),
                AcpClientRegistry.getInstance(), Collections.emptyMap());
        dispatcher.setInterruptWhenBusy(interrupt);
        return dispatcher;
    }
    private static class BusyClient extends AcpClient {
        int cancels, sends;
        boolean failCancel;
        BusyClient() { super(".", "interrupt-test", null); state.set(AbstractAcpClient.State.BUSY); }
        @Override public synchronized void cancel() throws IOException {
            cancels++;
            if (failCancel) throw new IOException("test cancel failure");
        }
        @Override public void send(String input, List<Map<String, String>> files, PromptOptions options) { sends++; }
    }
}
