package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

final class MemoryVectors {
    private static final int MAGIC = 0x4d564331;
    private static final int MAX_SCOPES = 8;
    private static final int BATCH = 16;
    private static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static final Map<Path, Scope> SCOPES = new LinkedHashMap<>(16, .75f, true);
    private static final Semaphore QUERY_SLOTS = new Semaphore(4, true);
    private static final long QUERY_TIMEOUT = TimeUnit.MILLISECONDS.toNanos(2500);
    // One pending job per persisted scope, regardless of how many times it is written.
    private static final Map<Path, Job> JOBS = new HashMap<>();
    private static RefreshProgress manualRefresh = new RefreshProgress(Collections.emptySet());
    private static final ScheduledThreadPoolExecutor BUILDER = new ScheduledThreadPoolExecutor(2, task -> {
        Thread thread = new Thread(task, "memory-vector-index");
        thread.setDaemon(true);
        return thread;
    });

    static void indexCommitted(Path path) {
        if (MemoryEmbeddingSettings.current().vectorPercent > 0) {
            enqueue(path, MemoryEmbeddingSettings::current, true);
        }
    }

    static Map<String, Object> refresh(Collection<Path> indexes) {
        if (MemoryEmbeddingSettings.current().vectorPercent == 0) {
            throw new IllegalStateException("请先保存 Embedding 配置，并将向量比例设为大于 0%");
        }
        synchronized (JOBS) {
            if (manualRefresh.pending.isEmpty()) {
                Set<Path> paths = new LinkedHashSet<>();
                for (Path path : indexes) paths.add(path.toAbsolutePath().normalize());
                manualRefresh = new RefreshProgress(paths);
                for (Path path : paths) enqueue(path, MemoryEmbeddingSettings::current, false);
            }
            return manualRefresh.snapshot();
        }
    }

    static Map<String, Object> refreshProgress() {
        synchronized (JOBS) {
            return manualRefresh.snapshot();
        }
    }

    private static final class RefreshProgress {
        final Set<Path> pending;
        final Set<Path> retrying = new HashSet<>();
        final int scopes;
        int completed;
        int cancelled;

        RefreshProgress(Set<Path> paths) {
            pending = new HashSet<>(paths);
            scopes = pending.size();
        }

        void finish(Path path, boolean retry, boolean success) {
            if (!pending.contains(path)) return;
            if (retry) {
                retrying.add(path);
                return;
            }
            pending.remove(path);
            retrying.remove(path);
            if (success) completed++;
            else cancelled++;
        }

