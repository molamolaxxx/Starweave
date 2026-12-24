package com.mola.cmd.proxy.app.acp.starweave;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.AbstractAcpClient;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClient;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClientIdentity;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClientRegistry;
import com.mola.cmd.proxy.app.acp.acpclient.AgentAddress;
import com.mola.cmd.proxy.app.acp.acpclient.MainSessionApplicationService;
import com.mola.cmd.proxy.app.acp.acpclient.PromptCommandResult;
import com.mola.cmd.proxy.app.acp.acpclient.context.ConversationHistoryManager;
import com.mola.cmd.proxy.app.acp.acpclient.context.ContextMessage;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Owns environment-local Starweave MAIN session lifecycle. */
public final class StarweaveSessionManager {

    @FunctionalInterface
    public interface RobotResolver {
        AcpRobotParam resolve(String robotName);
    }

    @FunctionalInterface
    public interface FeatureInitializer {
        void initialize(String groupId, AcpClient client, AcpRobotParam robot) throws Exception;
    }

    private final String instanceId;
    private final AcpClientRegistry registry;
    private final MainSessionApplicationService sessionService;
    private final RobotResolver robotResolver;
    private final Supplier<Collection<AcpRobotParam>> configuredRobots;
    private final FeatureInitializer featureInitializer;
    private final StarweaveSessionIndex index;
    private final StarweaveSessionEventStore eventStore;
    private final StarweaveUploadStore uploadStore;
    private final StarweaveReplicaStore replicas;
    private volatile java.util.function.Consumer<String> replicaDeleted = ignored -> { };
    private final Map<String, StarweaveTurnTracker> turnTrackers = new ConcurrentHashMap<>();
    private final Map<String, Object> historyProjectionLocks = new ConcurrentHashMap<>();
    private final Map<String, java.util.Optional<String>> legacyLatestInputs = new ConcurrentHashMap<>();
    private final Map<String, Object> openLocks = new ConcurrentHashMap<>();

    public StarweaveSessionManager(String instanceId, AcpClientRegistry registry,
                                   RobotResolver robotResolver,
                                   FeatureInitializer featureInitializer,
                                   Supplier<Collection<AcpRobotParam>> configuredRobots) {
        this(instanceId, registry, robotResolver, featureInitializer,
                new StarweaveSessionIndex(), new StarweaveSessionEventStore(),
                new StarweaveUploadStore(), configuredRobots);
    }

    StarweaveSessionManager(String instanceId, AcpClientRegistry registry,
                            RobotResolver robotResolver,
                            FeatureInitializer featureInitializer,
                            StarweaveSessionIndex index,
                            StarweaveSessionEventStore eventStore) {
        this(instanceId, registry, robotResolver, featureInitializer, index,
                eventStore, new StarweaveUploadStore());
    }

    StarweaveSessionManager(String instanceId, AcpClientRegistry registry,
                            RobotResolver robotResolver,
                            FeatureInitializer featureInitializer,
                            StarweaveSessionIndex index,
                            StarweaveSessionEventStore eventStore,
                            StarweaveUploadStore uploadStore) {
        this(instanceId, registry, robotResolver, featureInitializer, index, eventStore,
                uploadStore, Collections::emptyList);
    }

    StarweaveSessionManager(String instanceId, AcpClientRegistry registry,
                            RobotResolver robotResolver, FeatureInitializer featureInitializer,
                            StarweaveSessionIndex index, StarweaveSessionEventStore eventStore,
                            StarweaveUploadStore uploadStore,
                            Supplier<Collection<AcpRobotParam>> configuredRobots) {
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.sessionService = new MainSessionApplicationService(registry);
        this.robotResolver = Objects.requireNonNull(robotResolver, "robotResolver");
        this.configuredRobots = Objects.requireNonNull(configuredRobots, "configuredRobots");
        this.featureInitializer = Objects.requireNonNull(featureInitializer, "featureInitializer");
        this.index = Objects.requireNonNull(index, "index");
        this.eventStore = Objects.requireNonNull(eventStore, "eventStore");
        this.uploadStore = Objects.requireNonNull(uploadStore, "uploadStore");
        this.replicas = new StarweaveReplicaStore(index.replicaPath());
    }

    public JSONObject open(String robotName) throws Exception {
        StarweaveReplicaStore.Replica replica = findReplica(robotName, false);
        if (replica != null) return openReplica(replica);
        if (hasReplicaAddress(robotName)) throw new IllegalStateException("会话已删除");
        AcpRobotParam robot = requireRobot(robotName);
        return open(robot, StarweaveIdentity.identity(instanceId, robot.getName()));
    }

    public JSONObject createReplica(String robotName, String requestId) throws Exception {
        AcpRobotParam source = requireRobot(robotName);
        return openReplica(replicas.allocate(source.getName(), null,
                requireText(requestId, "requestId"), null, name -> robotResolver.resolve(name) != null));
    }

    public JSONObject openChannelReplica(String primaryGroup, String channelId, String chatType,
                                         String chatId, String title) throws Exception {
        AcpRobotParam source = requirePrimaryRobot(primaryGroup);
        JSONArray key = new JSONArray();
        key.add(channelId);
        key.add(chatType);
        key.add(chatId);
        return openReplica(replicas.allocate(source.getName(), key.toJSONString(), null,
                shortTitle(title), name -> robotResolver.resolve(name) != null));
    }

    public boolean isPrimaryGroup(String groupId) {
        return findPrimaryRobot(groupId) != null;
    }

    public JSONArray channelAgents() {
        JSONArray result = new JSONArray();
        configuredRobots.get().stream().filter(StarweaveSessionManager::isMainRobot)
                .sorted(Comparator.comparing(AcpRobotParam::getName))
                .forEach(robot -> {
                    String groupId = StarweaveIdentity.groupId(instanceId, robot.getName());
                    AcpRobotParam target = findPrimaryRobot(groupId);
                    if (target == null || !robot.getName().equals(target.getName())) return;
                    JSONObject item = new JSONObject(true);
                    item.put("groupId", groupId);
                    item.put("robotName", robot.getName());
                    result.add(item);
                });
        return result;
    }

