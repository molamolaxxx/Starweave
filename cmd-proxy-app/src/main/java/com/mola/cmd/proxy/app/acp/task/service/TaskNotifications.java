package com.mola.cmd.proxy.app.acp.task.service;

import com.alibaba.fastjson.JSONObject;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Live, best-effort notifications. Each connection only sees post-commit events while subscribed. */
public final class TaskNotifications implements AutoCloseable {
    private final Set<Subscription> subscribers = new HashSet<>();
    private boolean closed;

    public Subscription subscribe() {
        ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(64);
        return subscribe(queue::offer, queue);
    }

    /** The receiver must be nonblocking. */
    public Subscription subscribe(Consumer<String> receiver) {
        return subscribe(receiver, null);
    }

    private synchronized Subscription subscribe(Consumer<String> receiver, ArrayBlockingQueue<String> queue) {
        Subscription subscription = new Subscription(receiver, queue);
        if (closed) subscription.close();
        else subscribers.add(subscription);
        return subscription;
    }

    synchronized void publish(JSONObject event) {
        if (event == null) return;
        String payload = event.toJSONString();
        for (Subscription subscription : subscribers) subscription.receiver.accept(payload);
    }

    @Override public synchronized void close() {
        closed = true;
        for (Subscription subscription : subscribers) subscription.stop();
        subscribers.clear();
    }

    public final class Subscription implements AutoCloseable {
        private final Consumer<String> receiver;
        private final ArrayBlockingQueue<String> queue;
        private volatile boolean stopped;

        private Subscription(Consumer<String> receiver, ArrayBlockingQueue<String> queue) {
            this.receiver = receiver;
            this.queue = queue;
        }

        public String await(long seconds) throws InterruptedException {
            return queue.poll(seconds, TimeUnit.SECONDS);
        }

        public boolean isClosed() { return stopped; }

        private void stop() {
            stopped = true;
            if (queue != null) {
                queue.clear();
                queue.offer("");
            }
        }

        @Override public void close() {
            synchronized (TaskNotifications.this) {
                subscribers.remove(this);
                stop();
            }
        }
    }
}
