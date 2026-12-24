package com.mola.cmd.proxy.app.acp.channel;

import com.mola.cmd.proxy.app.acp.channel.model.ChannelReplyRoute;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelBinding;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelConfig;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelChatTarget;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelSendResult;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelDeliveryContext;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelOutboundTarget;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelTurnContext;
import com.mola.cmd.proxy.app.acp.channel.model.ChannelTurnProgress;
import com.mola.cmd.proxy.app.acp.channel.wecom.WeComProtocol;
import com.mola.cmd.proxy.app.acp.starweave.StarweaveSessionApiBridge;
import com.mola.cmd.proxy.app.acp.talkto.ExternalTalkToContactProvider;
import com.mola.cmd.proxy.app.acp.talkto.ExternalTalkToGateway;
import com.mola.cmd.proxy.app.acp.talkto.model.TalkToRequest;
import com.mola.cmd.proxy.app.acp.talkto.model.ExternalTalkToContact;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded turn-scoped route store and outbound channel gateway. */
public final class ChannelTalkToGateway implements ExternalTalkToGateway, ExternalTalkToContactProvider {
    private static final Logger logger = LoggerFactory.getLogger(ChannelTalkToGateway.class);
    private static final String PREFIX = "channel:";
    private static final String THINKING_PLACEHOLDER = "<think></think>";
    private static final String CONTINUING_NOTICE = "仍在处理中，完成后会在本会话发送结果。";
    private static final long STREAM_NOTICE_DELAY_NANOS = TimeUnit.SECONDS.toNanos(9 * 60 + 30);
    private static final int MAX_STREAM_CONTENT_BYTES = 20_480;
    private static final long DEFAULT_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final int DEFAULT_MAX_ROUTES = 10_000;