    public JSONObject openChannelPrimary(String groupId) throws Exception {
        AcpRobotParam robot = requirePrimaryRobot(groupId);
        return open(robot, StarweaveIdentity.identity(instanceId, robot.getName()));
    }

    private AcpRobotParam requirePrimaryRobot(String groupId) {
        AcpRobotParam robot = findPrimaryRobot(groupId);
        if (robot == null) throw new IllegalArgumentException("请选择可用的独立智能体");
        return robot;
    }

    private AcpRobotParam findPrimaryRobot(String groupId) {
        if (groupId == null || groupId.trim().isEmpty() || isReplicaGroup(groupId)) return null;
        StarweaveSessionIndex.Entry primary = index.get(groupId);
        if (primary != null) {
            AcpRobotParam robot = robotResolver.resolve(primary.getRobotName());
            return isMainRobot(robot) && matchesPrimaryGroup(robot, groupId) ? robot : null;
        }
        AcpRobotParam match = null;
        for (AcpRobotParam robot : configuredRobots.get()) {
            if (!isMainRobot(robot) || !matchesPrimaryGroup(robot, groupId)) continue;
            if (match != null) return null;
            match = robot;
        }
        return match;
    }

    private boolean matchesPrimaryGroup(AcpRobotParam robot, String groupId) {
        return groupId.equals(StarweaveIdentity.groupId(instanceId, robot.getName()));
    }

    private static boolean isMainRobot(AcpRobotParam robot) {
        return robot != null && robot.getName() != null && !robot.getName().trim().isEmpty()
                && robot.isEnabled() && !robot.isOnlySubAgent() && !robot.isOnlyTeamMember();
    }

    public boolean hasReplicaAddress(String name) {
        return replicas.hasAddress(name);
    }

    public boolean isReplicaGroup(String groupId) {
        return groupId != null && groupId.startsWith("starweave-replica-");
    }

    public boolean isActiveReplica(String groupId) {
        return findReplica(groupId, true) != null;
    }

    public void onReplicaDeleted(java.util.function.Consumer<String> listener) {
        this.replicaDeleted = Objects.requireNonNull(listener, "listener");
    }

    public boolean isReplicaOf(String groupId, String primaryGroup) {
        if (!isReplicaGroup(groupId)) return false;
        StarweaveReplicaStore.Replica replica = findReplica(groupId, true);
        AcpRobotParam primary = replica == null ? null : findPrimaryRobot(primaryGroup);
        return primary != null && primary.getName().equals(replica.source);
    }

    public boolean ownsChannelReplica(String groupId, String primaryGroup, String channelId,
                                       String chatType, String chatId) {
        StarweaveReplicaStore.Replica replica = findReplica(groupId, true);
        if (replica == null) return false;
        AcpRobotParam primary = findPrimaryRobot(primaryGroup);
        if (primary == null || !primary.getName().equals(replica.source)) return false;
        JSONArray key = new JSONArray();
        key.add(channelId);
        key.add(chatType);
        key.add(chatId);
        return key.toJSONString().equals(replica.binding);
    }

    public JSONObject openGroup(String groupId) throws Exception {
        if (isReplicaGroup(groupId)) {
            StarweaveReplicaStore.Replica replica = findReplica(groupId, true);
            if (replica == null) throw new IllegalStateException("会话已删除或不存在");
            return openReplica(replica);
        }
        return open(requireEntry(groupId).getRobotName());
    }

    public void refreshReplicas(String previousName, String currentName) throws Exception {
        replicas.renameSource(previousName, currentName);
        AcpRobotParam source = robotResolver.resolve(currentName);
        for (StarweaveReplicaStore.Replica replica : replicas.active()) {
            if (!currentName.equals(replica.source)) continue;
            String groupId = replicaGroup(replica);
            synchronized (openLocks.computeIfAbsent(groupId, ignored -> new Object())) {
                AcpClient client = registry.getClient(groupId);
                if (client == null || replica.deleted) continue;
                if (source == null || !source.isEnabled() || source.isOnlySubAgent() || source.isOnlyTeamMember()) {
                    registry.closeByGroupId(groupId);
                    replicaDeleted.accept(groupId);
                } else if (client.getState() != AbstractAcpClient.State.BUSY) {
                    boolean sleeping = client.getState() == AbstractAcpClient.State.SLEEP;
                    registry.closeByGroupId(groupId);
                    openReplica(replica);
                    if (sleeping) registry.getClient(groupId).restoreSleepAfterRestart();
                }
            }
        }
    }

    public java.util.Map<String, AcpRobotParam> replicaRobots() {
        java.util.Map<String, AcpRobotParam> result = new java.util.LinkedHashMap<>();
        for (StarweaveReplicaStore.Replica replica : replicas.active()) {
            AcpRobotParam source = robotResolver.resolve(replica.source);
            if (source != null) result.put(replicaGroup(replica), runtimeRobot(replica, source));
        }
        return result;
    }

    private StarweaveReplicaStore.Replica findReplica(String key, boolean byGroup) {
        if (key == null) return null;
        for (StarweaveReplicaStore.Replica replica : replicas.active()) {
            if (key.equals(byGroup ? replicaGroup(replica) : replica.address)) return replica;
        }
        return null;
    }

    private static String replicaGroup(StarweaveReplicaStore.Replica replica) {
        return "starweave-replica-" + replica.id;
    }

    private AcpRobotParam runtimeRobot(StarweaveReplicaStore.Replica replica, AcpRobotParam source) {
        com.google.gson.Gson gson = new com.google.gson.Gson();
        AcpRobotParam robot = gson.fromJson(gson.toJsonTree(source), AcpRobotParam.class);
        robot.setName(replica.address);
        robot.useRuntimeSource(source);
        if (robot.getEmbeddedPi() != null) robot.getEmbeddedPi().setStateId(replica.id);
        return robot;
    }

    private JSONObject openReplica(StarweaveReplicaStore.Replica replica) throws Exception {
        String groupId = replicaGroup(replica);
        synchronized (openLocks.computeIfAbsent(groupId, ignored -> new Object())) {
            if (replica.deleted) throw new IllegalStateException("会话已删除");
            AcpRobotParam source = requireRobot(replica.source);
            AcpClientIdentity identity = AcpClientIdentity.starweave(groupId,
                    "starweave-local:" + instanceId + ":" + groupId, "starweave/" + groupId,
                    StarweaveIdentity.ownerId(instanceId), source.getName());
            return open(runtimeRobot(replica, source), identity);
        }
    }

