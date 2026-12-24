package com.mola.cmd.proxy.app.acp.starweave;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/** Durable replica identities. A deleted WeCom replica reserves its address for the same chat. */
final class StarweaveReplicaStore {
    private final Path path;
    private final List<Replica> replicas = new ArrayList<>();
    private final JSONObject titles = new JSONObject();

    StarweaveReplicaStore(Path path) {
        this.path = path;
        if (!Files.exists(path)) return;
        try {
            JSONObject data = JSON.parseObject(new String(Files.readAllBytes(path), java.nio.charset.StandardCharsets.UTF_8));
            JSONArray rows = data.getJSONArray("replicas");
            if (rows != null) {
                for (Object row : rows) replicas.add(JSON.toJavaObject((JSONObject) row, Replica.class));
            }
            JSONObject persistedTitles = data.getJSONObject("titles");
            if (persistedTitles != null) titles.putAll(persistedTitles);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    synchronized Replica allocate(String source, String binding, String requestId,
                                  String title, Predicate<String> configuredName) {
        Replica previous = null;
        int largest = 0;
        for (Replica replica : replicas) {
            if (!source.equals(replica.source)) continue;
            if (!replica.deleted) largest = Math.max(largest, replica.number);
            if (binding != null && binding.equals(replica.binding)) previous = replica;
            if (requestId != null && requestId.equals(replica.requestId)) {
                if (replica.deleted) throw new IllegalStateException("会话已删除");
                return replica;
            }
        }
        if (previous != null && !previous.deleted) return previous;
        int number = previous == null ? Math.incrementExact(largest) : previous.number;
        String address = previous == null ? source + "[" + number + "]" : previous.address;
        while (previous == null && (configuredName.test(address) || hasAddress(address)
                || reservedByChat(source, number))) {
            number = Math.incrementExact(number);
            address = source + "[" + number + "]";
        }
        if (configuredName.test(address)) throw new IllegalStateException("会话地址已被智能体占用");
        Replica replica = new Replica();
        replica.id = UUID.randomUUID().toString();
        replica.source = source;
        replica.number = number;
        replica.address = address;
        replica.binding = binding;
        replica.requestId = requestId;
        replica.initialTitle = title;
        replicas.add(replica);
        try {
            save();
        } catch (RuntimeException failure) {
            replicas.remove(replicas.size() - 1);
            throw failure;
        }
        return replica;
    }

    synchronized List<Replica> active() {
        List<Replica> result = new ArrayList<>();
        for (Replica replica : replicas) if (!replica.deleted) result.add(replica);
        return result;
    }

    synchronized boolean hasAddress(String address) {
        for (Replica replica : replicas) {
            if (replica.address.equals(address) && (!replica.deleted || replica.binding != null)) return true;
        }
        return false;
    }

    private boolean reservedByChat(String source, int number) {
        for (Replica replica : replicas) {
            if (replica.binding != null && replica.number == number && replica.source.equals(source)) return true;
        }
        return false;
    }

    synchronized void delete(Replica replica) {
        replica.deleted = true;
        try {
            save();
        } catch (RuntimeException failure) {
            replica.deleted = false;
            throw failure;
        }
    }

    synchronized void renameSource(String from, String to) {
        if (Objects.equals(from, to)) return;
        List<Replica> changed = new ArrayList<>();
        for (Replica replica : replicas) {
            if (!from.equals(replica.source)) continue;
            replica.source = to;
            changed.add(replica);
        }
        if (changed.isEmpty()) return;
        try {
            save();
        } catch (RuntimeException failure) {
            for (Replica replica : changed) replica.source = from;
            throw failure;
        }
    }

    synchronized String title(String groupId, String fallback) {
        String stored = titles.getString(groupId);
        return stored == null ? fallback : stored;
    }

    synchronized void setTitleIfAbsent(String groupId, String title) {
        if (titles.containsKey(groupId)) return;
        titles.put(groupId, title);
        try {
            save();
        } catch (RuntimeException failure) {
            titles.remove(groupId);
            throw failure;
        }
    }

    private void save() {
        try {
            Files.createDirectories(path.getParent());
            JSONObject data = new JSONObject();
            data.put("replicas", replicas);
            data.put("titles", titles);
            Path temporary = Files.createTempFile(path.getParent(), "replicas-", ".tmp");
            try {
                Files.write(temporary, JSON.toJSONBytes(data));
                try {
                    Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static final class Replica {
        public String id;
        public volatile String source;
        public int number;
        public String address;
        public String binding;
        public String requestId;
        public String initialTitle;
        public volatile boolean deleted;
    }
}
