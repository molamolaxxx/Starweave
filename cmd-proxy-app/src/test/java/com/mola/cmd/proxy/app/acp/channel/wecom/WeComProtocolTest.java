package com.mola.cmd.proxy.app.acp.channel.wecom;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.*;

public class WeComProtocolTest {

    @Test
    public void discoveredTargetUsesPersonalNameAndOptionalGroupName() {
        JsonObject body = JsonParser.parseString(
                "{\"chatname\":\"研发群\"}").getAsJsonObject();

        assertEquals("张三", WeComChannelAdapter.discoveredDisplayName(
                body, "single", "张三", "user-1", "你好"));
        assertEquals("研发群", WeComChannelAdapter.discoveredDisplayName(
                body, "group", "张三", "user-1", "你好"));
        assertEquals("未提供群名", WeComChannelAdapter.discoveredDisplayName(
                new JsonObject(), "group", "张三", "user-1", "帮我看一下发布状态"));
        assertEquals("user-1", WeComChannelAdapter.discoveredDisplayName(
                new JsonObject(), "single", "", "user-1", "你好"));
        assertEquals("未提供群名", WeComChannelAdapter.discoveredDisplayName(
                new JsonObject(), "group", "张三", "user-1", ""));
    }

    @Test
    public void messagePreviewIsNormalizedAndShortened() {
        JsonObject body = JsonParser.parseString("{\"msgtype\":\"text\","
                + "\"text\":{\"content\":\"  第一行\\n第二行  12345678901234567890  \"}}")
                .getAsJsonObject();

        assertEquals("第一行 第二行 1234567890123456…",
                WeComChannelAdapter.shortMessagePreview(body));
    }

    @Test
    public void subscribeUsesOfficialBotIdAndSecretFields() {
        JsonObject frame = JsonParser.parseString(
                WeComProtocol.subscribe("req-1", "bot", "secret-value"))
                .getAsJsonObject();

        assertEquals("aibot_subscribe", frame.get("cmd").getAsString());
        assertEquals("req-1", frame.getAsJsonObject("headers").get("req_id").getAsString());
        assertEquals("bot", frame.getAsJsonObject("body").get("bot_id").getAsString());
        assertEquals("secret-value", frame.getAsJsonObject("body").get("secret").getAsString());
    }

    @Test
    public void finalReplyIsFinishedStreamAndProactiveMessageIsMarkdown() {
        JsonObject reply = JsonParser.parseString(
                WeComProtocol.respondMarkdown("incoming-req", "stream-1", "done"))
                .getAsJsonObject();
        JsonObject proactive = JsonParser.parseString(
                WeComProtocol.sendMarkdown("send-1", "chat-1", "notice"))
                .getAsJsonObject();

        assertEquals("aibot_respond_msg", reply.get("cmd").getAsString());
        assertTrue(reply.getAsJsonObject("body").getAsJsonObject("stream")
                .get("finish").getAsBoolean());
        assertEquals("aibot_send_msg", proactive.get("cmd").getAsString());
        assertEquals("chat-1", proactive.getAsJsonObject("body").get("chatid").getAsString());
        assertEquals("markdown", proactive.getAsJsonObject("body").get("msgtype").getAsString());
    }

    @Test
    public void ordinaryMarkdownReplyUsesIncomingRequestWithoutCreatingAStream() {
        JsonObject reply = JsonParser.parseString(WeComProtocol.respondMarkdown("incoming-req", "done"))
                .getAsJsonObject();
        JsonObject body = reply.getAsJsonObject("body");
        assertEquals("aibot_respond_msg", reply.get("cmd").getAsString());
        assertEquals("incoming-req", reply.getAsJsonObject("headers").get("req_id").getAsString());
        assertEquals("markdown", body.get("msgtype").getAsString());
        assertEquals("done", body.getAsJsonObject("markdown").get("content").getAsString());
        assertFalse(body.has("stream"));
        assertFalse(body.has("chatid"));
    }

    @Test
    public void cancellingProgressFinishesTheOriginalStreamWithEmptyContent() {
        WeComFrame running = WeComProtocol.parse(
                WeComProtocol.respondStream("req-a", "stream-a", "正在处理", false));
        WeComFrame cancelled = WeComProtocol.parse(
                WeComProtocol.respondStream("req-a", "stream-a", "", true));
        assertEquals(running.getRequestId(), cancelled.getRequestId());
        JsonObject activeStream = running.getBody().getAsJsonObject("stream");
        JsonObject cancelledStream = cancelled.getBody().getAsJsonObject("stream");
        assertEquals(activeStream.get("id"), cancelledStream.get("id"));
        assertFalse(activeStream.get("finish").getAsBoolean());
        assertTrue(cancelledStream.get("finish").getAsBoolean());
        assertEquals("", cancelledStream.get("content").getAsString());
    }

    @Test
    public void callbackParserKeepsRequestIdAndTextBody() {
        WeComFrame frame = WeComProtocol.parse("{\"cmd\":\"aibot_msg_callback\","
                + "\"headers\":{\"req_id\":\"callback-1\"},"
                + "\"body\":{\"msgid\":\"msg-1\",\"msgtype\":\"text\","
                + "\"text\":{\"content\":\"hello\"}}}");

        assertEquals("aibot_msg_callback", frame.getCmd());
        assertEquals("callback-1", frame.getRequestId());
        assertEquals("hello", frame.getBody().getAsJsonObject("text")
                .get("content").getAsString());
    }
}
