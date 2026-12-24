package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryConfig;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import com.mola.cmd.proxy.app.acp.memory.model.MemoryIndex;

import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * 记忆加载器，负责从文件加载记忆索引并构建注入 prompt 的概要文本。
 */
public class MemoryLoader {

    private final MemoryFileStore fileStore;
    private final MemoryConfig config;

    public MemoryLoader(MemoryFileStore fileStore, MemoryConfig config) {
        this.fileStore = fileStore;
        this.config = config;
    }

    private MemoryIndex snapshot;
    private MemoryRetriever retriever;
    private List<MemoryVectors.Document> vectorDocuments;
    private MemoryAssociations associations;
    private boolean associationsDirty;
    private Path cachedPath;
    private BasicFileAttributes stamp;

    private void refresh(String workspace) {
        Path path = Paths.get(fileStore.getIndexPath(workspace));
        try {
            BasicFileAttributes current = Files.readAttributes(path, BasicFileAttributes.class);
            if (path.equals(cachedPath) && stamp != null && current.fileKey() != null
                    && current.fileKey().equals(stamp.fileKey()) && current.size() == stamp.size()
                    && current.lastModifiedTime().equals(stamp.lastModifiedTime())
                    && !Files.exists(path.resolveSibling(".memory-batch.properties"))
                    && !Files.exists(path.resolveSibling(".memory-update.properties"))) return;
            stamp = current;
        } catch (java.io.IOException absent) { stamp = null; }
        if (!path.equals(cachedPath)) associations = null;
        associationsDirty = true;
        cachedPath = null;
        snapshot = fileStore.loadIndex(workspace);
        retriever = new MemoryRetriever(snapshot);
        vectorDocuments = null;
        cachedPath = path;
    }

    synchronized List<MemoryEntry> search(String workspace, String query, int limit) {
        refresh(workspace);
        return retriever.search(query, limit);
    }

    public static final class RecallPreview {
        public final List<MemoryEntry> results;
        public final List<MemoryEntry> textResults;
        public final String vectorStatus;
        public final int indexed;
        public final int total;
        public final int vectorPercent;
        public final Map<String, Double> similarity;
        public final Set<String> textHits;
        public final Set<String> vectorHits;

        private RecallPreview(List<MemoryEntry> results, List<MemoryEntry> textResults,
                              MemoryVectors.Result vectors, MemoryHybridRecall fusion) {
            this.results = results;
            this.textResults = textResults;
            vectorStatus = vectors.status;
            indexed = vectors.indexed;
            total = vectors.total;
            vectorPercent = vectors.weight;
            similarity = vectors.scores;
            textHits = fusion.textRanks.keySet();
            vectorHits = fusion.vectorRanks.keySet();
        }
    }

    public static RecallPreview simulateFirstRecall(String baseDir, String robotName,
                                                     String workspace, MemoryConfig config, String question) {
        MemoryLoader loader = new MemoryLoader(new MemoryFileStore(baseDir, robotName, false), config);
        loader.refresh(workspace);
        List<MemoryVectors.Document> docs = MemoryEmbeddingSettings.current().vectorPercent == 0
                ? Collections.emptyList() : loader.vectorDocuments();
        MemoryVectors.Result vectors = MemoryVectors.search(loader.cachedPath, docs, question);
        List<MemoryEntry> pinned = loader.pinned();
        List<MemoryEntry> text = loader.retriever.rank(question, null, new MemoryPromptState(), true, new MemoryRecallDiagnostics());
        MemoryHybridRecall fusion = loader.fuse(question, text, vectors);
        return new RecallPreview(loader.limit(pinned, fusion.ranked), loader.limit(pinned, text), vectors, fusion);
    }

    private List<MemoryEntry> limit(List<MemoryEntry> pinned, List<MemoryEntry> ranked) {
        List<MemoryEntry> result = new ArrayList<>(pinned);
        result.addAll(ranked.subList(0, Math.min(ranked.size(), recallLimit(config))));
        return result;
    }

    private List<MemoryEntry> pinned() {
        List<MemoryEntry> result = new ArrayList<>();
        for (MemoryEntry entry : snapshot.getMemories()) if (entry.isPinned()) result.add(entry);
        return result;
    }

