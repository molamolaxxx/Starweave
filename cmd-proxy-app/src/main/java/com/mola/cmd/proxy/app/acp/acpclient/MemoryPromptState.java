package com.mola.cmd.proxy.app.acp.acpclient;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Owned by one ACP client, never shared by a workspace-level manager. */
public final class MemoryPromptState {
    public enum Mode { NEW, RESTORE, COMPACT, INCREMENTAL }

    private static final Pattern ACK = Pattern.compile("^(?:好的?|谢谢|收到|知道了|明白了|嗯+|ok)[！!。 ]*$", Pattern.CASE_INSENSITIVE);
    // Treat a short message as a reference only when no new subject remains.
    private static final Pattern REFERENCE_WORD = Pattern.compile(
            "继续|接着|展开|按这个|再看看|这几|这四|上面|详细说|开始改造|改完了|现在呢|还是不行|已经重启|"
            + "修复|处理|解决|测试|优化|修改|怎么解决|怎么办|为什么|效果如何|哪\\d*条|优先|投入产出比|方案|补充说明|输出|复述|"
            + "然后|应该|什么|如何|问题|这个|那个|现在|一下|帮我|你|再|先|最|请|做|改|吧|呢|的|高|[，、?？。！! ]");
    private static final Pattern DEPLOY = Pattern.compile("^(?:请|现在|开始|执行|帮我|重新|直接|继续|再)*(?:部署|发版|发布新版)(?:一下|好了|吧|[。！! ])*$");
    private final Map<String, String> versions = new HashMap<>();
    private String topic = "";
    private String session;
    private String reference;
    private boolean suppressCurrent;
    private Mode mode = Mode.NEW; // One-shot callers (including subagents) create fresh state.
    private String inherited = "";

    public void setSource(String reference, boolean contextIntact) {
        this.reference = reference;
        this.suppressCurrent = contextIntact;
    }

    public String reference() { return reference; }
    public boolean suppressCurrent() { return suppressCurrent; }
    public Mode mode() { return mode; }
    public String inherited() { return inherited; }

    public String query(String sessionId, String input, boolean reset) {
        return query(sessionId, input, reset ? Mode.NEW : Mode.INCREMENTAL);
    }

    public String query(String sessionId, String input, Mode requested) {
        boolean changed = !Objects.equals(sessionId, session);
        if (changed) {
            session = sessionId;
            topic = "";
            reference = null;
            suppressCurrent = false;
        }
        mode = requested == Mode.NEW && !changed ? Mode.RESTORE : requested;
        if (changed || mode != Mode.INCREMENTAL) versions.clear();
        String text = input == null ? "" : input.trim();
        if (text.length() > 4000) text = text.substring(0, 4000);
        inherited = "";
        if (text.isEmpty() || ACK.matcher(text).matches()) return "";
        if (text.length() <= 48 && DEPLOY.matcher(text).matches()) {
            // Only boost overlapping candidates from the previous task, never search it again.
            inherited = topic;
            topic = "部署";
            return topic;
        }
        if (text.length() <= 48 && REFERENCE_WORD.matcher(text).replaceAll("").isEmpty()) {
            inherited = topic;
            return topic.isEmpty() ? text : topic;
        }
        topic = text;
        return text;
    }

    public boolean seen(String id, String version) { return version.equals(versions.get(id)); }
    public void mark(String id, String version) { versions.put(id, version); }
}