    private JSONObject open(AcpRobotParam robot, AcpClientIdentity identity) throws Exception {
        String groupId = identity.getLogicalId();
        synchronized (openLocks.computeIfAbsent(groupId, ignored -> new Object())) {
            AcpClient existing = registry.getClient(groupId);
            if (existing != null) {
                if (!existing.getClientIdentity().isStarweave()) {
                    throw new IllegalStateException("groupId is occupied by a non-Starweave client");
                }
                StarweaveSessionIndex.Entry entry = index.get(groupId);
                if (entry == null || !entry.isActive()
                        || !Objects.equals(entry.getCurrentSessionId(), existing.getSessionId())) {
                    entry = index.activate(robot.getName(), groupId, existing.getSessionId());
                }
                return view(existing, entry);
            }

            StarweaveSessionIndex.Entry previous = index.get(groupId);
            boolean forceNew = previous == null || previous.isForceNewOnNextOpen()
                    || !previous.isActive();
            AcpClient created = sessionService.create(identity, robot.getWorkDir(), robot,
                    forceNew, clientInitializer(groupId, robot));
            StarweaveSessionIndex.Entry active = index.activate(
                    robot.getName(), groupId, created.getSessionId());
            if (created.getRecreatedEmptySessionId() != null) {
                eventStore.append(groupId, created.getSessionId(), active.getGeneration(),
                        "SESSION_REPLACED", replacementPayload(created.getRecreatedEmptySessionId(),
                                created.getSessionId(), "CODEX_EMPTY"));
            }
            eventStore.append(groupId, created.getSessionId(), active.getGeneration(),
                    "SESSION_STATE_CHANGED", statePayload(created));
            return view(created, active);
        }
    }

    /**
     * Restores an ACTIVE Starweave slot after its robot client was rebuilt.
     * A rename retires the old logical slot and opens the renamed robot as a
     * fresh slot; an ordinary refresh reloads the existing provider session.
     */
    public JSONObject reopenAfterRobotRefresh(String previousRobotName,
                                              String robotName) throws Exception {
        String previousName = requireText(previousRobotName, "previousRobotName");
        String currentName = requireText(robotName, "robotName");
        String previousGroupId = StarweaveIdentity.identity(
                instanceId, previousName).getLogicalId();
        StarweaveSessionIndex.Entry previous = index.get(previousGroupId);
        if (previous == null || !previous.isActive()) return null;

        if (!previousName.equals(currentName)) {
            registry.closeByGroupId(previousGroupId);
            turnTracker(previousGroupId).reset();
            StarweaveSessionIndex.Entry deleted = index.markDeleted(previousGroupId);
            JSONObject payload = new JSONObject(true);
            payload.put("reason", "ROBOT_REFRESH_RENAME");
            payload.put("robotName", currentName);
            eventStore.append(previousGroupId, previous.getCurrentSessionId(),
                    deleted.getGeneration(), "SESSION_DELETED", payload);
        }
        return open(currentName);
    }

    /**
     * Restarts every persisted ACTIVE slot after the runtime is rebuilt.
     * A broken or no-longer-eligible robot remains visible as CLOSED and does
     * not prevent the remaining Starweave sessions from being recovered.
     */
    public JSONObject recoverActiveSessions() {
        return recoverActiveSessions(groupId -> false);
    }

    public JSONObject recoverActiveSessions(Predicate<String> restoreSleeping) {
        Objects.requireNonNull(restoreSleeping, "restoreSleeping");
        JSONArray recovered = new JSONArray();
        JSONArray failed = new JSONArray();
        int attempted = 0;
        for (StarweaveSessionIndex.Entry entry : index.snapshot()) {
            if (!entry.isActive() || (isReplicaGroup(entry.getGroupId())
                    && !isActiveReplica(entry.getGroupId()))) continue;
            attempted++;
            try {
                JSONObject view = openGroup(entry.getGroupId());
                AcpClient client = registry.getClient(entry.getGroupId());
                if (client != null && restoreSleeping.test(entry.getGroupId())) {
                    client.restoreSleepAfterRestart();
                    view = view(client, index.get(entry.getGroupId()));
                }
                recovered.add(view);
            } catch (Exception error) {
                JSONObject failure = new JSONObject(true);
                failure.put("robotName", entry.getRobotName());
                failure.put("groupId", entry.getGroupId());
                failure.put("message", error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage());
                failed.add(failure);
            }
        }
        JSONObject result = new JSONObject(true);
        result.put("attempted", attempted);
        result.put("recoveredCount", recovered.size());
        result.put("failedCount", failed.size());
        result.put("recovered", recovered);
        result.put("failed", failed);
        return result;
    }

    public JSONArray list() {
        JSONArray result = new JSONArray();
        for (StarweaveSessionIndex.Entry entry : index.snapshot()) {
            if (!entry.isActive() || (isReplicaGroup(entry.getGroupId())
                    && !isActiveReplica(entry.getGroupId()))) continue;
            AcpClient client = registry.getClient(entry.getGroupId());
            JSONObject item = client == null ? view(entry) : view(client, entry);
            result.add(item);
        }
        return result;
    }

    public JSONObject status(String groupId) {
        StarweaveSessionIndex.Entry entry = requireEntry(groupId);
        AcpClient client = registry.getClient(groupId);
        return client == null ? view(entry) : view(client, entry);
    }

    public JSONObject send(String groupId, String message, String expectedSessionId,
                           long expectedGeneration, String busyPolicy) {
        return send(groupId, message, expectedSessionId, expectedGeneration,
                busyPolicy, Collections.emptyList());
    }

    public JSONObject send(String groupId, String message, String expectedSessionId,
                           long expectedGeneration, String busyPolicy,
                           List<String> uploadIds) {
        return send(groupId, message, expectedSessionId, expectedGeneration, busyPolicy, uploadIds, null);
    }