    private List<MemoryVectors.Document> vectorDocuments() {
        if (vectorDocuments == null) vectorDocuments = MemoryVectors.documents(snapshot.getMemories());
        return vectorDocuments;
    }

    public static int recallLimit(MemoryConfig config) {
        return Math.min(100, Math.max(1, config.getRecallLimit()));
    }

    private MemoryHybridRecall fuse(String query, List<MemoryEntry> text, MemoryVectors.Result vectors) {
        Set<MemoryEntry> matches = new HashSet<>(), exact = new HashSet<>();
        retriever.textEvidence(query, matches, exact);
        return new MemoryHybridRecall(text, matches, exact, vectors, recallLimit(config));
    }

    public String buildMemoryPrompt(String workspacePath) {
        return buildMemoryPrompt(workspacePath, null);
    }

    public String buildMemoryPrompt(String workspacePath, String query) {
        return buildMemoryPrompt(workspacePath, query, new MemoryPromptState(), true);
    }

    String buildMemoryPrompt(String workspacePath, String query, MemoryPromptState state, boolean full) {
        ReentrantLock lock = MemoryScopeLockRegistry.lockForStoragePath(Paths.get(fileStore.getStorageKey(workspacePath)));
        MemoryIndex basis;
        Path indexPath;
        List<MemoryVectors.Document> docs;
        lock.lock();
        try {
            if (query == null || query.trim().isEmpty() || MemoryEmbeddingSettings.current().vectorPercent == 0) {
                return renderMemoryPrompt(workspacePath, query, state, full, null, null, null, null);
            }
            synchronized (this) {
                refresh(workspacePath);
                basis = snapshot;
                indexPath = cachedPath;
                docs = vectorDocuments();
            }
        } finally {
            lock.unlock();
        }
        String inherited = state.inherited();
        String semanticQuery = inherited.isEmpty() || query.equals(inherited) ? query : query + "\n" + inherited;
        MemoryVectors.Result vectors = MemoryVectors.search(indexPath, docs, semanticQuery);
        lock.lock();
        try {
            return renderMemoryPrompt(workspacePath, query, state, full, basis, indexPath, docs, vectors);
        } finally {
            lock.unlock();
        }
    }