        Map<String, Object> snapshot() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("scopes", scopes);
            result.put("pending", pending.size());
            result.put("completed", completed);
            result.put("retrying", retrying.size());
            result.put("cancelled", cancelled);
            return result;
        }
    }

    static void enqueue(Path path, Supplier<MemoryEmbeddingSettings> settings, boolean changed) {
        Path key = path.toAbsolutePath().normalize();
        synchronized (JOBS) {
            Job current = JOBS.get(key);
            if (current == null) {
                Job job = new Job(key, settings);
                JOBS.put(key, job);
                BUILDER.execute(() -> run(job));
            } else if (changed) {
                current.revision++;
            }
        }
    }

    private static void run(Job job) {
        long revision = job.revision;
        boolean retry = false;
        boolean completed = false;
        Scope scope = null;
        try {
            MemoryEmbeddingSettings settings = job.settings.get();
            if (settings.vectorPercent == 0) return;
            scope = scope(job.path);
            if (scope == null) {
                retry = true;
                return;
            }
            List<Document> docs = documents(MemoryFileStore.readIndexForVectors(job.path).getMemories());
            String profile = profile(settings);
            synchronized (scope) {
                scope.running = true;
                selectProfile(scope, profile);
            }
            completed = build(scope, profile, docs, settings, () -> {
                MemoryEmbeddingSettings current = job.settings.get();
                return job.revision == revision && settings.sameModel(current)
                        && Objects.equals(settings.apiKey, current.apiKey) && current.vectorPercent > 0;
            });
        } catch (IOException | RuntimeException failure) {
            retry = true;
        } finally {
            if (scope != null) {
                synchronized (scope) {
                    scope.running = false;
                    scope.buildFailed = retry;
                }
            }
            synchronized (JOBS) {
                if (job.revision != revision) {
                    BUILDER.execute(() -> run(job));
                } else {
                    manualRefresh.finish(job.path, retry, completed);
                    if (retry) BUILDER.schedule(() -> run(job), RETRY_NANOS, TimeUnit.NANOSECONDS);
                    else JOBS.remove(job.path);
                }
            }
            if (scope != null) {
                synchronized (scope) { scope.notifyAll(); }
            }
        }
    }

    private static final class Job {
        final Path path;
        final Supplier<MemoryEmbeddingSettings> settings;
        volatile long revision;

        Job(Path path, Supplier<MemoryEmbeddingSettings> settings) {
            this.path = path;
            this.settings = settings;
        }
    }

    static final class Result {
        final String status;
        final int indexed;
        final int total;
        final int weight;
        final Map<String, Double> scores;

        Result(String status, int indexed, int total, int weight, Map<String, Double> scores) {
            this.status = status;
            this.indexed = indexed;
            this.total = total;
            this.weight = weight;
            this.scores = scores;
        }
    }

    private static Result status(String status, int indexed, int total, int weight) {
        return new Result(status, indexed, total, weight, Collections.emptyMap());
    }

    static Result search(Path path, List<Document> docs, String query) {
        return search(path, docs, query, MemoryEmbeddingSettings::current);
    }

    static List<Document> documents(List<MemoryEntry> entries) {
        List<Document> docs = new ArrayList<>();
        for (MemoryEntry entry : entries) {
            if (!entry.isPinned()) docs.add(new Document(entry));
        }
        return docs;
    }

    static Result search(Path path, List<Document> docs, String query,
                         Supplier<MemoryEmbeddingSettings> configuration) {
        MemoryEmbeddingSettings settings = configuration.get();
        if (settings.vectorPercent == 0) return status("disabled", 0, 0, 0);
        if (docs.isEmpty()) return status("empty", 0, 0, settings.vectorPercent);
        long deadline = System.nanoTime() + QUERY_TIMEOUT;
        Path key = path.toAbsolutePath().normalize();
        Scope scope = scope(key);
        if (scope == null) return status("unavailable", 0, docs.size(), settings.vectorPercent);
        String profile = profile(settings);
        Map<String, Vector> ready;
        int count;
        String state;
        try {
            synchronized (scope) {
                selectProfile(scope, profile);
                if (!scope.loaded) {
                    scope.vectors = load(scope.file, profile, docs);
                    scope.loaded = true;
                }
                count = countValid(docs, scope.vectors);
                while (count == 0 && !scope.buildFailed && buildPending(key)
                        && deadline - System.nanoTime() > 0 && profile.equals(scope.profile)) {
                    TimeUnit.NANOSECONDS.timedWait(scope, deadline - System.nanoTime());
                    count = countValid(docs, scope.vectors);
                }
                if (!profile.equals(scope.profile)) return status("unavailable", 0, docs.size(), settings.vectorPercent);
                ready = scope.vectors;
                state = count == docs.size() ? "ready" : count > 0 ? "partial"
                        : scope.buildFailed ? "unavailable" : buildPending(key) ? "building" : "missing";
                if (count == 0 || query == null || query.trim().isEmpty()) {
                    return status(state, count, docs.size(), settings.vectorPercent);
                }
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || !QUERY_SLOTS.tryAcquire(remaining, TimeUnit.NANOSECONDS)) {
                return status("unavailable", count, docs.size(), settings.vectorPercent);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return status("unavailable", 0, docs.size(), settings.vectorPercent);
        }
        try {
            MemoryEmbeddingSettings current = configuration.get();
            if (!settings.sameModel(current) || !Objects.equals(settings.apiKey, current.apiKey)
                    || current.vectorPercent == 0) {
                return status("unavailable", count, docs.size(), settings.vectorPercent);
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return status("unavailable", count, docs.size(), settings.vectorPercent);
            float[] needle = MemoryEmbeddingClient.embedQuery(settings, bound(query, 4000), remaining);
            current = configuration.get();
            if (!settings.sameModel(current) || current.vectorPercent == 0) {
                return status("unavailable", count, docs.size(), settings.vectorPercent);
            }
            Map<String, Double> scores = new HashMap<>();
            for (Document doc : docs) {
                Vector match = ready.get(doc.id);
                if (match == null || !doc.hash.equals(match.hash)) continue;
                float[] vector = match.values;
                if (vector.length != needle.length) {
                    synchronized (scope) {
                        if (scope.vectors == ready) {
                            scope.vectors = Collections.emptyMap();
                            scope.loaded = true;
                        }
                    }
                    return status("unavailable", 0, docs.size(), settings.vectorPercent);
                }
                double score = 0;
                for (int i = 0; i < needle.length; i++) score += (double) needle[i] * vector[i];
                scores.put(doc.id, Math.max(-1, Math.min(1, score)));
            }
            return new Result(state, count, docs.size(), current.vectorPercent, scores);
        } catch (IOException e) {
            return status("unavailable", count, docs.size(), settings.vectorPercent);
        } finally {
            QUERY_SLOTS.release();
        }
    }

    private static boolean buildPending(Path key) {
        synchronized (JOBS) {
            return JOBS.containsKey(key);
        }
    }

    private static String profile(MemoryEmbeddingSettings settings) {
        return hash("v1\n" + settings.endpoint + "\n" + settings.model + "\n" + settings.dimensions);
    }

    private static void selectProfile(Scope scope, String profile) {
        if (profile.equals(scope.profile)) return;
        scope.profile = profile;
        scope.vectors = Collections.emptyMap();
        scope.loaded = false;
        scope.buildFailed = false;
    }

    private static synchronized Scope scope(Path path) {
        path = path.toAbsolutePath().normalize();
        Scope scope = SCOPES.get(path);
        if (scope != null) return scope;
        if (SCOPES.size() >= MAX_SCOPES) {
            Iterator<Scope> scopes = SCOPES.values().iterator();
            while (scopes.hasNext()) {
                if (!scopes.next().running) {
                    scopes.remove();
                    break;
                }
            }
            if (SCOPES.size() >= MAX_SCOPES) return null;
        }
        scope = new Scope(path.resolveSibling(".memory-vectors.bin"));
        SCOPES.put(path, scope);
        return scope;
    }

    private static int countValid(List<Document> docs, Map<String, Vector> vectors) {
        int count = 0;
        for (Document doc : docs) {
            Vector vector = vectors.get(doc.id);
            if (vector != null && doc.hash.equals(vector.hash)) count++;
        }
        return count;
    }

    private static boolean build(Scope scope, String profile, List<Document> docs, MemoryEmbeddingSettings settings,
                              BooleanSupplier active) throws IOException {
        Map<String, Vector> existing;
        synchronized (scope) {
            if (!profile.equals(scope.profile)) return false;
            existing = scope.loaded ? scope.vectors : null;
        }
        boolean loadedFromDisk = existing == null;
        if (loadedFromDisk) existing = load(scope.file, profile, docs);
        Map<String, Vector> built = new HashMap<>();
        List<Document> missing = new ArrayList<>();
        for (Document doc : docs) {
            Vector vector = existing.get(doc.id);
            if (vector != null && doc.hash.equals(vector.hash)) built.put(doc.id, vector);
            else missing.add(doc);
        }
        if (!active.getAsBoolean() || !publish(scope, profile, built)) return false;
        boolean restarted = false;
        for (int offset = 0; offset < missing.size(); offset += BATCH) {
            if (!active.getAsBoolean() || !profile.equals(scope.profile)) return false;
            List<Document> batch = missing.subList(offset, Math.min(offset + BATCH, missing.size()));
            List<String> inputs = new ArrayList<>();
            for (Document doc : batch) inputs.add(doc.text);
            float[][] vectors = MemoryEmbeddingClient.embedBatch(settings, inputs);
            if (!built.isEmpty() && built.values().iterator().next().values.length != vectors[0].length) {
                if (restarted) throw new IOException("Inconsistent embedding dimensions");
                restarted = true;
                missing = new ArrayList<>(docs);
                built.clear();
                offset = -BATCH;
                if (!active.getAsBoolean() || !publish(scope, profile, built)) return false;
                continue;
            }
            for (int i = 0; i < batch.size(); i++) {
                Document doc = batch.get(i);
                built.put(doc.id, new Vector(doc.hash, vectors[i]));
            }
            if (!active.getAsBoolean() || !publish(scope, profile, built)) return false;
        }
        if (!profile.equals(scope.profile) || !active.getAsBoolean()) return false;
        if (loadedFromDisk || !missing.isEmpty() || !existing.keySet().equals(built.keySet())) {
            if (built.isEmpty()) Files.deleteIfExists(scope.file);
            else save(scope.file, profile, built);
        }
        return true;
    }

    private static String hash(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String bound(String text, int limit) {
        if (text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end);
    }

    private static boolean publish(Scope scope, String profile, Map<String, Vector> built) {
        synchronized (scope) {
            if (!profile.equals(scope.profile)) return false;
            scope.vectors = new HashMap<>(built);
            scope.loaded = true;
            scope.notifyAll();
            return true;
        }
    }

    private static Map<String, Vector> load(Path file, String profile, List<Document> docs) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Collections.emptyMap();
        Map<String, String> expected = new HashMap<>();
        for (Document doc : docs) expected.put(doc.id, doc.hash);
        Map<String, Vector> result = new HashMap<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)))) {
            if (in.readInt() != MAGIC || !profile.equals(in.readUTF())) return result;
            int size = in.readInt(), dimension = in.readInt();
            if (size < 1 || size > 10000 || dimension < 1 || dimension > MemoryEmbeddingSettings.MAX_DIMENSIONS
                    || (long) size * dimension * 4 > Files.size(file)) return result;
            for (int row = 0; row < size; row++) {
                String id = in.readUTF(), hash = in.readUTF();
                if (!hash.equals(expected.get(id))) {
                    for (int i = 0; i < dimension; i++) in.readFloat();
                    continue;
                }
                float[] vector = new float[dimension];
                for (int i = 0; i < dimension; i++) {
                    vector[i] = in.readFloat();
                    if (!Float.isFinite(vector[i])) return Collections.emptyMap();
                }
                result.put(id, new Vector(hash, vector));
            }
            return result;
        } catch (IOException ignored) {
            return Collections.emptyMap();
        }
    }

    private static void save(Path file, String profile, Map<String, Vector> vectors) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), ".memory-vectors-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                out.writeInt(MAGIC);
                out.writeUTF(profile);
                out.writeInt(vectors.size());
                out.writeInt(vectors.values().iterator().next().values.length);
                for (Map.Entry<String, Vector> entry : vectors.entrySet()) {
                    out.writeUTF(entry.getKey());
                    out.writeUTF(entry.getValue().hash);
                    for (float value : entry.getValue().values) out.writeFloat(value);
                }
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static final class Scope {
        final Path file;
        volatile String profile;
        volatile boolean running;
        boolean loaded;
        boolean buildFailed;
        Map<String, Vector> vectors = Collections.emptyMap();
        Scope(Path file) { this.file = file; }
    }

    static final class Document {
        final String id;
        final String text;
        final String hash;
        Document(MemoryEntry entry) {
            id = entry.getId();
            String tags = entry.getTags() == null ? "" : String.join(", ", entry.getTags());
            text = "标题 " + bound(Objects.toString(entry.getTitle(), ""), 512)
                    + "\n标签 " + bound(tags, 512) + "\n概要 " + bound(Objects.toString(entry.getSummary(), ""), 3000);
            hash = hash(text);
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Document)) return false;
            Document document = (Document) other;
            return id.equals(document.id) && hash.equals(document.hash);
        }

        @Override public int hashCode() {
            return Objects.hash(id, hash);
        }
    }

    private static final class Vector {
        final String hash;
        final float[] values;
        Vector(String hash, float[] values) {
            this.hash = hash;
            this.values = values;
        }
    }
}