    public JSONObject send(String groupId, String message, String expectedSessionId,
                           long expectedGeneration, String busyPolicy,
                           List<String> uploadIds, String clientMessageId) {
        StarweaveSessionIndex.Entry entry = requireCurrent(
                groupId, expectedSessionId, expectedGeneration);
        List<StarweaveUploadStore.ResolvedUpload> uploads = new java.util.ArrayList<>();
        List<Map<String, String>> files = new java.util.ArrayList<>();
        if (uploadIds != null) {
            if (uploadIds.size() > 10) throw new IllegalArgumentException("at most 10 uploads per message");
            for (String uploadId : uploadIds) {
                StarweaveUploadStore.ResolvedUpload upload = uploadStore.resolve(
                        uploadId, groupId, expectedSessionId, expectedGeneration);
                uploads.add(upload);
                Map<String, String> file = new java.util.LinkedHashMap<>();
                file.put(upload.fileName, java.util.Base64.getEncoder()
                        .encodeToString(upload.bytes));
                files.add(file);
            }
        }
        StarweaveTurnTracker turns = turnTracker(groupId);
        AcpClient beforeSend = registry.getClient(groupId);
        boolean sentWhileBusy = beforeSend != null
                && beforeSend.getState() == AbstractAcpClient.State.BUSY;
        String turnId = sentWhileBusy ? turns.beginPending() : turns.begin();
        PromptCommandResult result;
        try {
            result = sessionService.send(groupId, message,
                    files.isEmpty() ? null : files, busyPolicy);
        } catch (RuntimeException error) {
            turns.clear(turnId);
            throw error;
        }
        JSONObject response = commandResult(result);
        if (result.isAccepted()) {
            // 睡眠唤醒可能刚刚轮转到全新会话：事件必须落库到唤醒后的身份，
            // 否则用户消息会留在旧会话，且下一次发送命中过期 generation。
            StarweaveSessionIndex.Entry current = index.get(groupId);
            String eventSessionId = current != null && current.isActive()
                    ? current.getCurrentSessionId() : entry.getCurrentSessionId();
            long eventGeneration = current != null
                    ? current.getGeneration() : entry.getGeneration();
            JSONObject payload = new JSONObject(true);
            payload.put("content", message);
            payload.put("source", "STARWEAVE");
            payload.put("messageId", clientMessageId);
            JSONArray attachments = new JSONArray();
            for (StarweaveUploadStore.ResolvedUpload upload : uploads) {
                JSONObject attachment = new JSONObject(true);
                attachment.put("fileName", upload.fileName);
                attachment.put("size", upload.bytes.length);
                attachments.add(attachment);
                uploadStore.delete(upload.uploadId);
            }
            payload.put("attachments", attachments);
            eventStore.append(groupId, eventSessionId,
                    turnId, eventGeneration, "USER_MESSAGE_ACCEPTED", payload);
            StarweaveReplicaStore.Replica replica = findReplica(groupId, true);
            if (replica == null || replica.binding == null) {
                String title = shortTitle(message);
                if (title != null) {
                    try {
                        replicas.setTitleIfAbsent(groupId, title);
                    } catch (java.io.UncheckedIOException error) {
                        org.slf4j.LoggerFactory.getLogger(StarweaveSessionManager.class)
                                .warn("会话标题保存失败, groupId={}", groupId, error);
                    }
                }
            }
        } else {
            turns.clear(turnId);
        }
        return response;
    }

    public JSONObject upload(String groupId, String sessionId, long generation,
                             String fileName, String contentBase64) {
        requireCurrent(groupId, sessionId, generation);
        return uploadStore.stage(groupId, sessionId, generation,
                fileName, contentBase64);
    }

    public void publishInbound(String groupId, String sessionId, String content,
                               String source, JSONObject metadata) {
        StarweaveSessionIndex.Entry entry = requireEntry(groupId);
        if (!entry.isActive() || !Objects.equals(entry.getCurrentSessionId(), sessionId)) {
            throw stale("channel event targets an old session");
        }
        JSONObject payload = metadata == null
                ? new JSONObject(true) : new JSONObject(metadata);
        payload.put("content", content);
        payload.put("source", source == null ? "EXTERNAL" : source);
        eventStore.append(groupId, sessionId, turnTracker(groupId).currentOrBegin(),
                entry.getGeneration(), "CHANNEL_MESSAGE_RECEIVED", payload);
    }

    public JSONArray resources(String groupId, String sessionId, long generation) {
        AcpClient client = requireResourceClient(groupId, sessionId, generation);
        JSONArray result = new JSONArray();
        for (java.nio.file.Path path : safeResourcePaths(client, sessionId)) {
            JSONObject item = new JSONObject(true);
            item.put("resourceId", resourceId(groupId, sessionId, generation, path));
            item.put("fileName", path.getFileName().toString());
            try { item.put("size", java.nio.file.Files.size(path)); }
            catch (java.io.IOException ignored) { item.put("size", 0L); }
            item.put("contentType", contentType(path));
            result.add(item);
        }
        return result;
    }

