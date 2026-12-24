package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;
import com.mola.cmd.proxy.app.acp.acpclient.agent.AgentProvider.PermissionPolicy;
import com.mola.starweave.agent.transport.AcpTransport;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.mola.cmd.proxy.app.acp.acpclient.codex.Json.*;

/**
 * Private ACP boundary inside the JVM. The child only sees Codex app-server RPC.
 * Session and turn state is serialized on one worker. The independent CLI reader
 * resolves RPC responses even while the worker is waiting for thread/start.
 */
public final class CodexAppServerTransport implements AcpTransport {
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "codex-session");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CodexRpc rpc;
    private final PermissionPolicy policy;
    private final JsonObject config;
    private final Replies replies = new Replies();
    private CodexModels models;
    private String thread = "", turn = "", model = "", effort = "";
    private JsonElement promptId;
    private CodexEvents events;
    private boolean initialized;
    private boolean needsLogin;
    private JsonObject turnError;
    private final OutputStream requests = new ByteArrayOutputStream() {
        @Override public synchronized void flush() throws IOException {
            if (closed.get()) throw new EOFException("Codex runtime closed");
            if (size() == 0) return;
            String data = toString("UTF-8");
            reset();
            for (String line : data.split("\n")) {
                if (!line.trim().isEmpty()) {
                    JsonObject msg = JsonParser.parseString(line).getAsJsonObject();
                    dispatch(() -> request(msg));
                }
            }
        }
        @Override public void close() { dispatch(CodexAppServerTransport.this::close); }
    };

    public CodexAppServerTransport(ProcessBuilder builder, PermissionPolicy policy) throws IOException {
        this(builder,policy,null);
    }

    public CodexAppServerTransport(ProcessBuilder builder, PermissionPolicy policy, String credential) throws IOException {
        this.policy = policy;
        String settings = builder.environment().remove("CODEX_CONFIG");
        config = settings == null || settings.trim().isEmpty() ? obj() : JsonParser.parseString(settings).getAsJsonObject();
        rpc = new CodexRpc(builder, this::receive, credential);
    }

    private void dispatch(Runnable task) {
        if (closed.get()) return;
        try { worker.execute(task); }
        catch (RejectedExecutionException e) { if (!closed.get()) throw e; }
    }

    private void receive(JsonObject msg) {
        if (msg.has("id")) {
            // A reverse request may arrive before the RPC that triggered it returns.
            try { rpc.write(approval(msg,policy)); }
            catch (IOException e) { dispatch(this::close); }
        } else {
            dispatch(() -> {
                try { notification(msg); }
                catch (RuntimeException e) { failTurn(e.getMessage()); }
            });
        }
    }

    static JsonObject approval(JsonObject msg, PermissionPolicy policy) {
        boolean allow = policy != PermissionPolicy.REJECT;
        JsonObject result;
        switch (str(msg,"method")) {
            case "item/commandExecution/requestApproval":
            case "item/fileChange/requestApproval":
                result = obj("decision",!allow ? "decline" :
                        policy == PermissionPolicy.ALLOW_ALWAYS ? "acceptForSession" : "accept");
                break;
            case "item/permissions/requestApproval":
                result = obj("permissions",allow ? child(child(msg,"params"),"permissions") : obj(),
                        "scope",policy == PermissionPolicy.ALLOW_ALWAYS ? "session" : "turn");
                break;
            case "mcpServer/elicitation/request":
                result = mcpPermission(child(msg,"params"),policy);
                break;
            case "item/tool/requestUserInput": result = obj("answers",obj()); break;
            default: return obj("id",msg.get("id"),"error",obj("code",-32601,"message","Unsupported Codex request"));
        }
        return obj("id",msg.get("id"),"result",result);
    }

    // cmd-proxy negotiates permission decisions, not interactive form filling.
    private static JsonObject mcpPermission(JsonObject params, PermissionPolicy policy) {
        String mode = str(params,"mode");
        JsonObject schema = child(params,"requestedSchema");
        boolean emptyForm = ("form".equals(mode) || "openai/form".equals(mode) || "openaiForm".equals(mode))
                && params.has("requestedSchema") && (params.get("requestedSchema").isJsonNull()
                || ("object".equals(str(schema,"type")) && schema.has("properties")
                && schema.get("properties").isJsonObject() && child(schema,"properties").size() == 0));
        JsonObject meta = child(params,"_meta");
        String action = "cancel";
        JsonElement answerMeta = JsonNull.INSTANCE;
        if (emptyForm || "url".equals(mode)) {
            if (policy == PermissionPolicy.REJECT) {
                if (!"mcp_tool_call".equals(str(meta,"codex_approval_kind"))) action = "decline";
            } else {
                action = "accept";
                if (policy == PermissionPolicy.ALLOW_ALWAYS) {
                    for (String scope : new String[]{"session","always"}) {
                        if (scope.equals(str(meta,"persist")) || array(meta,"persist").contains(new JsonPrimitive(scope))) {
                            answerMeta = obj("persist",scope);
                            break;
                        }
                    }
                }
            }
        }
        return obj("action",action,"content",JsonNull.INSTANCE,"_meta",answerMeta);
    }

    private void request(JsonObject msg) {
        JsonElement id = msg.get("id");
        JsonObject p = child(msg,"params");
        String method = str(msg,"method");
        try {
            switch (method) {
                case "initialize":
                    if (!initialized) {
                        rpc.initialize();
                        initialized = true;
                    }
                    needsLogin = "未登录".equals(rpc.accountType());
                    models = needsLogin ? new CodexModels() : rpc.models();
                    JsonArray authMethods = new JsonArray();
                    if (needsLogin) authMethods.add(obj("id","chatgpt","name","ChatGPT"));
                    result(id,obj("protocolVersion",1,"authMethods",authMethods,"agentCapabilities",obj("loadSession",true,
                            "promptCapabilities",obj("image",true,"audio",true),
                            "mcpCapabilities",obj("http",true))));
                    break;
                case "authenticate":
                    if (!"chatgpt".equals(str(p,"methodId"))) throw new IOException("Unsupported Codex auth method");
                    if (needsLogin) {
                        rpc.login();
                        models = rpc.models();
                        needsLogin = false;
                    }
                    result(id,obj());
                    break;
                case "session/new":
                case "session/load":
                case "session/fork":
                    if (needsLogin) throw new IOException("Codex 需要登录");
                    open(id,p,method);
                    break;
                case "session/prompt":
                    prompt(id,p);
                    break;
                case "session/steer":
                    requireActive(p);
                    if (promptId == null) throw new IOException("No active turn");
                    result(id,rpc.call("turn/steer",obj("threadId",thread,"expectedTurnId",turn,
                            "input",CodexInputs.prompt(array(p,"prompt"),models,model))));
                    break;
                case "session/list":
                    result(id,rpc.call("thread/list",obj("cwd",p.get("cwd"),"cursor",p.get("cursor"),"limit",50)));
                    break;
                case "session/read":
                    result(id,rpc.call("thread/read",obj("threadId",p.get("sessionId"),"includeTurns",true)));
                    break;
                case "session/compact":
                    requireActive(p);
                    if (promptId != null) throw new IOException("Turn still active");
                    result(id,rpc.call("thread/compact/start",obj("threadId",thread)));
                    break;
                case "session/set_model":
                case "session/set_config_option":
                    requireActive(p);
                    if (promptId != null) throw new IOException("Turn still active");
                    boolean legacy = "session/set_model".equals(method);
                    configure(legacy ? "model" : str(p,"configId"), str(p,legacy ? "modelId" : "value"));
                    result(id,sessionInfo());
                    break;
                case "session/cancel":
                    if (promptId != null && thread.equals(str(p,"sessionId")))
                        rpc.call("turn/interrupt",obj("threadId",thread,"turnId",turn));
                    result(id,obj());
                    break;
                case "session/end":
                    rpc.call("thread/unsubscribe",obj("threadId",str(p,"sessionId")));
                    result(id,obj());
                    break;
                default: error(id,"Unsupported session method: " + method);
            }
        } catch (IOException | RuntimeException e) {
            if (id != null && id.equals(promptId)) clearTurn();
            if ("session/cancel".equals(method) && promptId != null) {
                failTurn("取消 Codex 请求失败: " + e.getMessage());
                close();
            } else if (id != null && e instanceof CodexRpc.RpcFailure) {
                replies.send(obj("id",id,"error",((CodexRpc.RpcFailure)e).error));
            } else error(id,e.getMessage());
        }
    }

    private void requireActive(JsonObject p) throws IOException {
        if (thread.isEmpty() || !thread.equals(str(p,"sessionId"))) throw new IOException("Invalid thread ID");
    }

    private void open(JsonElement id, JsonObject p, String method) throws IOException {
        boolean resume = "session/load".equals(method), fork = "session/fork".equals(method);
        if (promptId != null) throw new IOException("Codex turn still active");
        JsonObject overrides = config.deepCopy();
        // Without a top-level model, thread/resume can restore the last turn's
        // selection. Resolve CLI defaults in this workspace before reopening it.
        if ((resume || fork) && str(overrides,"model").isEmpty()) {
            JsonObject effective = child(rpc.call("config/read",
                    obj("cwd",p.get("cwd"),"includeLayers",false)),"config");
            String selected = str(effective,"model");
            if (selected.isEmpty()) selected = models.defaultModel();
            if (selected.isEmpty()) throw new IOException("无法确定 Codex 默认模型，请在智能体配置中指定模型");
            overrides.addProperty("model",selected);
            String defaultEffort = str(effective,"model_reasoning_effort");
            if (str(overrides,"model_reasoning_effort").isEmpty() && !defaultEffort.isEmpty())
                overrides.addProperty("model_reasoning_effort",defaultEffort);
        }
        JsonObject servers = CodexInputs.mcp(array(p,"mcpServers"));
        if (servers.size() > 0) overrides.add("mcp_servers",servers);
        JsonObject params = obj("cwd",p.get("cwd"),"config",overrides,"model",overrides.get("model"));
        if (policy == PermissionPolicy.ALLOW_ALWAYS) {
            params.addProperty("approvalPolicy","never");
            params.addProperty("sandbox","danger-full-access");
        } else {
            params.addProperty("approvalPolicy","on-request");
            params.addProperty("sandbox","workspace-write");
        }
        if (resume || fork) params.add("threadId",p.get("sessionId"));
        JsonObject response = rpc.call(resume ? "thread/resume" : fork ? "thread/fork" : "thread/start",params);
        String actual = str(child(response,"thread"),"id");
        if (actual.isEmpty() || (resume && !actual.equals(str(p,"sessionId"))))
            throw new IOException("Codex thread ID mismatch");
        thread = actual;
        model = str(overrides,"model");
        if (model.isEmpty()) model = str(response,"model");
        effort = str(overrides,"model_reasoning_effort");
        if (effort.isEmpty()) effort = str(response,"reasoningEffort");
        result(id,sessionInfo());
    }

    private void configure(String key, String value) throws IOException {
        if (value.isEmpty()) throw new IOException("Empty Codex config value");
        if ("model".equals(key)) {
            int bracket = value.endsWith("]") ? value.lastIndexOf('[') : -1;
            model = bracket > 0 ? value.substring(0,bracket) : value;
            effort = bracket > 0 ? value.substring(bracket+1,value.length()-1) : "";
        } else if ("reasoning_effort".equals(key)) {
            effort = value;
        } else if ("fast-mode".equals(key) && ("true".equals(value) || "false".equals(value))) {
            if ("true".equals(value)) config.addProperty("service_tier","fast");
            else config.add("service_tier",JsonNull.INSTANCE);
        } else throw new IOException("Unsupported Codex config option: " + key);
    }

    private JsonObject sessionInfo() {
        String selection = effort.isEmpty() ? model : model + "[" + effort + "]";
        JsonArray options = new JsonArray();
        options.add(obj("id","model","currentValue",selection));
        options.add(obj("id","reasoning_effort","currentValue",effort));
        options.add(obj("id","fast-mode","currentValue","fast".equals(str(config,"service_tier"))));
        return obj("sessionId",thread,"models",models.choices(selection),"configOptions",options);
    }

    private void prompt(JsonElement id, JsonObject p) throws IOException {
        requireActive(p);
        if (promptId != null) throw new IOException("Codex turn still active");
        JsonArray input = CodexInputs.prompt(array(p,"prompt"),models,model);
        JsonObject start = obj("threadId",thread,"input",input,"serviceTier",config.get("service_tier"));
        if (!model.isEmpty()) start.addProperty("model",model);
        if (!effort.isEmpty()) start.addProperty("effort",effort);
        promptId = id;
        events = new CodexEvents();
        turn = str(child(rpc.call("turn/start",start),"turn"),"id");
        if (turn.isEmpty()) throw new IOException("Codex turn ID missing");
    }

    private void notification(JsonObject msg) {
        String method = str(msg,"method");
        if ("internal/eof".equals(method)) {
            failTurn("Codex app-server 进程已退出");
            close();
            return;
        }
        JsonObject p = child(msg,"params");
        if (promptId == null || !thread.equals(str(p,"threadId"))) return;
        if (!str(p,"turnId").isEmpty() && !turn.equals(str(p,"turnId"))) return;
        if ("thread/closed".equals(method) || "thread/archived".equals(method)
                || ("thread/status/changed".equals(method) && "notLoaded".equals(str(child(p,"status"),"type")))) {
            failTurn("Codex 会话已关闭");
            close();
            return;
        }
        if ("error".equals(method)) {
            if (!"true".equals(str(p,"willRetry"))) turnError = child(p,"error");
            return;
        }
        if ("turn/completed".equals(method)) {
            JsonObject completed = child(p,"turn");
            if (!turn.equals(str(completed,"id"))) return;
            String status = str(completed,"status");
            if ("failed".equals(status)) {
                JsonObject details = child(completed,"error");
                if (details.size() == 0 && turnError != null) details = turnError;
                finishEvents("failed");
                replies.send(obj("id",promptId,"error",obj("code",-32000,"message",str(details,"message"),"data",details)));
                clearTurn();
            }
            else if (!"interrupted".equals(status) && !"completed".equals(status)) failTurn("Unexpected turn status: " + status);
            else {
                finishEvents("interrupted".equals(status) ? "cancelled" : "completed");
                result(promptId,obj("stopReason","interrupted".equals(status) ? "cancelled" : "end_turn"));
                clearTurn();
            }
            return;
        }
        publish(events.update(method,p));
    }

    private void finishEvents(String status) {
        if (events != null) events.finishTools(this::publish);
        if (events != null && events.compacting()) publish(obj("sessionUpdate","compaction_update","status",status));
    }

    private void publish(JsonObject update) {
        if (update != null) replies.send(obj("method","session/update","params",obj("sessionId",thread,"update",update)));
    }

    private void clearTurn() { turnError = null; turn = ""; promptId = null; events = null; }
    private void failTurn(String message) {
        finishEvents("failed");
        if (promptId != null) error(promptId,message);
        clearTurn();
    }
    private void error(JsonElement id, String message) {
        if (id != null) replies.send(obj("id",id,"error",obj("code",-32000,"message",message)));
    }
    private void result(JsonElement id, JsonObject value) {
        if (id != null) replies.send(obj("id",id,"result",value));
    }

    @Override public InputStream input() { return replies; }
    @Override public OutputStream output() { return requests; }
    @Override public InputStream errors() { return rpc.process.getErrorStream(); }
    @Override public boolean isAlive() { return rpc.process.isAlive(); }
    @Override public int exitValue() { return rpc.process.exitValue(); }
    @Override public boolean awaitExit(long timeout, TimeUnit unit) throws InterruptedException {
        return rpc.process.waitFor(timeout,unit);
    }
    @Override public void close() {
        if (!closed.compareAndSet(false,true)) return;
        replies.close();
        rpc.close();
        worker.shutdownNow();
    }

    // AcpClient changes reader threads between turns. PipedInputStream treats this as a dead reader.
    private static final class Replies extends InputStream {
        private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        private ByteArrayInputStream current;
        private boolean eof;

        void send(JsonObject msg) {
            msg.addProperty("jsonrpc","2.0");
            queue.add((msg.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        }
        @Override public int available() {
            return current != null && current.available() > 0 ? current.available() : queue.isEmpty() ? 0 : 1;
        }
        @Override public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b,0,1) == -1 ? -1 : b[0] & 255;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (eof) return -1;
            if (current == null || current.available() == 0) {
                try {
                    byte[] next = queue.take();
                    if (next.length == 0) { eof = true; return -1; }
                    current = new ByteArrayInputStream(next);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException();
                }
            }
            return current.read(b,off,len);
        }
        @Override public void close() { queue.offer(new byte[0]); }
    }
}
