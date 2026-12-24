import com.mola.cmd.proxy.app.acp.action.CmdProxyControlServer;
import com.google.gson.JsonObject;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.acpclient.AcpClient;
import com.mola.cmd.proxy.app.acp.acpclient.listener.AcpResponseListener;
import com.mola.cmd.proxy.app.acp.memory.MemoryAcpClient;
import com.mola.cmd.proxy.app.acp.ability.AbilityReflectionAcpClient;
import com.mola.cmd.proxy.app.acp.subagent.SubAgentAcpClient;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Run in a disposable JVM with isolated CMD_PROXY_HOME and CODEX_HOME. */
public final class CodexClients {
    static void expect(String value) {
        if (!"Hello".equals(value)) throw new AssertionError("Expected one assistant reply, got " + value);
    }

    static void prompt(AcpClient client, String text, List<String> paths) throws Exception {
        CompletableFuture<String> response = new CompletableFuture<>();
        CompletableFuture<Boolean> ready = new CompletableFuture<>();
        StringBuilder deltas = new StringBuilder();
        Set<String> ids = new HashSet<>();
        List<String> completed = new ArrayList<>();
        boolean cancel = text.equals("cancel-this-turn");
        client.setAfterTurnReady(() -> ready.complete(true));
        client.setGlobalListener(new AcpResponseListener() {
            public void onMessage(String delta) { deltas.append(delta); }
            public void onToolCall(String id, String title, String status, JsonObject update) {
                if ("in_progress".equals(status)) ids.add(id);
                if ("completed".equals(status)) {
                    if (!ids.remove(id)) response.completeExceptionally(new AssertionError("Unpaired tool " + title));
                    completed.add(title);
                }
            }
            public void onComplete(String result) { response.complete(result); }
            public void onError(Exception error) { response.completeExceptionally(error); }
        });
        client.sendLocalFiles(text,paths);
        if (cancel) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (!Files.exists(Paths.get("started")) && System.nanoTime() < deadline) Thread.sleep(20);
            if (!Files.exists(Paths.get("started"))) throw new AssertionError("Turn did not start");
            client.cancel();
            if (!response.get(8,TimeUnit.SECONDS).isEmpty()) throw new AssertionError("Unexpected cancel output");
        } else {
            String reply = response.get(25,TimeUnit.SECONDS);
            if (!reply.equals(deltas.toString())) throw new AssertionError("Stream differed from final reply");
            // codex-acp may prepend a CLI notice when the resumed model differs.
            if (text.startsWith("refresh-model-")) {
                String oldModel = text.equals("refresh-model-1") ? "gpt-6.2-sol" : "gpt-6.3-astra";
                String newModel = text.equals("refresh-model-1") ? "gpt-6.3-astra" : "gpt-6.2-sol";
                String notice = "Warning: This session was recorded with model `" + oldModel
                        + "` but is resuming with `" + newModel + "`. Consider switching back to `"
                        + oldModel + "` as it may affect Codex performance.\n\n";
                if (reply.startsWith(notice)) reply = reply.substring(notice.length());
            }
            expect(reply);
            if ((text.equals("first-attachment") || text.equals("continued-thread")) && !completed.equals(Arrays.asList("probe: probe_tool","acp-harness-runtime: list_agents","printf cmd_ok")))
                throw new AssertionError("Missing tool updates " + completed);
        }
        ready.get(5,TimeUnit.SECONDS);
    }

    public static void main(String[] args) {
        try {
            try (CmdProxyControlServer server = new CmdProxyControlServer()) {
                server.start();
                run(args);
            }
            System.out.println("PASS main, sleep, resume, memory, ability, subagent");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        String cwd = System.getProperty("user.dir");
        AcpRobotParam r = new AcpRobotParam();
        r.setName("isolated-test");
        r.setPermissionPolicy("ALLOW_ONCE");
        r.setAgentProvider(args[0]);
        r.setProviderVersion(args[1]);
        r.setCodexHome(System.getenv("CODEX_HOME"));
        r.setModel("gpt-6.3-astra[medium]");
        r.setWorkDir(cwd);
        String original;
        try (AcpClient client = new AcpClient(cwd,"main",r)) {
            client.setAgentDirectory(() -> {
                JsonObject result = new JsonObject();
                result.addProperty("fixture","HARNESS_OK");
                return result;
            }, ignored -> false);
            client.setForceNewSession(true);
            client.start();
            String id = client.getSessionId();
            original = id;
            prompt(client,"first-attachment",Arrays.asList(args[2],args[3]));
            if (!client.restoreSleepAfterRestart() || !client.wakeIfSleeping()) throw new AssertionError("sleep");
            if (!id.equals(client.getSessionId())) throw new AssertionError("replaced main thread");
            prompt(client,"continued-thread", Collections.emptyList());
            if (client.getContextUsagePercentage() <= 0) throw new AssertionError("No context usage update");
            prompt(client,"cancel-this-turn",Collections.emptyList());
            prompt(client,"after-cancel",Collections.emptyList());
            if (!id.equals(client.getSessionId())) throw new AssertionError("Lost thread on cancellation");
        }
        if (!args[4].isEmpty()) {
            for (boolean back : new boolean[]{false,true}) {
                r.setAgentProvider(back ? args[0] : ("CODEX".equals(args[0]) ? "CODEX_ACP" : "CODEX"));
                r.setProviderVersion(back ? args[1] : args[4]);
                try (AcpClient client = new AcpClient(cwd,"main",r)) {
                    client.setTargetRestoreSessionId(original);
                    client.start();
                    if (!original.equals(client.getSessionId())) throw new AssertionError("Thread changed");
                    prompt(client,back ? "back-again" : "cross-provider", Collections.emptyList());
                }
            }
        }
        // Recreate the runtime exactly as a robot refresh does, preserving the thread.
        String configured = r.getModel();
        String[] selections = {"gpt-6.2-sol[medium]", configured, ""};
        for (int i = 0; i < selections.length; i++) {
            r.setModel(selections[i]);
            try (AcpClient client = new AcpClient(cwd,"main",r)) {
                client.setTargetRestoreSessionId(original);
                client.start();
                if (!original.equals(client.getSessionId())) throw new AssertionError("Thread changed on refresh");
                prompt(client,"refresh-model-"+i,Collections.emptyList());
            }
        }
        r.setModel(configured);
        try (MemoryAcpClient client = new MemoryAcpClient(cwd,"mem",25,r,r.getModel())) {
            client.start();
            String id = client.getSessionId();
            expect(client.sendPromptSync("memory-turn"));
            client.sleep();
            expect(client.sendPromptSync("second-memory-turn"));
            if (!id.equals(client.getSessionId())) throw new AssertionError("replaced memory thread");
        }
        try (AbilityReflectionAcpClient client = new AbilityReflectionAcpClient(cwd,"ability",25,r,r.getModel())) {
            client.start();
            expect(client.sendPromptSync("reflection-turn"));
        }
        try (SubAgentAcpClient client = new SubAgentAcpClient(cwd,"sub",25,r)) {
            client.start();
            expect(client.sendPromptSync("subagent-turn"));
        }
    }
}
