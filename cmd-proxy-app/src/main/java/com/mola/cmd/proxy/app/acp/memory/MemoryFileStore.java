package com.mola.cmd.proxy.app.acp.memory;

import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mola.cmd.proxy.app.acp.common.PathUtils;
import com.mola.cmd.proxy.app.acp.memory.model.DreamState;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryAction;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import com.mola.starweave.sdk.sync.ResourceFiles;

/**
 * 记忆文件存储层，负责索引和明细文件的 CRUD。
 * <p>
 * 存储结构：
 * <pre>
 * {baseDir}/
 * ├── {workspacePath_hash}/
 * │   ├── MEMORY_INDEX.json
 * │   ├── memories/
 * │   │   ├── user_profile.md
 * │   │   └── ...
 * │   └── archive/
 * └── global/
 * </pre>
 */
public class MemoryFileStore {

    private static final Logger logger = LoggerFactory.getLogger(MemoryFileStore.class);
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 索引专用 Gson：排除 detail 和来源会话，这些只属于明细文件 */
    private static final Gson INDEX_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .setExclusionStrategies(new ExclusionStrategy() {
                private final Set<String> EXCLUDED = new HashSet<>(Arrays.asList("detail", "sessionRefs"));
                @Override
                public boolean shouldSkipField(FieldAttributes f) {
                    return f.getDeclaringClass() == MemoryEntry.class && EXCLUDED.contains(f.getName());
                }
                @Override
                public boolean shouldSkipClass(Class<?> clazz) { return false; }
            })
            .create();
    private static final String INDEX_FILE = "MEMORY_INDEX.json";
    private static final String UPDATE_JOURNAL = ".memory-update.properties";
    private static final String DREAM_STATE_FILE = "DREAM_STATE.json";
    private static final String MEMORIES_DIR = "memories";
    private static final String ARCHIVE_DIR = "archive";
    private static final DateTimeFormatter ISO_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final Pattern DETAIL_FRONTMATTER = Pattern.compile(
            "\\A---\\r?\\n.*?\\r?\\n---\\r?\\n(?:\\r?\\n)?", Pattern.DOTALL);

    private final String baseDir;
    private final boolean writable;
    private final ThreadLocal<MemoryBatch> batch = new ThreadLocal<>();
    private final ThreadLocal<Boolean> indexChanged = new ThreadLocal<>();
    /** scope=robot 时非 null，用于在 workspacePath 下追加 robot 子目录 */
    private final String robotName;

    public MemoryFileStore(String baseDir) {
        this(baseDir, null);
    }

    public MemoryFileStore(String baseDir, String robotName) {
        this(baseDir, robotName, true);
    }

    MemoryFileStore(String baseDir, String robotName, boolean writable) {
        this.writable = writable;
        this.baseDir = baseDir;
        this.robotName = robotName;
    }

    // ==================== 索引操作 ====================

    /**
     * 加载项目的记忆索引，不存在时返回空索引。
     */
    public MemoryIndex loadIndex(String workspacePath) {
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(getProjectDir(workspacePath));
        lock.lock();
        try {
            recoverPending(workspacePath);
            MemoryIndex index = readIndex(workspacePath);
            if (writable && batch.get() == null) migrateExtractedNames(workspacePath, index);
            return index;
        } catch (IOException e) {
            throw new IllegalStateException("无法恢复未完成的记忆更新", e);
        } finally {
            lock.unlock();
        }
    }

    private void recoverPending(String workspace) throws IOException {
        Path root = getProjectDir(workspace);
        MemoryBatch pending = new MemoryBatch(root);
        if (!writable && (pending.pending() || Files.exists(root.resolve(UPDATE_JOURNAL))))
            throw new IOException("Pending memory recovery requires write access");
        recoverUpdate(workspace);
        if (batch.get() == null && pending.pending()) {
            pending.recover();
            checkpoint(getIndexFilePath(workspace));
        }
    }