    public JSONObject previewResource(String groupId, String sessionId, long generation,
                                      String requestedResourceId) {
        java.nio.file.Path path = resolveResource(
                groupId, sessionId, generation, requestedResourceId);
        JSONObject result = new JSONObject(true);
        result.put("resourceId", requestedResourceId);
        try {
            result.putAll(com.mola.cmd.proxy.app.acp.filepreview.SessionResourcePreview.read(path, contentType(path)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("failed to preview session resource", e);
        }
        return result;
    }

    /** Reads a text link against the selected session's workspace. */
    public com.mola.cmd.proxy.app.acp.filepreview.TextFilePreviewResult previewTextFile(
            String requestId, String groupId, String sessionId, long generation,
            String path, Integer maxBytes, String charset) {
        AcpClient client = requireResourceClient(groupId, sessionId, generation);
        return com.mola.cmd.proxy.app.acp.filepreview.TextFilePreviewReader.readVisual(
                requestId, client.getWorkspacePath(), path, maxBytes, charset);
    }

    public com.mola.cmd.proxy.app.acp.filepreview.TextFilePreviewResult downloadFile(
            String requestId, String groupId, String sessionId, long generation, String path) {
        AcpClient client = requireResourceClient(groupId, sessionId, generation);
        return com.mola.cmd.proxy.app.acp.filepreview.TextFilePreviewReader.download(
                requestId, client.getWorkspacePath(), path);
    }

    public StarweaveResourcePayload downloadResource(
            String groupId, String sessionId, long generation, String requestedResourceId) {
        java.nio.file.Path path = resolveResource(
                groupId, sessionId, generation, requestedResourceId);
        return readResource(path, StarweaveUploadStore.MAX_FILE_BYTES);
    }

    public JSONObject cancel(String groupId, String expectedSessionId,
                             long expectedGeneration) {
        requireCurrent(groupId, expectedSessionId, expectedGeneration);
        return commandResult(sessionService.cancel(groupId));
    }

    public JSONObject newSession(String groupId, String expectedSessionId,
                                 long expectedGeneration) throws Exception {
        StarweaveSessionIndex.Entry entry = requireCurrent(
                groupId, expectedSessionId, expectedGeneration);
        AcpClient current = requireReadyClient(groupId, false);
        AcpClient replacement = sessionService.replaceIfCurrent(
                groupId, current, null,
                clientInitializer(groupId, current.getRobotParam()));
        if (replacement == null) throw stale("client changed while creating a new session");
        StarweaveSessionIndex.Entry updated = index.updateSession(
                groupId, replacement.getSessionId());
        turnTracker(groupId).reset();
        eventStore.append(groupId, replacement.getSessionId(), updated.getGeneration(),
                "SESSION_REPLACED", replacementPayload(
                        entry.getCurrentSessionId(), replacement.getSessionId(), "MANUAL"));
        return view(replacement, updated);
    }

    public JSONObject restore(String groupId, String targetSessionId,
                              String expectedSessionId,
                              long expectedGeneration) throws Exception {
        StarweaveSessionIndex.Entry entry = requireCurrent(
                groupId, expectedSessionId, expectedGeneration);
        requireReadyClient(groupId);
        sessionService.restore(groupId, requireText(targetSessionId, "targetSessionId"),
                restored -> featureAndListener(groupId, restored, restored.getRobotParam()));
        AcpClient restored = registry.getClient(groupId);
        if (restored == null || !restored.getClientIdentity().isStarweave()) {
            throw new IllegalStateException("restored Starweave client is unavailable");
        }
        StarweaveSessionIndex.Entry updated = index.updateSession(
                groupId, restored.getSessionId());
        turnTracker(groupId).reset();
        eventStore.append(groupId, restored.getSessionId(), updated.getGeneration(),
                "SESSION_REPLACED", replacementPayload(
                        entry.getCurrentSessionId(), restored.getSessionId(), "RESTORE"));
        return view(restored, updated);
    }

    private static String shortTitle(String title) {
        if (title == null || title.trim().isEmpty()) return null;
        String clean = title.trim().replaceAll("\\s+", " ");
        int count = clean.codePointCount(0, clean.length());
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(80, count)));
    }

    public JSONObject delete(String groupId, String sessionId,
                             long expectedGeneration) {
        synchronized (openLocks.computeIfAbsent(groupId, ignored -> new Object())) {
            StarweaveSessionIndex.Entry entry = requireCurrent(groupId, sessionId, expectedGeneration);
            AcpClient client = registry.getClient(groupId);
            if (client != null && client.getState() == AbstractAcpClient.State.BUSY) {
                throw new IllegalStateException("BUSY session must be cancelled before deletion");
            }
            StarweaveReplicaStore.Replica replica = findReplica(groupId, true);
            if (replica != null) replicas.delete(replica);
            registry.closeByGroupId(groupId);
            if (replica != null) replicaDeleted.accept(groupId);
            turnTracker(groupId).reset();
            StarweaveSessionIndex.Entry deleted = index.markDeleted(groupId);
            eventStore.append(groupId, entry.getCurrentSessionId(),
                    deleted.getGeneration(), "SESSION_DELETED", new JSONObject(true));
            return view(deleted);
        }
    }

    public JSONArray events(String groupId, String sessionId, long afterSeq) {
        requireKnownSession(groupId, sessionId);
        ensureHistoryProjection(groupId, sessionId);
        JSONArray result = new JSONArray();
        for (StarweaveSessionEvent event : eventStore.snapshot(
                groupId, sessionId, afterSeq)) result.add(event.toJson());
        return result;
    }

    public JSONObject eventBatch(String groupId, String sessionId, long afterSeq,
                                 Long generation) {
        if (generation == null) {
            requireKnownSession(groupId, sessionId);
            ensureHistoryProjection(groupId, sessionId);
        } else {
            requireCurrent(groupId, sessionId, generation);
        }
        if (afterSeq == 0L && generation == null && sessionId != null) {
            return eventStore.sessionSnapshot(groupId, sessionId).toJson();
        }
        return eventStore.read(groupId, sessionId, afterSeq, generation).toJson();
    }

    public JSONObject historyPage(String groupId, String sessionId, String before, int limit) {
        requireKnownSession(groupId, sessionId); ensureHistoryProjection(groupId, sessionId);
        return eventStore.historyPage(groupId, sessionId, before, limit);
    }

    public JSONObject awaitEventBatch(String groupId, String sessionId, long afterSeq,
                                      Long generation, long timeoutMillis) {
        if (generation == null) requireKnownSession(groupId, sessionId);
        else requireCurrent(groupId, sessionId, generation);
        return eventStore.await(groupId, sessionId, afterSeq,
                generation, timeoutMillis).toJson();
    }

    /** Reinstalls Starweave projection hooks when a shared lifecycle path replaces a client. */
    public void initializeReplacement(String groupId, AcpClient client,
                                      AcpRobotParam robot) throws Exception {
        if (client == null || !client.getClientIdentity().isStarweave()) {
            throw new IllegalArgumentException("replacement is not a Starweave client");
        }
        featureAndListener(groupId, client, robot);
    }

    /** Publishes a replacement performed by schedule/idle lifecycle code. */
    public void onSessionReplaced(String groupId, String oldSessionId,
                                  String newSessionId, String reason) {
        AcpClient client = registry.getClient(groupId);
        if (client == null || !client.getClientIdentity().isStarweave()
                || !Objects.equals(client.getSessionId(), newSessionId)) {
            throw new IllegalStateException("Starweave replacement is no longer current");
        }
        StarweaveSessionIndex.Entry updated = index.updateSession(groupId, newSessionId);
        turnTracker(groupId).reset();
        eventStore.append(groupId, newSessionId, updated.getGeneration(),
                "SESSION_REPLACED", replacementPayload(
                        oldSessionId, newSessionId, reason));
    }