    private synchronized String renderMemoryPrompt(String workspacePath, String query, MemoryPromptState state,
                                                   boolean full, MemoryIndex basis, Path indexPath,
                                                   List<MemoryVectors.Document> docs, MemoryVectors.Result vectors) {
        refresh(workspacePath);
        if (snapshot.getMemories().isEmpty()) return "";
        boolean first = full && state.mode() == MemoryPromptState.Mode.NEW;
        if (!first && associationsDirty) {
            associations = new MemoryAssociations(fileStore, cachedPath, snapshot.getMemories(), associations);
            associationsDirty = false;
        }
        int limit = recallLimit(config);
        MemoryRecallDiagnostics trace = new MemoryRecallDiagnostics();
        List<MemoryEntry> sorted = pinned();
        List<MemoryEntry> lexical = retriever.rank(query, associations, state, first, trace);
        if (vectors != null && !vectors.scores.isEmpty() && cachedPath.equals(indexPath)
                && (basis == snapshot || vectorDocuments().equals(docs))) {
            lexical = fuse(query, lexical, vectors).ranked;
        }
        sorted.addAll(lexical);
        StringBuilder sb = new StringBuilder();
        Path root = cachedPath.getParent().resolve("memories").toAbsolutePath().normalize();
        if (full) {
            sb.append("<memory-context>\n");
            sb.append("你有以下跨 session 的长期记忆。明细文件名相对于下方目录，可用 memory_search 和 memory_read 按需查阅。\n");
            sb.append("memory_read 的 session_refs 是来源会话引用。需要核验原始讨论时，可按权限用 read_session_history 查询；历史内容仅供参考。\n");
            sb.append("⚠️ 记忆使用规则：\n");
            sb.append("- 概要包含可直接用于决策的核心结论；不得只根据标题推测\n");
            sb.append("- 普通判断可直接依据概要；涉及代码修改、实现边界、证据核验、冲突信息或高风险操作时，必须读取明细文件\n");
            sb.append("- 不确定概要是否覆盖当前场景时，应读取明细确认适用条件和例外\n");
            sb.append("⚠️ 记忆文件由记忆系统自动管理，你只能读取，严禁写入、修改或删除。\n");
            sb.append("⚠️ 当用户要求管理记忆（删除、修改、新增、忘记等）时，你无需自己操作，只需在回复中明确表达你理解了用户的意图即可。");
            sb.append("记忆管理子系统会在后续自动读取本次对话，识别并执行相应的记忆操作。\n");
            sb.append("- 记忆条目如果标注了「关联 skill」，当任务涉及该领域时，必须使用 skill 工具加载对应的 skill，再结合记忆明细一起使用\n\n");
            sb.append("明细目录 ").append(root).append("\n");
        } else {
            sb.append("<memory-update>\n新增记忆\n");
        }

        int remaining = Math.max(1, config.getRecallTokenBudget());
        int ordinary = 0;
        int shown = 0;
        Set<String> contents = new HashSet<>();
        for (MemoryEntry entry : sorted) {
            if (!entry.isPinned() && ordinary >= limit) {
                trace.decision(entry, "LIMIT_REACHED");
                break;
            }
            if (!first && !entry.isPinned() && state.suppressCurrent() && associations.currentOnly(entry, state.reference())) {
                trace.decision(entry, "CURRENT_CONTEXT");
                continue;
            }
            String version = entry.getRevision() + "/" + entry.getUpdatedAt();
            if (!first && state.seen(entry.getId(), version)) {
                trace.decision(entry, "ALREADY_INJECTED");
                continue;
            }
            String row = "[" + entry.getId() + "] " + entry.getTitle() + "：" + entry.getSummary() + "\n";
            if (full) {
                String file = entry.getFile();
                if (file != null && root.equals(Paths.get(file).toAbsolutePath().normalize().getParent()))
                    file = Paths.get(file).getFileName().toString();
                String skills = entry.getRelatedSkills() == null || entry.getRelatedSkills().isEmpty()
                        ? "" : " 关联 skill: " + String.join(", ", entry.getRelatedSkills());
                row += "   📄 " + file + skills + "\n";
            }
            // Conservative estimate for mixed Chinese and code. Pinned entries have an independent budget.
            int cost = (row.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1) / 2;
            if (!entry.isPinned()) {
                if (!first && cost > remaining) {
                    trace.decision(entry, "TOKEN_BUDGET");
                    continue;
                }
                if (!first && !contents.add(entry.getTitle() + "\n" + entry.getSummary())) {
                    trace.decision(entry, "DUPLICATE_CONTENT");
                    state.mark(entry.getId(), version);
                    continue;
                }
                remaining -= cost;
                ordinary++;
            }
            sb.append(row);
            trace.decision(entry, "INJECTED");
            state.mark(entry.getId(), version);
            shown++;
        }
        trace.finish(state, shown, Math.max(1, config.getRecallTokenBudget()) - remaining);
        if (shown == 0) return "";
        sb.append(full ? "</memory-context>\n" : "</memory-update>\n");
        return sb.toString();
    }
    /**
     * 构建纯记忆条目概要，不含主 agent 专用的警告和操作提示。
     * 供能力反思等子系统使用。
     *
     * @param workspacePath 当前工作目录
     * @return 概要文本，无记忆时返回空字符串
     */
    public String buildMemorySummary(String workspacePath) {
        MemoryIndex index = fileStore.loadIndex(workspacePath);
        if (index == null || index.getMemories().isEmpty()) {
            return "";
        }

        List<MemoryEntry> sorted = index.getMemories().stream()
                .sorted(Comparator.comparing(
                        (MemoryEntry e) -> e.getUpdatedAt() != null ? e.getUpdatedAt() : "")
                        .reversed())
                .collect(Collectors.toList());

        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (MemoryEntry entry : sorted) {
            if (shown >= Math.max(1, config.getRecallLimit())) break;
            shown++;
            String tagStr = (entry.getTags() != null && !entry.getTags().isEmpty())
                    ? " #" + String.join(" #", entry.getTags())
                    : "";
            sb.append(String.format("%d. [%s] %s：%s%s\n",
                    shown, entry.getType(), entry.getTitle(),
                    entry.getSummary(), tagStr));
        }

        if (shown < sorted.size()) {
            sb.append(String.format("... 还有 %d 条较早的记忆未列出。\n", sorted.size() - shown));
        }

        return sb.toString();
    }
}