    private final Map<String, ChannelAdapter> adapters;
    private final Map<String, ChannelConfig> configs;
    private final ConcurrentHashMap<String, RouteEntry> routes = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final long ttlMs;
    private final int maxRoutes;
    private final long streamNoticeDelayNanos;
    private final ScheduledThreadPoolExecutor streamNotices = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "wecom-stream-notice");
        thread.setDaemon(true);
        return thread;
    });
    private final ThreadPoolExecutor progressSender = new ThreadPoolExecutor(4, 4, 30,
            TimeUnit.SECONDS, new ArrayBlockingQueue<>(DEFAULT_MAX_ROUTES), task -> {
                Thread thread = new Thread(task, "wecom-turn-progress");
                thread.setDaemon(true);
                return thread;
            });
    private volatile boolean progressEnabled = true;

    public ChannelTalkToGateway(Map<String, ChannelAdapter> adapters) {
        this(adapters, Collections.emptyMap(), DEFAULT_TTL_MS, DEFAULT_MAX_ROUTES);
    }

    ChannelTalkToGateway(Map<String, ChannelAdapter> adapters, long ttlMs, int maxRoutes) {
        this(adapters, Collections.emptyMap(), ttlMs, maxRoutes);
    }

    ChannelTalkToGateway(Map<String, ChannelAdapter> adapters,
                         Map<String, ChannelConfig> configs) {
        this(adapters, configs, DEFAULT_TTL_MS, DEFAULT_MAX_ROUTES);
    }

    ChannelTalkToGateway(Map<String, ChannelAdapter> adapters,
                         Map<String, ChannelConfig> configs,
                         long ttlMs, int maxRoutes) {
        this(adapters, configs, ttlMs, maxRoutes, STREAM_NOTICE_DELAY_NANOS);
    }

    ChannelTalkToGateway(Map<String, ChannelAdapter> adapters,
                         Map<String, ChannelConfig> configs,
                         long ttlMs, int maxRoutes, long streamNoticeDelayNanos) {
        this.adapters = adapters;
        this.configs = configs;
        this.ttlMs = ttlMs;
        this.maxRoutes = maxRoutes;
        this.streamNoticeDelayNanos = streamNoticeDelayNanos;
        streamNotices.setRemoveOnCancelPolicy(true);
        progressSender.allowCoreThreadTimeOut(true);
    }

    public String createRoute(String channelId, ChannelReplyRoute route) {
        return createRoute(channelId, route, null);
    }

    public String createRoute(String channelId, ChannelReplyRoute route, String ownerKey) {
        return createRoute(channelId, route, ownerKey, false);
    }

    private String createRoute(String channelId, ChannelReplyRoute route, String ownerKey,
                               boolean proactiveOnly) {
        cleanupExpired();
        if (routes.size() >= maxRoutes) {
            routes.entrySet().stream()
                    .min(Comparator.comparingLong(entry -> entry.getValue().createdAt))
                    .ifPresent(entry -> removeRoute(entry.getKey(), entry.getValue()));
        }
        byte[] bytes = new byte[18];
        random.nextBytes(bytes);
        String target = PREFIX + channelId + ":r_"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long now = System.currentTimeMillis();
        long routeExpiry = route.getExpiresAt() > 0 ? route.getExpiresAt() : now + ttlMs;
        routes.put(target, new RouteEntry(channelId, route, now,
                Math.min(routeExpiry, now + ttlMs), ownerKey, proactiveOnly));
        return target;
    }

    @Override
    public ChannelTurnContext restoreChannelTurn(ChannelDeliveryContext context,
                                                 String senderGroupId) {
        if (context == null) return null;
        ChannelConfig config = configs.get(context.getChannelId());
        String contextOwner = trim(context.getOwnerKey());
        ChannelBinding binding = config == null ? null : config.getBinding();
        boolean authorized = senderGroupId != null && (contextOwner.isEmpty()
                ? senderGroupId.equals(bindingOwnerKey(binding))
                : senderGroupId.equals(contextOwner)
                    && (bindingAllowsOwner(binding, contextOwner)
                        || (binding != null && binding.isCreateConversationReplica()
                            && ChannelBinding.TYPE_MAIN.equals(binding.getType())
                            && StarweaveSessionApiBridge.ownsChannelReplica(
                                    contextOwner, binding.getGroupId(), context.getChannelId(),
                                    context.getChatType(), context.getConversationAddress()))));
        if (config == null || !config.isEnabled()
                || !authorized) {
            return null;
        }
        String chatType = trim(context.getChatType());
        if (!("group".equals(chatType) || "single".equals(chatType))) return null;
        String address = trim(context.getConversationAddress());
        if (address.isEmpty()) return null;
        ChannelReplyRoute restoredRoute = new ChannelReplyRoute(null, null,
                "group".equals(chatType) ? context.getSenderId() : address,
                "group".equals(chatType) ? address : "", chatType, System.currentTimeMillis() + ttlMs);
        if (!config.isConversationAllowed(restoredRoute)) return null;
        if (binding.usesConversationMapping()) {
            com.mola.cmd.proxy.app.acp.channel.model.ChannelConversationMapping mapping =
                    binding.findConversationMapping(chatType, address);
            if (mapping == null || !senderGroupId.equals("team:" + trim(binding.getTeamId())
                    + ":" + trim(mapping.getTeamMemberId()))) return null;
        }
        String replyTarget = createRoute(context.getChannelId(), restoredRoute,
                senderGroupId, true);
        return ChannelTurnContext.owned(context.getChannelId(), replyTarget, chatType,
                address, context.getSenderId(), context.getSenderDisplayName(), senderGroupId);
    }

    public void discard(String target) {
        RouteEntry entry = routes.remove(target);
        if (entry != null) {
            updateProgress(entry, ChannelTurnProgress.FAILED);
            synchronized (entry) {
                entry.cancelStreamNotice();
            }
        }
    }

    @Override
    public void release(String target) {
        discard(target);
    }

    public void setWeComProgressEnabled(boolean enabled) {
        if (progressEnabled == enabled) return;
        progressEnabled = enabled;
        for (RouteEntry entry : routes.values()) {
            synchronized (entry) {
                if (!enabled && entry.progressOpened && !entry.progressFinished) {
                    entry.hideProgress = true;
                }
                scheduleProgress(entry);
            }
        }
    }

    @Override
    public void updateChannelProgress(String target, ChannelTurnProgress progress) {
        RouteEntry entry = routes.get(target);
        if (entry != null) updateProgress(entry, progress);
    }

    private void updateProgress(RouteEntry entry, ChannelTurnProgress progress) {
        synchronized (entry) {
            if (entry.progress != null && (entry.progress.isTerminal()
                    || entry.progress.ordinal() > progress.ordinal())) return;
            if (entry.progress == null && progress.isTerminal()
                    && progress != ChannelTurnProgress.CANCELLED) return;
            entry.progress = progress;
            if (progress.isTerminal() && !progressEnabled && !entry.progressOpened) {
                entry.progressFinished = true;
            }
            scheduleProgress(entry);
        }
    }

    // The caller holds the entry monitor. Lifecycle events enqueue work without waiting for WeCom.
    private void scheduleProgress(RouteEntry entry) {
        if (entry.progress == null || entry.progressFinished || entry.preciseConsumed || entry.preciseInFlight
                || entry.progressScheduled || trim(entry.route.getRequestId()).isEmpty()) return;
        if (entry.progressOpened && progressEnabled && !entry.hideProgress
                && !entry.progress.isTerminal() && !entry.streamNoticeDue()) return;
        ChannelAdapter adapter = adapters.get(entry.channelId);
        if (!(adapter instanceof ChannelAdapter.TurnProgress)) return;
        if (progressEnabled && !entry.progress.isTerminal() && entry.streamId == null) {
            entry.streamId = WeComProtocol.requestId("stream");
            entry.progressAdapter = (ChannelAdapter.TurnProgress) adapter;
        }
        if (entry.streamId == null || adapter != entry.progressAdapter
                || (!progressEnabled && !entry.progressOpened)) return;
        entry.progressScheduled = true;
        try {
            progressSender.execute(() -> sendProgress(entry));
        } catch (RejectedExecutionException e) {
            entry.progressScheduled = false;
            if (!progressSender.isShutdown()) {
                logger.warn("WeCom progress queue is full, channelId={}", entry.channelId);
            }
        }
    }

    private void sendProgress(RouteEntry entry) {
        entry.sendLock.lock();
        try {
            while (true) {
                String content;
                boolean finish;
                synchronized (entry) {
                    boolean hidden = entry.hideProgress || !progressEnabled;
                    boolean closeForDuration = !hidden && !entry.progress.isTerminal() && entry.streamNoticeDue();
                    finish = hidden || entry.progress.isTerminal() || closeForDuration;
                    if (entry.progressFinished || entry.progressAdapter != adapters.get(entry.channelId)
                            || (finish ? !entry.progressOpened : entry.progressOpened)) {
                        entry.progressScheduled = false;
                        return;
                    }
                    if (finish) {
                        entry.progressFinished = true;
                        entry.cancelStreamNotice();
                        entry.useMarkdownReply = closeForDuration;
                        content = entry.progress == ChannelTurnProgress.CANCELLED ? "" : entry.streamReplyContent;
                        if (closeForDuration) content = continuingContent(content);
                    } else {
                        entry.progressOpened = true;
                        scheduleStreamNotice(entry);
                        content = THINKING_PLACEHOLDER;
                    }
                }
                ChannelSendResult result = sendStreamFrame(entry, content, finish);
                if (!result.isSuccess()) {
                    if (isExpiredStream(result)) markStreamExpired(entry);
                    logger.warn("WeCom stream send failed, channelId={}, finish={}, reason={}",
                            entry.channelId, finish, result.getError());
                }
            }
        } finally {
            entry.sendLock.unlock();
        }
    }

    // Called once per stream with the entry monitor held, just before the first frame.
    private void scheduleStreamNotice(RouteEntry entry) {
        entry.streamNoticeAtNanos = System.nanoTime() + streamNoticeDelayNanos;
        try {
            entry.streamNoticeTask = streamNotices.schedule(() -> {
                synchronized (entry) {
                    scheduleProgress(entry);
                }
            }, streamNoticeDelayNanos, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            if (!streamNotices.isShutdown()) throw e;
        }
    }

    private static String continuingContent(String content) {
        if (content.isEmpty()) return CONTINUING_NOTICE;
        String combined = content + "\n\n" + CONTINUING_NOTICE;
        return combined.getBytes(StandardCharsets.UTF_8).length <= MAX_STREAM_CONTENT_BYTES ? combined : content;
    }

    private ChannelSendResult sendStreamFrame(RouteEntry entry, String content, boolean finish) {
        try {
            return entry.progressAdapter.sendProgress(entry.route, entry.streamId, content, finish);
        } catch (RuntimeException e) {
            logger.warn("WeCom stream send failed, channelId={}, finish={}", entry.channelId, finish, e);
            return ChannelSendResult.failure(safeError(e.getMessage()));
        }
    }

    @Override
    public boolean supports(String target) {
        return target != null && target.startsWith(PREFIX);
    }

    @Override
    public String deliver(TalkToRequest request, String senderName, String senderGroupId) {
        return deliver(request, senderGroupId, false);
    }

    String deliverSystem(TalkToRequest request) {
        return deliver(request, null, true);
    }

    private String deliver(TalkToRequest request, String senderGroupId, boolean system) {
        String target = request.getTarget();
        RouteEntry entry = routes.get(target);
        if (entry == null) {
            return deliverProactive(request, senderGroupId);
        }
        if (entry.expiresAt <= System.currentTimeMillis()) {
            removeRoute(target, entry);
            return failure("回复路由已过期。");
        }
        if (!system && entry.ownerKey != null && !entry.ownerKey.equals(senderGroupId)) {
            return failure("当前 ACP 无权使用该回复路由。");
        }
        entry.sendLock.lock();
        try {
            if (routes.get(target) != entry) return failure("回复上下文已结束。");
            if (entry.expiresAt <= System.currentTimeMillis()) {
                removeRoute(target, entry);
                return failure("回复路由已过期。");
            }
            ChannelAdapter adapter = adapters.get(entry.channelId);
            if (adapter == null) return failure("信道当前不可用。");
            // Complete a due close before routing a reply, even when the progress worker is queued.
            boolean noticeDue;
            synchronized (entry) {
                noticeDue = !entry.progressFinished && entry.streamNoticeDue();
            }
            if (noticeDue) sendProgress(entry);
            boolean precise;
            boolean stream;
            boolean markdownReply;
            synchronized (entry) {
                if (entry.progress == ChannelTurnProgress.CANCELLED) {
                    return failure("回复轮次已取消。");
                }
                stream = !system && entry.streamId != null && adapter == entry.progressAdapter
                        && progressEnabled && !entry.hideProgress && !entry.progressFinished
                        && !entry.progress.isTerminal();
                if (stream && !entry.progressOpened) {
                    entry.progressOpened = true;
                    scheduleStreamNotice(entry);
                }
                markdownReply = entry.useMarkdownReply;
                precise = !entry.preciseConsumed && entry.streamId == null;
                if (precise) entry.preciseInFlight = true;
            }
            if (markdownReply) return deliverMarkdownReply(entry, adapter, request.getContent());
            if (stream) return deliverStreamReply(entry, request.getContent());
            if (precise) {
                try {
                    return deliverFirstReply(entry, adapter, request.getContent());
                } finally {
                    synchronized (entry) {
                        entry.preciseInFlight = false;
                        scheduleProgress(entry);
                    }
                }
            }
            return deliverFollowUp(entry, adapter, request.getContent());
        } finally {
            entry.sendLock.unlock();
        }
    }

    private String deliverStreamReply(RouteEntry entry, String content) {
        String combined = entry.streamReplyContent.isEmpty()
                ? content : entry.streamReplyContent + "\n\n" + content;
        if (combined.getBytes(StandardCharsets.UTF_8).length > MAX_STREAM_CONTENT_BYTES) {
            return failure("企微气泡累计正文超过 20 KiB，请缩短本次回复。");
        }
        ChannelSendResult result = sendStreamFrame(entry, combined, false);
        if (result.isSuccess() || "ack timeout".equals(result.getError())) {
            entry.streamReplyContent = combined;
        }
        if (result.isSuccess()) {
            return "[talkTo 结果]\n已发送到当前会话。";
        }
        if (isExpiredStream(result)) {
            markStreamExpired(entry);
            return deliverMarkdownReply(entry, adapters.get(entry.channelId), content);
        }
        return failure("信道流式回复失败：" + safeError(result.getError()));
    }

    private static boolean isExpiredStream(ChannelSendResult result) {
        return safeError(result.getError()).startsWith("errcode=846608,");
    }

    private static void markStreamExpired(RouteEntry entry) {
        synchronized (entry) {
            entry.progressFinished = true;
            entry.useMarkdownReply = true;
            entry.cancelStreamNotice();
        }
    }

    private String deliverMarkdownReply(RouteEntry entry, ChannelAdapter adapter, String content) {
        if (adapter == null || adapter != entry.progressAdapter) return failure("信道当前不可用。");
        try {
            ChannelSendResult result = entry.progressAdapter.sendMarkdownReply(entry.route, content);
            if (result.isSuccess()) return "[talkTo 结果]\n已发送到当前会话。";
            return failure("信道回复失败：" + safeError(result.getError()));
        } catch (RuntimeException e) {
            return failure("信道回复失败：" + safeError(e.getMessage()));
        }
    }

    private String deliverFirstReply(RouteEntry entry, ChannelAdapter adapter, String content) {
        ChannelSendResult precise;
        try {
            precise = adapter.send(entry.route, content);
        } catch (RuntimeException e) {
            entry.preciseConsumed = true;
            return deliverFollowUp(entry, adapter, content);
        }
        if (precise != null && precise.wasAttempted()) entry.preciseConsumed = true;
        if (precise != null && precise.isSuccess()) {
            return "[talkTo 结果]\n已通过精准回复发送到当前会话。";
        }
        ChannelSendResult fallback = sendProactive(adapter, conversationAddress(entry.route), content);
        if (fallback != null && fallback.isSuccess()) {
            return "[talkTo 结果]\n精准回复不可用，已发送到当前会话。";
        }
        String error = fallback == null ? null : fallback.getError();
        if (error == null && precise != null) error = precise.getError();
        return failure("信道发送失败：" + safeError(error));
    }

    private String deliverFollowUp(RouteEntry entry, ChannelAdapter adapter, String content) {
        ChannelSendResult result = sendProactive(
                adapter, conversationAddress(entry.route), content);
        if (result != null && result.isSuccess()) {
            return "[talkTo 结果]\n已发送到当前会话。";
        }
        return failure("信道发送失败："
                + safeError(result == null ? null : result.getError()));
    }

    private ChannelSendResult sendProactive(ChannelAdapter adapter, String address,
                                             String content) {
        if (trim(address).isEmpty()) return ChannelSendResult.notAttempted("reply address missing");
        try {
            return adapter.sendProactive(address, content);
        } catch (RuntimeException e) {
            return ChannelSendResult.failure(safeError(e.getMessage()));
        }
    }

    private static String conversationAddress(ChannelReplyRoute route) {
        return "group".equals(route.getChatType())
                ? trim(route.getChatId()) : trim(route.getUserId());
    }

    private String deliverProactive(TalkToRequest request, String senderGroupId) {
        String targetId = stableTargetId(request.getTarget());
        if (targetId == null) return failure("回复路由不存在、已过期或已消费。");
        ProactiveTarget resolved = findProactiveTarget(targetId);
        if (resolved == null) return failure("主动推送目标不存在或未启用。");
        ChannelConfig config = resolved.config;
        if (!allowsProactiveSender(config.getBinding(), senderGroupId)) {
            return failure("当前 ACP 不是该信道绑定的 client。");
        }
        String chatId = trim(resolved.target.getChatId());
        if (chatId.isEmpty()) return failure("主动推送目标未配置企微会话。");
        ChannelAdapter adapter = adapters.get(config.getId());
        if (adapter == null) return failure("信道当前不可用。");
        ChannelSendResult result;
        try {
            result = adapter.sendProactive(chatId, request.getContent());
        } catch (RuntimeException e) {
            return failure("信道发送异常：" + safeError(e.getMessage()));
        }
        if (result != null && result.isSuccess()) {
            return "[talkTo 结果]\n已通过外部信道主动发送消息。";
        }
        return failure("信道发送失败：" + safeError(result == null ? null : result.getError()));
    }

    @Override
    public List<ExternalTalkToContact> contactsForGroup(String groupId) {
        if (groupId == null) return Collections.emptyList();
        List<ExternalTalkToContact> result = new ArrayList<>();
        for (ChannelConfig config : configs.values()) {
            if (!config.isEnabled()
                    || !allowsProactiveSender(config.getBinding(), groupId)) continue;
            for (ChannelOutboundTarget target : config.effectiveOutboundTargets()) {
                if (!usable(target)) continue;
                result.add(new ExternalTalkToContact(PREFIX + trim(target.getId()),
                        proactiveDisplayName(config, target), trim(target.getDescription())));
            }
        }
        result.sort(Comparator.comparing(ExternalTalkToContact::getTarget));
        return Collections.unmodifiableList(result);
    }

    @Override
    public boolean hasEnabledChannelForGroup(String groupId) {
        if (groupId == null) return false;
        for (ChannelConfig config : configs.values()) {
            if (config != null && config.isEnabled()
                    && allowsProactiveSender(config.getBinding(), groupId)) {
                return true;
            }
        }
        return false;
    }

    public void clear() {
        routes.clear();
        streamNotices.shutdownNow();
        progressSender.shutdownNow();
    }
    int routeCount() { cleanupExpired(); return routes.size(); }

    private void cleanupExpired() {
        long now = System.currentTimeMillis();
        routes.forEach((target, entry) -> {
            if (entry.expiresAt <= now) removeRoute(target, entry);
        });
    }

    private void removeRoute(String target, RouteEntry entry) {
        if (routes.remove(target, entry)) {
            synchronized (entry) {
                entry.cancelStreamNotice();
            }
        }
    }

    private static String failure(String message) {
        return "[talkTo 结果]\n发送失败：" + message;
    }

    private static String safeError(String error) {
        return error == null || error.trim().isEmpty() ? "unknown error" : error;
    }

    private ProactiveTarget findProactiveTarget(String targetId) {
        for (ChannelConfig config : configs.values()) {
            if (config == null || !config.isEnabled()) continue;
            for (ChannelOutboundTarget target : config.effectiveOutboundTargets()) {
                if (usable(target) && targetId.equals(trim(target.getId()))) {
                    return new ProactiveTarget(config, target);
                }
            }
        }
        return null;
    }

    private static boolean usable(ChannelOutboundTarget target) {
        return target != null && !trim(target.getId()).isEmpty()
                && !trim(target.getChatId()).isEmpty()
                && !trim(target.getDescription()).isEmpty();
    }

    private static String proactiveDisplayName(ChannelConfig config,
                                               ChannelOutboundTarget target) {
        String id = trim(target.getId());
        String address = trim(target.getChatId());
        ChannelChatTarget known = null;
        if (config != null && config.getKnownChatTargets() != null) {
            for (ChannelChatTarget candidate : config.getKnownChatTargets()) {
                if (candidate != null && address.equals(trim(candidate.getId()))) {
                    known = candidate;
                    break;
                }
            }
        }
        if (known != null && "group".equals(trim(known.getChatType()))) {
            return id + "【群聊】【群 ID：" + oneLine(address) + "】";
        }
        if (known != null && "single".equals(trim(known.getChatType()))) {
            return id + "【单聊】【用户 ID：" + oneLine(address) + "】";
        }
        return id + "【企微会话】【会话 ID：" + oneLine(address) + "】";
    }

    private static String oneLine(String value) {
        return trim(value).replace('\n', ' ').replace('\r', ' ');
    }

    private static String stableTargetId(String target) {
        if (target == null || !target.startsWith(PREFIX)) return null;
        String targetId = target.substring(PREFIX.length());
        return targetId.isEmpty() || targetId.contains(":") ? null : targetId;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String bindingOwnerKey(ChannelBinding binding) {
        if (binding == null) return "";
        if (ChannelBinding.TYPE_TEAM_MEMBER.equals(binding.getType())) {
            String teamId = trim(binding.getTeamId());
            String memberId = trim(binding.getTeamMemberId());
            return teamId.isEmpty() || memberId.isEmpty()
                    ? "" : "team:" + teamId + ":" + memberId;
        }
        return trim(binding.getGroupId());
    }

    private static boolean allowsProactiveSender(ChannelBinding binding, String groupId) {
        return groupId != null && binding != null
                && (bindingAllowsOwner(binding, groupId)
                    || (ChannelBinding.TYPE_MAIN.equals(binding.getType())
                        && StarweaveSessionApiBridge.isReplicaOf(groupId, binding.getGroupId())));
    }

    private static boolean bindingAllowsOwner(ChannelBinding binding, String ownerKey) {
        if (binding == null) return false;
        if (!ChannelBinding.TYPE_TEAM_MEMBER.equals(binding.getType())
                || ChannelBinding.MEMBER_SELECTION_FIXED.equals(
                        binding.effectiveTeamMemberSelection())) {
            return ownerKey.equals(bindingOwnerKey(binding));
        }
        String teamId = trim(binding.getTeamId());
        if (binding.usesConversationMapping()) {
            for (com.mola.cmd.proxy.app.acp.channel.model.ChannelConversationMapping mapping
                    : binding.getConversationMappings()) {
                if (mapping != null && ownerKey.equals("team:" + teamId + ":"
                        + trim(mapping.getTeamMemberId()))) return true;
            }
            return false;
        }
        return !teamId.isEmpty() && ownerKey.startsWith("team:" + teamId + ":")
                && ownerKey.length() > ("team:" + teamId + ":").length();
    }

    private static final class RouteEntry {
        private final String channelId;
        private final ChannelReplyRoute route;
        private final long createdAt;
        private final long expiresAt;
        private final String ownerKey;
        private final ReentrantLock sendLock = new ReentrantLock(true);
        private volatile boolean preciseConsumed;
        private boolean preciseInFlight;
        private ChannelTurnProgress progress;
        private String streamReplyContent = "";
        private boolean progressScheduled;
        private boolean progressOpened;
        private boolean progressFinished;
        private boolean hideProgress;
        private boolean useMarkdownReply;
        private String streamId;
        private ChannelAdapter.TurnProgress progressAdapter;
        private long streamNoticeAtNanos;
        private ScheduledFuture<?> streamNoticeTask;

        private boolean streamNoticeDue() {
            return streamNoticeTask != null && System.nanoTime() - streamNoticeAtNanos >= 0;
        }

        private void cancelStreamNotice() {
            if (streamNoticeTask != null) {
                streamNoticeTask.cancel(false);
                streamNoticeTask = null;
            }
        }

        private RouteEntry(String channelId, ChannelReplyRoute route,
                           long createdAt, long expiresAt, String ownerKey,
                           boolean preciseConsumed) {
            this.channelId = channelId;
            this.route = route;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
            this.ownerKey = ownerKey;
            this.preciseConsumed = preciseConsumed;
        }
    }

    private static final class ProactiveTarget {
        private final ChannelConfig config;
        private final ChannelOutboundTarget target;

        private ProactiveTarget(ChannelConfig config, ChannelOutboundTarget target) {
            this.config = config;
            this.target = target;
        }
    }
}