    <T> T transaction(String workspace, java.util.function.Supplier<T> operation) {
        Path root = getProjectDir(workspace);
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(root);
        lock.lock();
        try {
            if (!writable) throw new IllegalStateException("Read-only memory");
            if (batch.get() != null) return operation.get();
            recoverPending(workspace);
            readIndex(workspace);
            MemoryBatch pending = new MemoryBatch(root);
            pending.remember(getIndexFilePath(workspace));
            batch.set(pending);
            try {
                T result = operation.get();
                pending.commit();
                checkpoint(getIndexFilePath(workspace));
                if (Boolean.TRUE.equals(indexChanged.get())) enqueueVectorUpdate(getIndexFilePath(workspace));
                return result;
            } finally {
                batch.remove();
                indexChanged.remove();
                recoverPending(workspace);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Memory transaction failed", failure);
        } finally {
            lock.unlock();
        }
    }

    private void remember(Path path) throws IOException {
        if (batch.get() != null) batch.get().remember(path);
    }

    private void checkpoint(Path index) {
        if (batch.get() != null && new MemoryBatch(index.getParent()).pending()) return;
        try { MemoryMigration.checkpoint(index); }
        catch (IOException failure) { logger.warn("记忆索引已提交，创建恢复副本失败", failure); }
    }

    private MemoryIndex readIndex(String workspacePath) {
        return readIndexFile(getIndexFilePath(workspacePath));
    }

    static MemoryIndex readIndexForVectors(Path path) throws IOException {
        Path root = path.getParent();
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(root);
        lock.lock();
        try {
            if (new MemoryBatch(root).pending() || Files.exists(root.resolve(UPDATE_JOURNAL))) {
                throw new IOException("Memory index recovery is pending");
            }
            return new MemoryFileStore(root.toString(), null, false).readIndexFile(path);
        } finally {
            lock.unlock();
        }
    }

    public static void enqueueVectorUpdate(Path indexPath) {
        MemoryVectors.indexCommitted(indexPath);
    }

    public static Map<String, Object> refreshVectorIndexes(Collection<Path> indexes) {
        return MemoryVectors.refresh(indexes);
    }

    public static Map<String, Object> vectorRefreshProgress() {
        return MemoryVectors.refreshProgress();
    }

    private void indexWritten(Path indexPath) {
        if (batch.get() == null) enqueueVectorUpdate(indexPath);
        else indexChanged.set(true);
    }

    private static boolean vectorInputsChanged(MemoryIndex before, MemoryIndex after) {
        List<MemoryEntry> old = before.getMemories(), next = after.getMemories();
        if (old.size() != next.size()) return true;
        for (int i = 0; i < old.size(); i++) {
            if (vectorInputChanged(old.get(i), next.get(i))) return true;
        }
        return false;
    }

    private static boolean vectorInputChanged(MemoryEntry before, MemoryEntry after) {
        if (before.isPinned() || after.isPinned()) return before.isPinned() != after.isPinned();
        return !Objects.equals(before.getId(), after.getId()) || !Objects.equals(before.getTitle(), after.getTitle())
                || !Objects.equals(before.getTags(), after.getTags())
                || !Objects.equals(before.getSummary(), after.getSummary());
    }

    private MemoryIndex readIndexFile(Path path) {
        if (Files.notExists(path) && Files.notExists(path.resolveSibling("backups").resolve("current.sha256")))
            return new MemoryIndex();
        try {
            byte[] bytes = Files.exists(path) ? Files.readAllBytes(path) : new byte[0];
            com.google.gson.JsonObject json;
            try {
                json = com.google.gson.JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (com.google.gson.JsonParseException | IllegalStateException corrupt) {
                byte[] verified = MemoryMigration.verifiedBackup(path);
                json = com.google.gson.JsonParser.parseString(new String(verified, StandardCharsets.UTF_8)).getAsJsonObject();
                if (writable) {
                    writeAtomically(path.resolveSibling("backups").resolve("corrupt-" + UUID.randomUUID() + ".json"), bytes);
                    writeAtomically(path, verified);
                }
                bytes = verified;
            }
            int version = json.has("version") ? json.get("version").getAsInt() : 1;
            if (version < 1 || version > 2 || !json.has("memories") || !json.get("memories").isJsonArray())
                throw new IOException("Unsupported or incomplete memory index");
            MemoryIndex index = PRETTY_GSON.fromJson(json, MemoryIndex.class);
            Set<String> ids = new HashSet<>();
            for (MemoryEntry entry : index.getMemories()) {
                if (entry == null || entry.getId() == null || entry.getId().trim().isEmpty() || !ids.add(entry.getId()))
                    throw new IOException("Missing or duplicate memory identity");
                entry.initializePolicy();
            }
            boolean legacyTiers = false;
            for (com.google.gson.JsonElement item : json.getAsJsonArray("memories"))
                legacyTiers |= item.getAsJsonObject().remove("status") != null;
            if ((version == 1 || legacyTiers) && writable) {
                if (version == 1 && Files.exists(path.resolveSibling("backups").resolve("current.sha256")))
                    throw new IOException("V1 index replaced an existing V2 scope; check for legacy writers");
                Path backup = path.resolveSibling("backups").resolve("v" + version + "-" + ResourceFiles.hash(bytes) + ".json");
                if (!Files.exists(backup)) writeAtomically(backup, bytes);
                if (!Arrays.equals(bytes, Files.readAllBytes(backup))) throw new IOException("Invalid migration backup");
                // Keep unknown legacy fields in the migration output.
                json.addProperty("version", 2);
                int i = 0;
                for (MemoryEntry entry : index.getMemories()) {
                    com.google.gson.JsonObject row = json.getAsJsonArray("memories").get(i++).getAsJsonObject();
                    INDEX_GSON.toJsonTree(entry).getAsJsonObject().entrySet().forEach(field -> {
                        if (!row.has(field.getKey())) row.add(field.getKey(), field.getValue());
                    });
                }
                if (Files.notExists(path.resolveSibling("ARCHIVE_INDEX.json")))
                    MemoryMigration.inventory(path.getParent(), json.getAsJsonArray("memories"));
                MemoryMigration.invalidate(path);
                writeAtomically(path, INDEX_GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
                checkpoint(path);
            }
            index.setVersion(2);
            return index;
        } catch (Exception e) {
            throw new IllegalStateException("记忆索引异常，停止覆盖: " + path, e);
        }
    }

    /**
     * 保存索引文件。
     */
    public void saveIndex(String workspacePath, MemoryIndex index) {
        Path indexPath = getIndexFilePath(workspacePath);
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(getProjectDir(workspacePath));
        lock.lock();
        try {
            if (!writable) throw new IOException("Read-only memory");
            recoverPending(workspacePath);
            boolean enqueue = !index.getMemories().isEmpty();
            if (Files.exists(indexPath)) {
                enqueue = vectorInputsChanged(readIndex(workspacePath), index);
                if (batch.get() == null) writeAtomically(indexPath.resolveSibling("backups").resolve("previous.json"),
                        Files.readAllBytes(indexPath));
            }
            index.setVersion(2);
            Files.createDirectories(indexPath.getParent());
            index.setLastUpdated(ZonedDateTime.now().format(ISO_FORMATTER));
            MemoryMigration.invalidate(indexPath);
            writeAtomically(indexPath, INDEX_GSON.toJson(index).getBytes(StandardCharsets.UTF_8));
            checkpoint(indexPath);
            if (enqueue) indexWritten(indexPath);
            logger.info("记忆索引已保存: {}, 记忆数={}", indexPath, index.getMemories().size());
        } catch (IOException e) {
            throw new IllegalStateException("保存记忆索引失败: " + indexPath, e);
        } finally {
            lock.unlock();
        }
    }

    // ==================== 明细文件操作 ====================

    /**
     * 写入/更新明细文件（Markdown + Frontmatter 格式）。
     */
    public void writeDetail(String workspacePath, MemoryEntry entry) {
        Path root = getProjectDir(workspacePath).toAbsolutePath().normalize();
        Path memoriesDir = root.resolve(MEMORIES_DIR);
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(root);
        lock.lock();
        try {
            if (!writable) throw new IOException("Read-only memory");
            Files.createDirectories(memoriesDir);
            if (entry.getTags() == null) entry.setTags(new ArrayList<>());
            if (entry.getRelatedSkills() == null) {
                entry.setRelatedSkills(new ArrayList<>());
            }
            Path filePath = detailPath(memoriesDir, entry, Collections.emptySet());

            StringBuilder sb = new StringBuilder();
            sb.append("---\n");
            sb.append("id: ").append(entry.getId()).append("\n");
            sb.append("type: ").append(entry.getType()).append("\n");
            sb.append("title: ").append(entry.getTitle()).append("\n");
            sb.append("tags: [").append(String.join(", ", entry.getTags())).append("]\n");
            if (entry.getRelatedSkills() != null && !entry.getRelatedSkills().isEmpty()) {
                sb.append("relatedSkills: [").append(String.join(", ", entry.getRelatedSkills())).append("]\n");
            }
            sb.append("createdAt: ").append(entry.getCreatedAt()).append("\n");
            sb.append("updatedAt: ").append(entry.getUpdatedAt()).append("\n");
            List<String> sources = sessionRefs(entry);
            if (!sources.isEmpty()) {
                sb.append("session_ref: ").append(new Gson().toJson(sources)).append("\n");
            }
            if (entry.getLastAccessedAt() != null) {
                sb.append("lastAccessedAt: ").append(entry.getLastAccessedAt()).append("\n");
            }
            if (entry.getAccessCount() > 0) {
                sb.append("accessCount: ").append(entry.getAccessCount()).append("\n");
            }
            sb.append("---\n\n");
            sb.append(entry.getDetail() != null ? entry.getDetail() : entry.getSummary());
            sb.append("\n");

            if (entry.getFile() != null
                    && !Paths.get(entry.getFile()).toAbsolutePath().normalize().equals(filePath)) {
                throw new IOException("Memory path changes must use updateMemory: " + entry.getId());
            }
            if (Files.exists(filePath)) {
                String existing = new String(Files.readAllBytes(filePath), StandardCharsets.UTF_8);
                Matcher id = Pattern.compile("(?m)^id: ([^\\r\\n]+)$").matcher(existing);
                if (id.find() ? !Objects.equals(entry.getId(), id.group(1).trim()) : entry.getFile() == null) {
                    throw new IOException("Memory file already belongs to another record: " + filePath);
                }
            }
            remember(filePath);
            writeAtomically(filePath, sb.toString().getBytes(StandardCharsets.UTF_8));
            entry.setFile(filePath.toAbsolutePath().toString());
            logger.info("记忆明细已写入: {}", filePath);
        } catch (IOException e) {
            throw new IllegalStateException("写入记忆明细失败: " + entry.getId(), e);
        } finally {
            lock.unlock();
        }
    }

    /** Commit an update under the same scope lock used by remote resource exchange.
     * The index replacement is the commit point; a journal recovers interrupted renames.
     */
    public void updateMemory(String workspace, MemoryIndex index, MemoryEntry original,
                             Consumer<MemoryEntry> update) {
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(getProjectDir(workspace));
        lock.lock();
        try {
            recoverUpdate(workspace);
            int position = index.getMemories().indexOf(original);
            if (position < 0) throw new IllegalArgumentException("Memory is not in the supplied index");
            MemoryEntry next = PRETTY_GSON.fromJson(PRETTY_GSON.toJson(original), MemoryEntry.class);
            next.setDetail(readDetailBody(original));
            next.setSessionRefs(readSessionRefs(original));
            update.accept(next);
            next.setRevision(original.getRevision() + 1);
            if (!Objects.equals(original.getId(), next.getId())) throw new IOException("Memory identity cannot change");
            Path root = getProjectDir(workspace).toAbsolutePath().normalize();
            Path oldFile = Paths.get(original.getFile()).toAbsolutePath().normalize();
            Path newFile = detailPath(root.resolve(MEMORIES_DIR), next, indexedPaths(index));
            if (!oldFile.getParent().equals(root.resolve(MEMORIES_DIR))) throw new IOException("Memory detail is outside its scope");
            boolean renamed = !oldFile.equals(newFile);
            if (renamed && Files.exists(newFile)) throw new IOException("Memory target already exists: " + newFile);
            Path backup = root.resolve(ARCHIVE_DIR).resolve(UUID.randomUUID() + "-" + oldFile.getFileName());
            remember(oldFile);
            byte[] previousDetail = Files.readAllBytes(oldFile);
            next.setFile(newFile.toString());
            MemoryIndex after = INDEX_GSON.fromJson(INDEX_GSON.toJson(index), MemoryIndex.class);
            after.getMemories().set(position, next);
            after.setLastUpdated(ZonedDateTime.now().format(ISO_FORMATTER));
            byte[] afterBytes = INDEX_GSON.toJson(after).getBytes(StandardCharsets.UTF_8);
            Properties journal = new Properties();
            journal.setProperty("oldFile", oldFile.getFileName().toString());
            journal.setProperty("newFile", newFile.getFileName().toString());
            journal.setProperty("backup", backup.getFileName().toString());
            journal.setProperty("indexHash", ResourceFiles.hash(afterBytes));
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            journal.store(bytes, "Pending memory update");
            // Back up first. Until the journal exists, no active detail or index is changed.
            remember(backup);
            writeAtomically(backup, previousDetail);
            writeAtomically(root.resolve(UPDATE_JOURNAL), bytes.toByteArray());
            try {
                writeDetail(workspace, next);
                if (renamed) Files.delete(oldFile);
                MemoryMigration.invalidate(getIndexFilePath(workspace));
                writeAtomically(getIndexFilePath(workspace), afterBytes);
            } catch (IOException | RuntimeException failure) {
                // An atomic replacement can succeed even if subsequent temporary-file cleanup fails.
                boolean committed = Files.exists(getIndexFilePath(workspace))
                        && ResourceFiles.hash(Files.readAllBytes(getIndexFilePath(workspace))).equals(ResourceFiles.hash(afterBytes));
                try { recoverUpdate(workspace); } catch (IOException recovery) { failure.addSuppressed(recovery); }
                if (!committed) throw failure;
                logger.warn("记忆索引已提交，文件清理失败: " + original.getId(), failure);
            }
            checkpoint(getIndexFilePath(workspace));
            index.getMemories().set(position, next);
            index.setLastUpdated(after.getLastUpdated());
            // Failure to remove a committed journal is safe: the next load finishes cleanup.
            try { recoverUpdate(workspace); }
            catch (IOException cleanup) { logger.warn("记忆更新已提交，恢复记录清理待重试: " + original.getId(), cleanup); }
            if (vectorInputChanged(original, next)) indexWritten(getIndexFilePath(workspace));
        } catch (IOException e) {
            throw new IllegalStateException("记忆更新失败: " + original.getId(), e);
        } finally {
            lock.unlock();
        }
    }

    protected void writeAtomically(Path path, byte[] bytes) throws IOException {
        ResourceFiles.write(path, bytes);
    }

    private void recoverUpdate(String workspace) throws IOException {
        Path root = getProjectDir(workspace).toAbsolutePath().normalize();
        Path pending = root.resolve(UPDATE_JOURNAL);
        if (!Files.exists(pending)) return;
        Properties journal = new Properties();
        try (java.io.InputStream in = Files.newInputStream(pending)) { journal.load(in); }
        Path oldFile = journalFile(root.resolve(MEMORIES_DIR), journal.getProperty("oldFile"));
        Path newFile = journalFile(root.resolve(MEMORIES_DIR), journal.getProperty("newFile"));
        Path backup = journalFile(root.resolve(ARCHIVE_DIR), journal.getProperty("backup"));
        Path index = getIndexFilePath(workspace);
        boolean committed = Files.exists(index)
                && ResourceFiles.hash(Files.readAllBytes(index)).equals(journal.getProperty("indexHash"));
        if (committed) {
            if (!oldFile.equals(newFile)) Files.deleteIfExists(oldFile);
        } else {
            writeAtomically(oldFile, Files.readAllBytes(backup));
            if (!oldFile.equals(newFile)) Files.deleteIfExists(newFile);
        }
        // Remove the journal before its backup so interruption always leaves a recoverable journal.
        Files.delete(pending);
        if (!committed || oldFile.equals(newFile)) Files.deleteIfExists(backup);
    }

    private Path journalFile(Path directory, String name) throws IOException {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\")
                || name.equals(".") || name.equals("..")) throw new IOException("Invalid memory update journal");
        return directory.resolve(name);
    }

    /**
     * 从索引指向的 Markdown 文件读取明细正文，不包含 YAML frontmatter。
     * UPDATE 必须先调用此方法恢复索引中未持久化的 detail，再执行部分字段更新。
     */
    public String readDetailBody(MemoryEntry entry) throws IOException {
        if (entry == null || entry.getFile() == null
                || entry.getFile().trim().isEmpty()) {
            throw new IOException("记忆明细路径为空");
        }
        Path path = Paths.get(entry.getFile());
        if (!Files.isRegularFile(path)) {
            throw new IOException("记忆明细文件不存在: " + path);
        }
        String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        if (!content.startsWith("---")) {
            return trimTrailingLineBreaks(content);
        }
        Matcher matcher = DETAIL_FRONTMATTER.matcher(content);
        if (!matcher.find()) {
            throw new IOException("记忆明细 frontmatter 格式无效: " + path);
        }
        return trimTrailingLineBreaks(content.substring(matcher.end()));
    }

    /** 来源只保存在明细 session_ref 中；更新、合并前须恢复。 */
    public List<String> readSessionRefs(MemoryEntry entry) throws IOException {
        List<String> sources = sessionRefs(entry);
        // Building the reverse index needs only the header, not every Markdown body.
        try (java.io.BufferedReader input = Files.newBufferedReader(Paths.get(entry.getFile()), StandardCharsets.UTF_8)) {
            if (!"---".equals(input.readLine())) return sources;
            StringBuilder header = new StringBuilder("---\n");
            String line;
            while ((line = input.readLine()) != null) {
                header.append(line).append('\n');
                if ("---".equals(line)) break;
            }
            for (String source : parseSessionRefs(header.toString())) addSessionRef(sources, source);
        }
        return sources;
    }

    private List<String> sessionRefs(MemoryEntry entry) {
        List<String> sources = new ArrayList<>();
        if (entry.getSessionRefs() != null) {
            for (String source : entry.getSessionRefs()) addSessionRef(sources, source);
        }
        return sources;
    }

    private static void addSessionRef(List<String> sources, String source) {
        if (source != null && !source.trim().isEmpty() && !sources.contains(source.trim())) {
            sources.add(source.trim());
        }
    }

    private List<String> parseSessionRefs(String content) throws IOException {
        List<String> sources = new ArrayList<>();
        Matcher matcher = DETAIL_FRONTMATTER.matcher(content);
        if (!matcher.find()) return sources;
        for (String line : content.substring(0, matcher.end()).split("\r?\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if ("session_ref".equals(key)) {
                try {
                    // 新写入格式为 JSON 数组（也是合法的 YAML flow sequence）。
                    String[] values = new Gson().fromJson(value, String[].class);
                    if (values != null) for (String source : values) addSessionRef(sources, source);
                } catch (RuntimeException e) {
                    throw new IOException("Invalid session_ref", e);
                }
            }
        }
        return sources;
    }

    private String appendDetail(String oldDetail, String addition, String now) {
        String oldText = trimTrailingLineBreaks(oldDetail);
        String newText = addition == null ? "" : addition.trim();
        if (newText.isEmpty()) return oldText;
        if (oldText.isEmpty()) return newText;
        if (oldText.contains(newText)) return oldText;
        String updateDate = now != null && now.length() >= 10
                ? now.substring(0, 10) : now;
        return oldText + "\n\n## " + updateDate + " 更新\n\n" + newText;
    }

    private String trimTrailingLineBreaks(String value) {
        if (value == null || value.isEmpty()) return "";
        int end = value.length();
        while (end > 0) {
            char c = value.charAt(end - 1);
            if (c != '\n' && c != '\r') break;
            end--;
        }
        return value.substring(0, end);
    }

    // ==================== 删除与归档 ====================

    /**
     * 删除记忆：从索引中移除，明细文件移到 archive 目录。
     *
     * @return true 如果成功删除
     */
    /**
     * 删除记忆：从索引中移除，明细文件移到 archive 目录，保存索引。
     * 这是对外的完整删除操作（load → remove → archive → save）。
     *
     * @return true 如果成功删除
     */
    public boolean deleteMemory(String workspacePath, String memoryId) {
        return transaction(workspacePath, () -> {
            MemoryIndex index = loadIndex(workspacePath);
            boolean removed = removeAndArchive(workspacePath, index, memoryId);
            if (removed) saveIndex(workspacePath, index);
            return removed;
        });
    }

    /**
     * 记录一次记忆访问：更新 lastAccessedAt 和 accessCount。
     *
     * @param workspacePath 当前工作目录
     * @param filePath      被读取的明细文件路径
     */
    public void touchMemory(String workspacePath, String filePath) {
        if (filePath == null) return;
        touchMemoriesReferenced(workspacePath,
                Collections.singletonList(filePath));
    }

    /**
     * 记录一次工具调用中引用到的记忆明细。references 可以是结构化文件路径，
     * 也可以是包含绝对路径的 Bash/exec 命令。同一次调用对同一记忆只计一次。
     * accessCount 的语义是“检测到的明细文件访问次数”，不代表 Agent 最终采用
     * 了该记忆的结论。
     *
     * @return 本次更新的记忆条目数
     */
    public int touchMemoriesReferenced(String workspacePath,
                                       Collection<String> references) {
        if (references == null || references.isEmpty()) return 0;
        MemoryIndex index = loadIndex(workspacePath);
        String now = ZonedDateTime.now().format(ISO_FORMATTER);
        boolean changed = false;
        int touched = 0;
        for (MemoryEntry entry : index.getMemories()) {
            if (isReferenced(workspacePath, entry.getFile(), references)) {
                entry.setLastAccessedAt(now);
                entry.setAccessCount(entry.getAccessCount() + 1);
                changed = true;
                touched++;
                logger.info("记忆明细访问已记录: id={}, accessCount={}",
                        entry.getId(), entry.getAccessCount());
            }
        }
        if (changed) {
            saveIndex(workspacePath, index);
        }
        return touched;
    }

    private boolean isReferenced(String workspacePath, String indexedFile,
                                 Collection<String> references) {
        if (indexedFile == null || indexedFile.isEmpty()) return false;
        String normalizedIndexed;
        try {
            normalizedIndexed = Paths.get(indexedFile).toAbsolutePath()
                    .normalize().toString();
        } catch (Exception e) {
            normalizedIndexed = indexedFile;
        }
        for (String reference : references) {
            if (reference == null || reference.isEmpty()) continue;
            // Bash/exec 常把明细绝对路径放在 cmd 字符串中；直接匹配当前索引中的
            // 已知路径，无需解析 shell，也不会把未知 memories/ 路径计入访问。
            if (reference.contains(indexedFile)
                    || reference.contains(normalizedIndexed)) {
                return true;
            }
            // 结构化 path 允许相对 workspace 的路径和未规范化路径。
            if (!containsShellSyntax(reference)) {
                try {
                    Path candidate = Paths.get(reference);
                    if (!candidate.isAbsolute()) {
                        candidate = Paths.get(workspacePath).resolve(candidate);
                    }
                    if (candidate.toAbsolutePath().normalize().toString()
                            .equals(normalizedIndexed)) {
                        return true;
                    }
                } catch (Exception ignored) {
                    // 非路径字符串由上面的已知绝对路径包含判断处理。
                }
            }
        }
        return false;
    }

    private boolean containsShellSyntax(String value) {
        return value.indexOf(' ') >= 0 || value.indexOf('\t') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('|') >= 0
                || value.indexOf(';') >= 0 || value.indexOf('&') >= 0;
    }

    // ==================== 批量操作 ====================

    /**
     * 执行子 Client 返回的批量操作（ADD/UPDATE/DELETE）。
     */
    public void applyActions(String workspacePath, List<MemoryAction> actions,
                             MemoryIndex existingIndex, int maxEntries) {
        applyActions(workspacePath, actions, existingIndex, maxEntries, null);
    }

    public void applyActions(String workspacePath, List<MemoryAction> actions,
                             MemoryIndex existingIndex, int maxEntries, String sourceSessionId) {
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(getProjectDir(workspacePath));
        lock.lock();
        try {
            transaction(workspacePath, () -> {
                applyActionsLocked(workspacePath, actions, existingIndex, maxEntries, sourceSessionId);
                return null;
            });
        } finally {
            lock.unlock();
        }
    }

    private void applyActionsLocked(String workspacePath, List<MemoryAction> actions,
                                    MemoryIndex existingIndex, int maxEntries, String sourceSessionId) {
        String now = ZonedDateTime.now().format(ISO_FORMATTER);
        boolean changed = false;

        for (MemoryAction action : actions) {
            if (action.getAction() == null || action.getAction() == MemoryAction.ActionType.NOOP) {
                continue;
            }
            switch (action.getAction()) {
                case ADD:
                    MemoryEntry newEntry = new MemoryEntry();
                    newEntry.setId("memory_" + UUID.randomUUID().toString());
                    newEntry.setType(action.getType());
                    newEntry.setSourceType("EXTRACTED");
                    newEntry.initializePolicy();
                    if (action.isPin()) newEntry.setRetention("PINNED");
                    newEntry.setTitle(action.getTitle());
                    newEntry.setSummary(action.getSummary());
                    newEntry.setDetail(action.getDetail());
                    newEntry.setTags(action.getTags() != null
                            ? action.getTags() : new ArrayList<>());
                    newEntry.setRelatedSkills(action.getRelatedSkills() != null
                            ? action.getRelatedSkills() : new ArrayList<>());
                    addSessionRef(newEntry.getSessionRefs(), sourceSessionId);
                    newEntry.setCreatedAt(now);
                    newEntry.setUpdatedAt(now);
                    writeNewDetail(workspacePath, existingIndex, newEntry);
                    existingIndex.getMemories().add(newEntry);
                    changed = true;
                    logger.info("[记忆 ADD] id={}, type={}, title=\"{}\", summary=\"{}\"",
                            newEntry.getId(), newEntry.getType(), newEntry.getTitle(), newEntry.getSummary());
                    break;

                case UPDATE:
                    for (MemoryEntry entry : existingIndex.getMemories()) {
                        if (entry.getId().equals(action.getId())) {
                            if (entry.isPinned()) break;
                            String oldTitle = entry.getTitle();
                            String oldSummary = entry.getSummary();
                            updateMemory(workspacePath, existingIndex, entry, next -> {
                                if (action.isPin()) next.setRetention("PINNED");
                                if (action.getType() != null) next.setType(action.getType());
                                if (action.getTitle() != null) next.setTitle(action.getTitle());
                                if (action.getSummary() != null) next.setSummary(action.getSummary());
                                next.setDetail(appendDetail(next.getDetail(), action.getDetailAppend(), now));
                                if (action.getTags() != null) next.setTags(action.getTags());
                                if (action.getRelatedSkills() != null) next.setRelatedSkills(action.getRelatedSkills());
                                addSessionRef(next.getSessionRefs(), sourceSessionId);
                                next.setUpdatedAt(now);
                            });
                            changed = true;
                            logger.info("[记忆 UPDATE] id={}, type={}, title=\"{}\" -> \"{}\", summary=\"{}\" -> \"{}\"",
                                    entry.getId(), action.getType() == null ? entry.getType() : action.getType(),
                                    oldTitle, action.getTitle() == null ? oldTitle : action.getTitle(),
                                    oldSummary, action.getSummary() == null ? oldSummary : action.getSummary());
                            break;
                        }
                    }
                    break;

                case DELETE:
                    // 先取出待删记忆信息用于日志
                    MemoryEntry toDelete = existingIndex.getMemories().stream()
                            .filter(e -> e.getId().equals(action.getId()))
                            .findFirst().orElse(null);
                    if (toDelete != null && toDelete.isPinned()) break;
                    if (toDelete != null) {
                        logger.info("[记忆 DELETE] id={}, type={}, title=\"{}\", summary=\"{}\"",
                                toDelete.getId(), toDelete.getType(), toDelete.getTitle(), toDelete.getSummary());
                    }
                    changed |= removeAndArchive(workspacePath, existingIndex, action.getId());
                    break;
            }
        }

        if (changed) {
            enforceCapacity(workspacePath, existingIndex, maxEntries);
            saveIndex(workspacePath, existingIndex);
        }
    }

    /** Retain pinned rules even if their count alone exceeds the configured capacity. */
    private void enforceCapacity(String workspace, MemoryIndex index, int limit) {
        int excess = index.getMemories().size() - Math.max(1, limit);
        if (excess <= 0) return;
        List<MemoryEntry> victims = index.getMemories().stream()
                .filter(e -> !e.isPinned())
                .sorted(Comparator.comparingDouble(e -> e.getImportance() / 50.0 + calcActivityScore(e)))
                .limit(excess).collect(Collectors.toList());
        for (MemoryEntry victim : victims) removeAndArchive(workspace, index, victim.getId());
    }

    private double calcActivityScore(MemoryEntry entry) {
        String timeStr = entry.getLastAccessedAt() != null
                ? entry.getLastAccessedAt()
                : (entry.getUpdatedAt() != null ? entry.getUpdatedAt() : "");
        double recency = 0;
        if (!timeStr.isEmpty()) {
            try {
                long hours = Duration.between(
                        ZonedDateTime.parse(timeStr), ZonedDateTime.now()).toHours();
                recency = Math.exp(-0.001 * Math.max(0, hours)); // 约 29 天半衰期
            } catch (Exception ignored) {}
        }
        return recency + 0.15 * Math.log1p(Math.min(20, entry.getAccessCount()));
    }

    /**
     * 从指定的 index 对象中移除记忆条目，并将明细文件归档。
     * 不会触发 saveIndex——由调用方统一保存。
     *
     * @return true 如果找到并移除了该条目
     */
    public boolean removeAndArchive(String workspacePath, MemoryIndex index, String memoryId) {
        MemoryEntry target = null;
        Iterator<MemoryEntry> it = index.getMemories().iterator();
        while (it.hasNext()) {
            MemoryEntry entry = it.next();
            if (memoryId.equals(entry.getId())) {
                target = entry;
                it.remove();
                break;
            }
        }
        if (target == null) {
            logger.warn("记忆不存在: {}", memoryId);
            return false;
        }
        archiveDetailFile(workspacePath, target);
        logger.info("记忆已从索引移除并归档: {} - {}", target.getId(), target.getTitle());
        return true;
    }

    /**
     * 将明细文件移到 archive 目录。
     */
    private void archiveDetailFile(String workspacePath, MemoryEntry entry) {
        if (entry.getFile() == null) return;
        try {
            Path source = Paths.get(entry.getFile());
            if (Files.exists(source)) {
                Path archiveDir = getProjectDir(workspacePath).resolve(ARCHIVE_DIR);
                Files.createDirectories(archiveDir);
                if (!source.toAbsolutePath().normalize().getParent().equals(
                        getProjectDir(workspacePath).resolve(MEMORIES_DIR).toAbsolutePath().normalize()))
                    throw new IOException("Out-of-scope memory detail");
                remember(source);
                Path target = archiveDir.resolve(UUID.randomUUID() + "-" + source.getFileName());
                remember(target);
                Files.move(source, target);
            }
        } catch (IOException e) {
            throw new IllegalStateException("归档记忆文件失败: " + entry.getFile(), e);
        }
    }

    // ==================== Dream 状态操作 ====================

    /**
     * 加载整理状态，不存在时返回默认状态。
     */
    public DreamState loadDreamState(String workspacePath) {
        Path path = getProjectDir(workspacePath).resolve(DREAM_STATE_FILE);
        if (!Files.exists(path)) {
            return new DreamState();
        }
        try {
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            return PRETTY_GSON.fromJson(content, DreamState.class);
        } catch (Exception e) {
            logger.error("加载整理状态失败: {}", path, e);
            return new DreamState();
        }
    }

    /**
     * 保存整理状态。
     */
    public void saveDreamState(String workspacePath, DreamState state) {
        Path path = getProjectDir(workspacePath).resolve(DREAM_STATE_FILE);
        try {
            Files.createDirectories(path.getParent());
            writeAtomically(path, PRETTY_GSON.toJson(state).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            logger.error("保存整理状态失败: {}", path, e);
        }
    }

    /**
     * 递增 session 计数（用于 Dream 触发条件判断）。
     */
    public void incrementDreamSessionCount(String workspacePath) {
        DreamState state = loadDreamState(workspacePath);
        state.setSessionsSinceLastDream(state.getSessionsSinceLastDream() + 1);
        saveDreamState(workspacePath, state);
    }

    /**
     * 读取所有明细文件内容。
     *
     * @return key=memoryId, value=明细文件的原始文本内容
     */
    public Map<String, String> loadAllDetails(String workspacePath, MemoryIndex index) {
        Map<String, String> details = new HashMap<>();
        for (MemoryEntry entry : index.getMemories()) {
            if (entry.getFile() != null) {
                try {
                    Path filePath = Paths.get(entry.getFile());
                    if (Files.exists(filePath)) {
                        String content = new String(Files.readAllBytes(filePath), StandardCharsets.UTF_8);
                        details.put(entry.getId(), content);
                    }
                } catch (IOException e) {
                    logger.warn("读取明细文件失败: {}", entry.getFile());
                }
            }
        }
        return details;
    }

    // ==================== 孤立文件清理 ====================

    /**
     * 将 memories/ 目录下未被索引引用的明细文件移到 archive/ 目录。
     *
     * @return 归档的孤立文件数量
     */
    public int archiveOrphanedDetails(String workspacePath, MemoryIndex index) {
        Path memoriesDir = getProjectDir(workspacePath).resolve(MEMORIES_DIR);
        if (!Files.exists(memoriesDir) || !Files.isDirectory(memoriesDir)) {
            return 0;
        }

        // 收集索引中所有明细文件的绝对路径
        Set<String> indexedPaths = new HashSet<>();
        for (MemoryEntry entry : index.getMemories()) {
            if (entry.getFile() != null) {
                indexedPaths.add(Paths.get(entry.getFile()).toAbsolutePath().toString());
            }
        }

        int archived = 0;
        try {
            Path archiveDir = getProjectDir(workspacePath).resolve(ARCHIVE_DIR);
            try (java.util.stream.Stream<Path> files = Files.list(memoriesDir)) {
                for (Path file : files.collect(Collectors.toList())) {
                    if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            || !file.toString().endsWith(".md")
                            || indexedPaths.contains(file.toAbsolutePath().toString())) continue;
                    try {
                        Files.createDirectories(archiveDir);
                        Files.move(file, archiveDir.resolve(UUID.randomUUID() + "-" + file.getFileName()));
                        archived++;
                    } catch (IOException failure) {
                        logger.warn("归档孤立明细失败 {}", file, failure);
                    }
                }
            }
        } catch (IOException e) {
            logger.error("清理孤立明细文件失败, workspacePath={}", workspacePath, e);
        }
        return archived;
    }

    // ==================== 查询 ====================

    /**
     * 列出项目的所有记忆（索引概要）。
     */
    public List<MemoryEntry> listMemories(String workspacePath) {
        return loadIndex(workspacePath).getMemories();
    }

    // ==================== 路径工具 ====================

    public String getIndexPath(String workspacePath) {
        return getIndexFilePath(workspacePath).toAbsolutePath().toString();
    }

    /**
     * 返回该 workspace/scope 的规范化实际存储目录，供跨 manager 锁定。
     */
    public String getStorageKey(String workspacePath) {
        return getProjectDir(workspacePath).toAbsolutePath()
                .normalize().toString();
    }

    /** Validate externally edited detail files before an optimistic resource commit. Caller holds the storage lock. */
    public void validateSyncedDetail(String workspace, String fileName, byte[] content) throws IOException {
        if (!fileName.endsWith(".md") || fileName.contains("/") || fileName.contains("\\") || fileName.startsWith(".")) throw new IOException("Only memory Markdown details are writable");
        if (content == null) return;
        parseSyncedDetail(workspace, fileName, new String(content, StandardCharsets.UTF_8));
    }

    private MemoryEntry parseSyncedDetail(String workspace, String fileName, String text) throws IOException {
        java.util.Map<String, String> fields = new java.util.HashMap<>();
        String body = text;
        if (text.startsWith("---")) {
            Matcher matcher = DETAIL_FRONTMATTER.matcher(text);
            if (!matcher.find()) throw new IOException("Invalid memory frontmatter");
            String[] lines = text.substring(0, matcher.end()).split("\r?\n");
            for (String line : lines) { int colon = line.indexOf(':'); if (colon > 0) fields.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim()); }
            body = text.substring(matcher.end());
        }
        MemoryIndex index = loadIndex(workspace); MemoryEntry entry = null;
        Path expected = getProjectDir(workspace).resolve(MEMORIES_DIR).resolve(fileName).toAbsolutePath().normalize();
        for (MemoryEntry candidate : index.getMemories()) {
            if (candidate.getFile() != null && Paths.get(candidate.getFile()).toAbsolutePath().normalize().equals(expected)) { entry = candidate; break; }
        }
        if (entry != null && fields.containsKey("id") && !entry.getId().equals(fields.get("id"))) throw new IOException("A synced edit cannot change the memory identity");
        if (entry == null) {
            entry = new MemoryEntry(); String id = fields.get("id");
            if (id != null && !id.matches("[a-zA-Z0-9_-]{1,128}")) throw new IOException("Invalid memory identity");
            entry.setId(id == null ? "memory_" + java.util.UUID.randomUUID().toString() : id);
            entry.setCreatedAt(ZonedDateTime.now().format(ISO_FORMATTER)); entry.setType("project"); entry.setTitle(fileName.substring(0, fileName.length() - 3));
        }
        if (fields.containsKey("type")) {
            String type = fields.get("type"); if (!java.util.Arrays.asList("project", "user", "feedback", "reference").contains(type)) throw new IOException("Invalid memory type"); entry.setType(type);
        }
        if (fields.containsKey("title") && !fields.get("title").isEmpty()) entry.setTitle(fields.get("title"));
        if (fields.containsKey("tags")) entry.setTags(parseSyncedList(fields.get("tags")));
        if (fields.containsKey("relatedSkills")) entry.setRelatedSkills(parseSyncedList(fields.get("relatedSkills")));
        entry.setSessionRefs(parseSessionRefs(text));
        String summary = body.trim().replaceAll("\\s+", " "); entry.setSummary(summary.substring(0, Math.min(summary.length(), 400)));
        entry.setDetail(body); entry.setFile(expected.toString()); entry.setUpdatedAt(ZonedDateTime.now().format(ISO_FORMATTER)); return entry;
    }

    private java.util.List<String> parseSyncedList(String text) throws IOException {
        if (!text.startsWith("[") || !text.endsWith("]")) throw new IOException("Memory lists must use [item, item] syntax");
        java.util.List<String> result = new java.util.ArrayList<>();
        for (String part : text.substring(1, text.length() - 1).split(",")) { String value = part.trim(); if (!value.isEmpty()) result.add(value); }
        return result;
    }

    public void validateSyncedDetails(String workspace, java.util.Map<String, byte[]> changes) throws IOException {
        java.util.Map<String, String> ids = new java.util.HashMap<>(); MemoryIndex index = loadIndex(workspace);
        for (MemoryEntry entry : index.getMemories()) {
            String file = entry.getFile() == null ? "" : Paths.get(entry.getFile()).getFileName().toString();
            if (!changes.containsKey(file)) ids.put(entry.getId(), file);
        }
        for (java.util.Map.Entry<String, byte[]> change : changes.entrySet()) {
            validateSyncedDetail(workspace, change.getKey(), change.getValue());
            if (change.getValue() != null) {
                MemoryEntry entry = parseSyncedDetail(workspace, change.getKey(), new String(change.getValue(), StandardCharsets.UTF_8));
                String previous = ids.putIfAbsent(entry.getId(), change.getKey());
                if (previous != null) throw new IOException("Duplicate memory identity: id=" + entry.getId()
                        + "; existingFile=" + previous + "; conflictingFile=" + change.getKey());
            }
        }
    }

    /** Apply detail changes to the generated index; the index itself is never accepted from a container. */
    public void reconcileSyncedDetails(String workspace, java.util.Set<String> fileNames) throws IOException {
        MemoryIndex index = loadIndex(workspace);
        for (String fileName : fileNames) {
            Path path = getProjectDir(workspace).resolve(MEMORIES_DIR).resolve(fileName).toAbsolutePath().normalize();
            MemoryEntry entry = Files.exists(path) ? parseSyncedDetail(workspace, fileName, new String(Files.readAllBytes(path), StandardCharsets.UTF_8)) : null;
            index.getMemories().removeIf(e -> e.getFile() != null && Paths.get(e.getFile()).toAbsolutePath().normalize().equals(path));
            if (entry != null) index.getMemories().add(entry);
        }
        if (!fileNames.isEmpty()) {
            index.setLastUpdated(ZonedDateTime.now().format(ISO_FORMATTER));
            saveIndex(workspace, index);
        }
    }

    private Path getIndexFilePath(String workspacePath) {
        return getProjectDir(workspacePath).resolve(INDEX_FILE);
    }

    private Path getProjectDir(String workspacePath) {
        Path dir = Paths.get(baseDir, PathUtils.sanitizePath(workspacePath));
        if (robotName != null) {
            dir = dir.resolve(PathUtils.sanitizePath(robotName));
        }
        return dir;
    }

    // Called inside the scope transaction. A missing file may still belong to another ID.
    void writeNewDetail(String workspace, MemoryIndex index, MemoryEntry entry) {
        Path directory = getProjectDir(workspace).toAbsolutePath().normalize().resolve(MEMORIES_DIR);
        try {
            entry.setFile(detailPath(directory, entry, indexedPaths(index)).toString());
        } catch (IOException e) {
            throw new IllegalStateException("无法分配记忆文件名", e);
        }
        writeDetail(workspace, entry);
    }

    private static Set<Path> indexedPaths(MemoryIndex index) {
        Set<Path> reserved = new HashSet<>();
        for (MemoryEntry entry : index.getMemories()) {
            if (entry.getFile() != null) reserved.add(Paths.get(entry.getFile()).toAbsolutePath().normalize());
        }
        return reserved;
    }

    /** Preserve a previously assigned suffix even if a lower number becomes available. */
    private Path detailPath(Path directory, MemoryEntry entry, Set<Path> reserved) throws IOException {
        String name = detailName(entry);
        String stem = name.substring(0, name.length() - 3);
        if (entry.getFile() != null) {
            Path current = Paths.get(entry.getFile()).toAbsolutePath().normalize();
            if (directory.equals(current.getParent()) && current.getFileName().toString()
                    .matches(Pattern.quote(stem) + "(?:\\[[1-9][0-9]*\\])?[.]md")) {
                if (Files.isSymbolicLink(current)) throw new IOException("Invalid memory link: " + current);
                return current;
            }
        }
        for (int n = 0; ; n++) {
            Path candidate = directory.resolve(n == 0 ? name : stem + "[" + n + "].md");
            if (reserved.contains(candidate) || Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) continue;
            if (Files.notExists(candidate, LinkOption.NOFOLLOW_LINKS)) return candidate;
            throw new IOException("Cannot determine memory file ownership: " + candidate);
        }
    }

    /** Only migrate generated ID paths. Keep the detail bytes and all index metadata intact. */
    private void migrateExtractedNames(String workspace, MemoryIndex index) throws IOException {
        Path path = getIndexFilePath(workspace).toAbsolutePath().normalize();
        Path directory = path.getParent().resolve(MEMORIES_DIR);
        if (Files.isSymbolicLink(directory)) return;
        Map<Path, Path> moves = new LinkedHashMap<>();
        // The normal path following the one-time migration should require no filesystem scans.
        if (index.getMemories().stream().noneMatch(e -> "EXTRACTED".equals(e.getSourceType())
                && e.getFile() != null && e.getFile().endsWith(e.getId() + ".md"))) return;
        Set<Path> reserved = indexedPaths(index);
        for (MemoryEntry entry : index.getMemories()) {
            if (!"EXTRACTED".equals(entry.getSourceType()) || entry.getFile() == null
                    || !entry.getId().matches("memory_[a-zA-Z0-9_-]+")
                    || entry.getTitle() == null || entry.getTitle().trim().isEmpty()
                    || entry.getType() == null || !entry.getType().matches("[a-zA-Z_]+")) continue;
            Path old = directory.resolve(entry.getId() + ".md");
            if (!old.equals(Paths.get(entry.getFile()).toAbsolutePath().normalize())
                    || !Files.isRegularFile(old, LinkOption.NOFOLLOW_LINKS)) continue;
            try (java.io.BufferedReader reader = Files.newBufferedReader(old, StandardCharsets.UTF_8)) {
                if (!"---".equals(reader.readLine()) || !("id: " + entry.getId()).equals(reader.readLine())) continue;
            }
            Path target = detailPath(directory, entry, reserved);
            reserved.add(target);
            moves.put(old, target);
        }
        if (moves.isEmpty()) return;

        com.google.gson.JsonObject json = com.google.gson.JsonParser.parseString(
                new String(Files.readAllBytes(path), StandardCharsets.UTF_8)).getAsJsonObject();
        int row = 0;
        for (MemoryEntry entry : index.getMemories()) {
            com.google.gson.JsonObject item = json.getAsJsonArray("memories").get(row++).getAsJsonObject();
            if (entry.getFile() == null) continue;
            Path target = moves.get(Paths.get(entry.getFile()).toAbsolutePath().normalize());
            if (target == null) continue;
            entry.setFile(target.toString());
            item.addProperty("file", entry.getFile());
        }
        MemoryBatch migration = new MemoryBatch(path.getParent());
        List<Path> affected = new ArrayList<>(moves.keySet());
        affected.addAll(moves.values());
        affected.add(path);
        migration.rememberAll(affected);
        try {
            for (Map.Entry<Path, Path> move : moves.entrySet()) Files.move(move.getKey(), move.getValue());
            MemoryMigration.invalidate(path);
            writeAtomically(path, INDEX_GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
            migration.commit();
            checkpoint(path);
        } finally {
            recoverPending(workspace);
        }
    }

    /**
     * 根据类型和标题生成文件名：type_title_slug.md
     */
    private String detailName(MemoryEntry entry) {
        String type = entry.getType(), title = entry.getTitle();
        if (type == null || !type.matches("[a-zA-Z_]+")) throw new IllegalArgumentException("Invalid memory type");
        String slug = title.replaceAll("[^a-zA-Z0-9\\u4e00-\\u9fa5]", "_")
                .replaceAll("_+", "_")
                .toLowerCase(Locale.ROOT);
        if (slug.length() > 40) {
            slug = slug.substring(0, 40);
        }
        return type + "_" + slug + ".md";
    }
}