    /**
     * Synchronizes the durable session index when a sleeping client wakes into a
     * deferred fresh session. Unlike {@link #onSessionReplaced}, the originating
     * turn is still in flight, so the turn tracker must be preserved: the user
     * message, lifecycle event, and reply all belong to the same logical turn.
     */
    public void onSessionRotatedOnWake(String groupId, String oldSessionId,
                                       String newSessionId) {
        AcpClient client = registry.getClient(groupId);
        if (client == null || !client.getClientIdentity().isStarweave()
                || !Objects.equals(client.getSessionId(), newSessionId)) {
            throw new IllegalStateException("Starweave wake rotation is no longer current");
        }
        StarweaveSessionIndex.Entry updated = index.updateSession(groupId, newSessionId);
        eventStore.append(groupId, newSessionId, updated.getGeneration(),
                "SESSION_REPLACED", replacementPayload(
                        oldSessionId, newSessionId,
                        oldSessionId != null && oldSessionId.equals(client.getRecreatedEmptySessionId())
                                ? "CODEX_EMPTY" : "AUTO_IDLE"));
    }

    private AcpClientRegistry.ClientInitializer clientInitializer(
            String groupId, AcpRobotParam robot) {
        return client -> featureAndListener(groupId, client, robot);
    }

    private void featureAndListener(String groupId, AcpClient client,
                                    AcpRobotParam robot) throws Exception {
        client.setLegacyEmptySessionCheck(id -> {
            StarweaveSessionIndex.Entry entry = index.get(groupId);
            return entry != null && entry.isActive() && !entry.isForceNewOnNextOpen()
                    && id.equals(entry.getCurrentSessionId())
                    && eventStore.isUnusedManualSession(groupId, id, entry.getGeneration());
        });
        client.setGlobalListener(new StarweaveAcpResponseListener(
                groupId, client::getSessionId,
                () -> generation(groupId), eventStore, turnTracker(groupId)));
        client.setSessionRotationListener((previousSessionId, newSessionId) ->
                onSessionRotatedOnWake(groupId, previousSessionId, newSessionId));
        client.setContextHandoffReady(() -> eventStore.append(groupId, client.getSessionId(),
                generation(groupId), "SESSION_STATE_CHANGED", statePayload(client)));
        client.setSessionTransitionListener((previousSessionId, newSessionId, prompt, messageId, continuation) -> {
            onSessionReplaced(groupId, previousSessionId, newSessionId,
                    continuation ? "CONTEXT_CONTINUATION" : "AGENT_TOOL");
            if (continuation) {
                turnTracker(groupId).begin();
                return;
            }
            JSONObject payload = new JSONObject(true);
            payload.put("content", prompt);
            payload.put("messageId", messageId);
            payload.put("source", "AGENT_TOOL");
            payload.put("attachments", new JSONArray());
            eventStore.append(groupId, newSessionId, turnTracker(groupId).begin(),
                    generation(groupId), "USER_MESSAGE_ACCEPTED", payload);
        });
        featureInitializer.initialize(groupId, client, robot);
    }

    private long generation(String groupId) {
        StarweaveSessionIndex.Entry entry = index.get(groupId);
        return entry == null ? 1L : entry.getGeneration();
    }

    private StarweaveTurnTracker turnTracker(String groupId) {
        return turnTrackers.computeIfAbsent(groupId,
                ignored -> new StarweaveTurnTracker());
    }

    private void requireKnownSession(String groupId, String sessionId) {
        StarweaveSessionIndex.Entry entry = requireEntry(groupId);
        String requiredSessionId = requireText(sessionId, "sessionId");
        if (Objects.equals(entry.getCurrentSessionId(), requiredSessionId)) return;
        AcpClient client = registry.getClient(groupId);
        if (client != null) {
            for (ConversationHistoryManager.SessionSummary summary
                    : client.getHistoryManager().listRecentSessions(100)) {
                if (Objects.equals(summary.getSessionId(), requiredSessionId)) return;
            }
        }
        throw new IllegalArgumentException("session is not owned by this Starweave agent");
    }

    private AcpClient requireResourceClient(String groupId, String sessionId,
                                            long generation) {
        requireCurrent(groupId, sessionId, generation);
        AcpClient client = registry.getClient(groupId);
        if (client == null || !client.getClientIdentity().isStarweave()) {
            throw new IllegalStateException("Starweave session is unavailable");
        }
        return client;
    }

