package com.mola.cmd.proxy.app.acp.starweave;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.acpclient.context.ContextMessage;

import java.util.Locale;

/** User-facing preview of an accepted input, never of the assembled agent prompt. */
public final class StarweaveLatestInput {
    private static final String SCHEDULE_HEADER = "[定时任务触发] 任务: ";

    static String fromEvent(StarweaveSessionEvent event) {
        String type = event.getType();
        if (!"CHANNEL_MESSAGE_RECEIVED".equals(type) && !"USER_MESSAGE_ACCEPTED".equals(type)
                && !"SCHEDULE_EVENT".equals(type) && !"OBSERVATION_INPUT".equals(type)
                && !"TALK_TO_EVENT".equals(type)) return null;
        JSONObject payload = event.getPayload();
        switch (type) {
            case "CHANNEL_MESSAGE_RECEIVED":
                return message(payload);
            case "USER_MESSAGE_ACCEPTED":
                String source = payload.getString("source");
                if ("OBSERVATION".equals(source)) return observation(payload);
                return "STARWEAVE".equals(source) || "CHANNEL".equals(source) ? message(payload) : null;
            case "SCHEDULE_EVENT":
                return "SCHEDULE_EXECUTE".equals(payload.getString("eventType"))
                        ? schedule(payload.getString("detail")) : null;
            case "OBSERVATION_INPUT":
                return observation(payload);
            case "TALK_TO_EVENT":
                if (!"TALK_TO_RECEIVE".equals(payload.getString("eventType"))) return null;
                String content = clean(payload.getString("content"));
                return content == null ? null : withLabel("智能体通讯", content);
            default:
                return null;
        }
    }

    private static String observation(JSONObject payload) {
        String detail = clean(payload.getString("summary"));
        return withLabel("观测台", detail == null ? payload.getString("name") : detail);
    }

    public static String fromHistory(ContextMessage message) {
        if (message.getRole() == ContextMessage.Role.EVENT
                && "TALK_TO_RECEIVE".equals(message.getEventType())) {
            com.google.gson.JsonObject event = message.getEventData();
            if (event != null && event.has("cardType") && !event.get("cardType").isJsonNull()
                    && "CHANNEL_TALK_TO".equals(event.get("cardType").getAsString())
                    && event.has("content") && !event.get("content").isJsonNull()) {
                return clean(event.get("content").getAsString());
            }
        }
        if (message.getRole() != ContextMessage.Role.USER) return null;
        ContextMessage.UserOrigin origin = message.getUserOrigin();
        if (origin == ContextMessage.UserOrigin.SCHEDULE) return schedule(message.getContent());
        if (origin == ContextMessage.UserOrigin.CHANNEL) {
            String preview = legacyChannel(message.getContent());
            return fromMessage(preview, message.getAttachments());
        }
        if (!message.isVisibleUserMessage()) return null;
        return fromMessage(legacyUser(message.getContent()), message.getAttachments());
    }

    public static String fromMessage(String content, java.util.List<String> attachments) {
        String preview = clean(content);
        if ((preview == null || "请查看附件。".equals(preview)) && !attachments.isEmpty()) {
            return attachment(attachments.get(0), null);
        }
        return preview;
    }

    private static String legacyUser(String content) {
        if (content == null) return null;
        String text = content.trim();
        if (text.startsWith(SCHEDULE_HEADER)) return schedule(text);
        if (text.startsWith("━") && text.contains("[外部信道消息]")) return legacyChannel(text);
        if (text.startsWith("<observation-events>")) {
            for (String line : text.split("\\r?\\n")) {
                if (line.startsWith("通道：")) return withLabel("观测台", line.substring("通道：".length()));
            }
            return "观测台";
        }
        if (text.startsWith("[Starweave Task]") || text.startsWith("<acp-harness>")
                || text.startsWith("<channel-message>") || text.startsWith("[企微消息]")) return null;
        return clean(text);
    }

    private static String legacyChannel(String prompt) {
        if (prompt == null || !prompt.trim().startsWith("━") || !prompt.contains("[外部信道消息]")) return null;
        String marker = "\n当前消息:\n";
        int begin = prompt.indexOf(marker);
        if (begin < 0) return null;
        begin += marker.length();
        int end = prompt.indexOf("\n\n", begin);
        return end < 0 ? null : clean(prompt.substring(begin, end));
    }

    private static String schedule(String prompt) {
        if (prompt == null || !prompt.startsWith(SCHEDULE_HEADER)) return "定时任务";
        String title = prompt.substring(SCHEDULE_HEADER.length()).split("\\r?\\n", 2)[0];
        return withLabel("定时任务", title);
    }

    private static String withLabel(String label, String text) {
        String detail = clean(text);
        return detail == null ? label : clean(label + " · " + detail);
    }

    private static String message(JSONObject payload) {
        String text = clean(payload.getString("content"));
        JSONArray attachments = payload.getJSONArray("attachments");
        if (attachments != null && !attachments.isEmpty()
                && (text == null || "请查看附件。".equals(text))) {
            JSONObject first = attachments.getJSONObject(0);
            return attachment(first == null ? null : first.getString("fileName"), payload.getString("messageType"));
        }
        return text;
    }

    private static String attachment(String name, String type) {
        if ("image".equals(type) || (name != null && name.toLowerCase(Locale.ROOT)
                .matches(".*\\.(png|jpe?g|gif|webp|bmp|heic)$"))) return "图片";
        if (name == null) return "附件";
        String baseName = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        return withLabel("附件", baseName);
    }

    private static String clean(String text) {
        if (text == null) return null;
        String value = text.replaceAll("[\\p{Z}\\s\\p{Cc}]+", " ").trim();
        if (value.isEmpty()) return null;
        int count = value.codePointCount(0, value.length());
        return count <= 100 ? value : value.substring(0, value.offsetByCodePoints(0, 99)) + "…";
    }
}
