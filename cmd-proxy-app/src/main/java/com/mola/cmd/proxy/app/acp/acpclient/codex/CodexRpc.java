package com.mola.cmd.proxy.app.acp.acpclient.codex;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import static com.mola.cmd.proxy.app.acp.acpclient.codex.Json.*;

/** JSON lines over one CLI's stdio. Only the reader completes RPCs. Never wait inside a notification. */
public final class CodexRpc implements Closeable {
    private String apiKey;
    private final BlockingQueue<JsonObject> loginEvents = new LinkedBlockingQueue<>();
    static final class RpcFailure extends IOException {
        final JsonObject error;
        RpcFailure(JsonObject error) {
            super(str(error, "message"));
            this.error = error;
        }
    }
    final Process process;
    private final BufferedWriter writer;
    private final AtomicLong ids = new AtomicLong();
    private final Map<String,CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final Consumer<JsonObject> listener;
    private volatile boolean ended;

    public CodexRpc(ProcessBuilder builder, Consumer<JsonObject> listener, String credential) throws IOException {
        this.listener = listener;
        apiKey = credential == null || credential.trim().isEmpty() ? null : credential.trim();
        if (apiKey != null) {
            // An explicitly configured key must not overwrite a shared ChatGPT login.
            builder.environment().remove("OPENAI_API_KEY");
            builder.environment().remove("CODEX_API_KEY");
            builder.command(new ArrayList<>(builder.command()));
            builder.command().add("-c");
            builder.command().add("cli_auth_credentials_store=\"ephemeral\"");
        }
        process = builder.start();
        writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        Thread reader = new Thread(this::read, "codex-rpc-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void read() {
        IOException failure = new IOException("Codex app-server closed stdout");
        try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                JsonObject msg = JsonParser.parseString(line).getAsJsonObject();
                if (msg.has("method")) {
                    if ("account/login/completed".equals(str(msg,"method"))) {
                        loginEvents.offer(child(msg,"params"));
                    } else listener.accept(msg);
                    continue;
                }
                CompletableFuture<JsonObject> waiter = pending.remove(str(msg,"id"));
                if (waiter == null) continue;
                if (msg.has("error")) waiter.completeExceptionally(new RpcFailure(child(msg,"error")));
                else waiter.complete(child(msg,"result"));
            }
        } catch (Exception ex) {
            failure = new IOException("Codex app-server protocol error", ex);
        } finally {
            ended = true;
            loginEvents.offer(obj());
            for (CompletableFuture<JsonObject> f : pending.values()) f.completeExceptionally(failure);
            listener.accept(obj("method","internal/eof"));
        }
    }

    synchronized void write(JsonObject data) throws IOException {
        if (ended) throw new EOFException("Codex app-server disconnected");
        writer.write(data.toString());
        writer.newLine();
        writer.flush();
    }

    JsonObject call(String method, JsonObject params) throws IOException {
        long id = ids.incrementAndGet();
        CompletableFuture<JsonObject> answer = new CompletableFuture<>();
        pending.put(String.valueOf(id), answer);
        try {
            write(obj("id",id,"method",method,"params",params));
            return answer.get(60,TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException(method);
        } catch (TimeoutException e) {
            close();
            throw new IOException("Codex timed out: " + method,e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RpcFailure) throw (RpcFailure)e.getCause();
            throw new IOException(method + ": " + e.getCause().getMessage(),e.getCause());
        } finally {
            pending.remove(String.valueOf(id));
        }
    }

    public void initialize() throws IOException {
        call("initialize",obj("clientInfo",obj("name","cmd_proxy","title","cmd-proxy","version","1.0.0"),
                "capabilities",obj("experimentalApi",true)));
        write(obj("method","initialized","params",obj()));
        if (apiKey != null) {
            try {
                call("account/login/start",obj("type","apiKey","apiKey",apiKey));
            } finally {
                apiKey = null;
            }
        }
    }

    // Completion can arrive before login/start returns. Never wait on the RPC reader.
    void login() throws IOException {
        loginEvents.clear();
        JsonObject login = call("account/login/start",obj("type","chatgpt"));
        String id = str(login,"loginId");
        String url = str(login,"authUrl");
        if (id.isEmpty() || url.isEmpty()) throw new IOException("Codex 未返回登录地址");
        org.slf4j.LoggerFactory.getLogger(CodexRpc.class).info("请在浏览器中完成 Codex 登录 {}",url);
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        try {
            while (!ended) {
                JsonObject event = loginEvents.poll(deadline - System.nanoTime(),TimeUnit.NANOSECONDS);
                if (event == null) {
                    call("account/login/cancel",obj("loginId",id));
                    throw new IOException("Codex 登录超时");
                }
                if (!id.equals(str(event,"loginId"))) continue;
                if (!"true".equals(str(event,"success"))) throw new IOException("Codex 登录失败 " + str(event,"error"));
                return;
            }
            throw new EOFException("Codex 登录期间进程关闭");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Codex 登录被中断");
        }
    }

    public String accountType() throws IOException {
        JsonObject account = call("account/read",obj("refreshToken",false));
        String type = str(child(account,"account"),"type");
        if (!type.isEmpty()) return type;
        return "true".equals(str(account,"requiresOpenaiAuth")) ? "未登录" : "自定义服务";
    }

    public CodexModels models() throws IOException {
        CodexModels result = new CodexModels();
        Set<String> seen = new HashSet<>();
        String cursor = null;
        do {
            JsonObject page = call("model/list",obj("cursor",cursor,"limit",100));
            result.add(array(page,"data"));
            cursor = str(page,"nextCursor");
        } while (!cursor.isEmpty() && seen.add(cursor));
        return result;
    }

    @Override public void close() {
        process.destroy();
        try {
            if (!process.waitFor(2,TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