    private List<java.nio.file.Path> safeResourcePaths(AcpClient client, String sessionId) {
        java.nio.file.Path root = client.getHistoryManager()
                .getSessionFilesDirectory(sessionId);
        if (!java.nio.file.Files.isDirectory(root,
                java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Collections.emptyList();
        List<java.nio.file.Path> result = new java.util.ArrayList<>();
        try {
            java.nio.file.Path realRoot = root.toRealPath(
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            try (java.util.stream.Stream<java.nio.file.Path> children =
                         java.nio.file.Files.list(realRoot)) {
                children.limit(201).forEach(path -> {
                    try {
                        if (java.nio.file.Files.isSymbolicLink(path)
                                || !java.nio.file.Files.isRegularFile(path,
                                java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
                        java.nio.file.Path real = path.toRealPath(
                                java.nio.file.LinkOption.NOFOLLOW_LINKS);
                        if (real.getParent().equals(realRoot)) result.add(real);
                    } catch (java.io.IOException ignored) { }
                });
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("failed to enumerate session resources", e);
        }
        try {
            java.nio.file.Path workspace = java.nio.file.Paths.get(client.getWorkspacePath())
                    .toAbsolutePath().normalize().toRealPath(
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
            for (String value : client.getHistoryManager().getFileAbsolutePaths()) {
                java.nio.file.Path candidate = java.nio.file.Paths.get(value)
                        .toAbsolutePath().normalize();
                if (java.nio.file.Files.isSymbolicLink(candidate)
                        || !java.nio.file.Files.isRegularFile(candidate,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                java.nio.file.Path real = candidate.toRealPath(
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (real.startsWith(workspace) && !result.contains(real)) result.add(real);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("failed to validate workspace resources", e);
        }
        if (result.size() > 200) throw new IllegalStateException("too many session resources");
        result.sort(java.util.Comparator.comparing(path -> path.getFileName().toString()));
        return result;
    }

    private java.nio.file.Path resolveResource(String groupId, String sessionId,
                                               long generation, String requestedResourceId) {
        if (requestedResourceId == null || !requestedResourceId.matches("r-[0-9a-f]{32}")) {
            throw new IllegalArgumentException("invalid resourceId");
        }
        AcpClient client = requireResourceClient(groupId, sessionId, generation);
        for (java.nio.file.Path path : safeResourcePaths(client, sessionId)) {
            if (requestedResourceId.equals(resourceId(
                    groupId, sessionId, generation, path))) return path;
        }
        throw new IllegalArgumentException("resource not found in current session generation");
    }

    private static String resourceId(String groupId, String sessionId, long generation,
                                     java.nio.file.Path path) {
        String value = groupId + "\n" + sessionId + "\n" + generation
                + "\n" + path.toString();
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte item : digest) hex.append(String.format("%02x", item & 0xff));
            return "r-" + hex.substring(0, 32);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static StarweaveResourcePayload readResource(java.nio.file.Path path,
                                                          int maxBytes) {
        try {
            long size = java.nio.file.Files.size(path);
            if (size > maxBytes) {
                if (maxBytes == StarweaveUploadStore.MAX_FILE_BYTES) {
                    throw new IllegalArgumentException("resource exceeds download limit");
                }
                byte[] bytes = new byte[maxBytes];
                try (java.io.InputStream input = java.nio.file.Files.newInputStream(path)) {
                    int offset = 0;
                    while (offset < bytes.length) {
                        int count = input.read(bytes, offset, bytes.length - offset);
                        if (count < 0) break;
                        offset += count;
                    }
                    if (offset < bytes.length) bytes = java.util.Arrays.copyOf(bytes, offset);
                }
                return new StarweaveResourcePayload(path.getFileName().toString(),
                        contentType(path), bytes);
            }
            return new StarweaveResourcePayload(path.getFileName().toString(),
                    contentType(path), java.nio.file.Files.readAllBytes(path));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("failed to read session resource", e);
        }
    }

    private static String contentType(java.nio.file.Path path) {
        try {
            String detected = java.nio.file.Files.probeContentType(path);
            if (detected != null) return detected;
        } catch (java.io.IOException ignored) { }
        return "application/octet-stream";
    }

    /**
     * Older Provider histories predate the Starweave journal. Project them once
     * into the same structured event contract so restore renders immediately.
     */
    private void ensureHistoryProjection(String groupId, String sessionId) {
        if (eventStore.hasDurableEvents(groupId, sessionId)) return;
        Object lock = historyProjectionLocks.computeIfAbsent(
                groupId + "\n" + sessionId, ignored -> new Object());
        synchronized (lock) {
            if (eventStore.hasDurableEvents(groupId, sessionId)) return;
            AcpClient client = registry.getClient(groupId);
            if (client == null) return;
            List<ContextMessage> history = client.getHistoryManager()
                    .getFullHistory(sessionId, Objects.equals(sessionId, client.getSessionId()));
            if (history.isEmpty()) return;
            long generation = generation(groupId);
            String turnId = null;
            for (ContextMessage message : history) {
                if (message.getRole() == ContextMessage.Role.USER) {
                    if (!message.isVisibleUserMessage()
                            || isLegacyTaskPrompt(message.getContent())) {
                        continue;
                    }
                    if (turnId != null) appendImportedTerminal(
                            groupId, sessionId, turnId, generation);
                    turnId = java.util.UUID.randomUUID().toString();
                    JSONObject payload = new JSONObject(true);
                    payload.put("content", message.getContent());
                    payload.put("source", "HISTORY");
                    eventStore.append(groupId, sessionId, turnId, generation,
                            "USER_MESSAGE_ACCEPTED", payload);
                } else if (message.getRole() == ContextMessage.Role.ASSISTANT) {
                    if (turnId == null) turnId = java.util.UUID.randomUUID().toString();
                    JSONObject payload = new JSONObject(true);
                    payload.put("text", message.getContent());
                    payload.put("source", "HISTORY");
                    eventStore.append(groupId, sessionId, turnId, generation,
                            "ASSISTANT_MESSAGE_DELTA", payload);
                } else if (message.getRole() == ContextMessage.Role.TOOL) {
                    if (turnId == null) turnId = java.util.UUID.randomUUID().toString();
                    JSONObject payload = new JSONObject(true);
                    payload.put("toolCallId", message.getToolCallId());
                    payload.put("title", message.getToolName());
                    payload.put("status", message.getStatus());
                    JSONObject update = new JSONObject(true);
                    update.put("rawInput", message.getRawInput() == null ? null
                            : com.alibaba.fastjson.JSON.parse(message.getRawInput().toString()));
                    update.put("rawOutput", message.getRawOutput() == null ? null
                            : com.alibaba.fastjson.JSON.parse(message.getRawOutput().toString()));
                    payload.put("update", update);
                    payload.put("source", "HISTORY");
                    eventStore.append(groupId, sessionId, turnId, generation,
                            "TOOL_CALL_UPDATED", payload);
                }
            }
            if (turnId != null) appendImportedTerminal(
                    groupId, sessionId, turnId, generation);
        }
    }

    private static boolean isLegacyTaskPrompt(String content) {
        if (content == null) return false;
        String normalized = content.trim();
        return normalized.startsWith("[Starweave Task]\n")
                && normalized.contains("\neventId: ")
                && normalized.contains("\neventType: ")
                && normalized.contains("\ntaskId: ");
    }

    private void appendImportedTerminal(String groupId, String sessionId,
                                        String turnId, long generation) {
        JSONObject payload = new JSONObject(true);
        payload.put("source", "HISTORY");
        eventStore.append(groupId, sessionId, turnId, generation,
                "TURN_COMPLETED", payload);
    }

    private AcpRobotParam requireRobot(String robotName) {
        AcpRobotParam robot = robotResolver.resolve(requireText(robotName, "robotName"));
        if (robot == null) throw new IllegalArgumentException("robot not found: " + robotName);
        if (!robot.isEnabled()) throw new IllegalStateException("robot is disabled: " + robotName);
        if (robot.isOnlySubAgent() || robot.isOnlyTeamMember()) {
            throw new IllegalStateException("robot cannot create a MAIN session: " + robotName);
        }
        return robot;
    }

    private StarweaveSessionIndex.Entry requireEntry(String groupId) {
        StarweaveSessionIndex.Entry entry = index.get(requireText(groupId, "groupId"));
        if (entry == null) throw new IllegalArgumentException("session not found: " + groupId);
        return entry;
    }

    private StarweaveSessionIndex.Entry requireCurrent(
            String groupId, String expectedSessionId, long expectedGeneration) {
        StarweaveSessionIndex.Entry entry = requireEntry(groupId);
        if (!entry.isActive()
                || !Objects.equals(entry.getCurrentSessionId(), expectedSessionId)
                || entry.getGeneration() != expectedGeneration) {
            throw stale("session identity changed");
        }
        return entry;
    }

    private AcpClient requireReadyClient(String groupId) {
        return requireReadyClient(groupId, true);
    }

    private AcpClient requireReadyClient(String groupId, boolean wakeSleeping) {
        AcpClient client = registry.getClient(groupId);
        if (wakeSleeping && client != null && client.getState() == AbstractAcpClient.State.SLEEP) {
            try {
                client.wakeIfSleeping();
            } catch (IOException e) {
                throw new IllegalStateException("session wake failed", e);
            }
        }
        if (client == null || (client.getState() != AbstractAcpClient.State.READY
                && (wakeSleeping || (client.getState() != AbstractAcpClient.State.SLEEP
                && client.getState() != AbstractAcpClient.State.ERROR)))) {
            throw new IllegalStateException(wakeSleeping
                    ? "session is not READY" : "session is not READY, SLEEP or ERROR");
        }
        if (!client.getClientIdentity().isStarweave()) {
            throw new IllegalStateException("session is not owned by Starweave");
        }
        return client;
    }

    private static IllegalStateException stale(String message) {
        return new IllegalStateException("SESSION_STALE: " + message);
    }

    private static JSONObject commandResult(PromptCommandResult result) {
        JSONObject value = new JSONObject(true);
        value.put("accepted", result.isAccepted());
        value.put("code", result.getCode());
        value.put("message", result.getResult());
        return value;
    }

    private JSONObject view(AcpClient client,
                                   StarweaveSessionIndex.Entry entry) {
        JSONObject value = view(entry);
        value.put("sessionId", client.getSessionId());
        value.put("state", client.getState().name());
        value.put("contextUsage", client.getContextUsagePercentage());
        value.put("lastActivityAt", Math.max(value.getLongValue("lastActivityAt"), client.getLastMessageAt()));
        String sessionId = client.getSessionId();
        if (value.getString("latestInput") == null && sessionId != null) {
            String historyKey = entry.getGroupId() + "\n" + sessionId;
            String legacy = legacyLatestInputs.computeIfAbsent(historyKey, ignored -> {
                List<ContextMessage> history = client.getHistoryManager().getFullHistory(sessionId, false);
                for (int i = history.size() - 1; i >= 0; i--) {
                    String preview = StarweaveLatestInput.fromHistory(history.get(i));
                    if (preview != null) return java.util.Optional.of(preview);
                }
                return java.util.Optional.empty();
            }).orElse(null);
            value.put("latestInput", legacy);
        }
        JSONArray sessions = new JSONArray();
        List<ConversationHistoryManager.SessionSummary> recent =
                client.getHistoryManager().listRecentSessions(50);
        for (ConversationHistoryManager.SessionSummary summary : recent) {
            JSONObject session = new JSONObject(true);
            session.put("sessionId", summary.getSessionId());
            session.put("preview", summary.getPreview());
            session.put("lastModified", summary.getLastModified());
            session.put("current", Objects.equals(
                    summary.getSessionId(), client.getSessionId()));
            sessions.add(session);
        }
        value.put("sessions", sessions);
        value.put("address", new AgentAddress(instanceId,
                client.getClientIdentity().getSurface(),
                client.getClientIdentity().getOwnerId(), entry.getRobotName()).toJson());
        return value;
    }

    private JSONObject view(StarweaveSessionIndex.Entry entry) {
        JSONObject value = new JSONObject(true);
        StarweaveReplicaStore.Replica replica = findReplica(entry.getGroupId(), true);
        value.put("robotName", replica == null ? entry.getRobotName() : replica.source);
        value.put("replicaNumber", replica == null ? null : replica.number);
        value.put("source", replica == null ? "primary" : replica.binding == null ? "manual" : "wecom");
        value.put("title", replicas.title(entry.getGroupId(),
                replica == null || replica.initialTitle == null ? "新对话" : replica.initialTitle));
        value.put("groupId", entry.getGroupId());
        value.put("sessionId", entry.getCurrentSessionId());
        value.put("generation", entry.getGeneration());
        value.put("active", entry.isActive());
        value.put("forceNewOnNextOpen", entry.isForceNewOnNextOpen());
        value.put("updatedAt", entry.getUpdatedAt());
        value.put("lastActivityAt", entry.isActive()
                ? Math.max(entry.getUpdatedAt(), eventStore.lastActivityAt(entry.getGroupId())) : entry.getUpdatedAt());
        value.put("latestInput", entry.isActive() ? eventStore.latestInput(entry.getGroupId()) : null);
        value.put("state", entry.isActive() ? "CLOSED" : "DELETED");
        value.put("sessions", new JSONArray());
        value.put("address", new AgentAddress(instanceId,
                com.mola.cmd.proxy.app.acp.acpclient.ClientSurface.STARWEAVE,
                StarweaveIdentity.ownerId(instanceId), entry.getRobotName()).toJson());
        return value;
    }

    private static JSONObject statePayload(AcpClient client) {
        JSONObject payload = new JSONObject(true);
        payload.put("state", client.getState().name());
        return payload;
    }

    private static JSONObject replacementPayload(String oldSessionId,
                                                 String newSessionId,
                                                 String reason) {
        JSONObject payload = new JSONObject(true);
        payload.put("oldSessionId", oldSessionId);
        payload.put("newSessionId", newSessionId);
        payload.put("reason", reason);
        return payload;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
