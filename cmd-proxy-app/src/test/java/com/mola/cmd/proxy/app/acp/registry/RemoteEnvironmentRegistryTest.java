package com.mola.cmd.proxy.app.acp.registry;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.mola.cmd.proxy.app.acp.registry.model.RegistryConfig;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class RemoteEnvironmentRegistryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void registrationIsIdempotentAndRequiresVerificationBeforeOnline() throws Exception {
        AtomicLong clock = new AtomicLong(100_000);
        RegistryConfigStore store = new RegistryConfigStore(temporary.newFolder().toPath());
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(store, clock::get);
        RemoteEnvironmentRegistry.Entry first = registry.register("node-one", "source", "电脑");
        assertFalse(registry.list().get(0).online);
        assertEquals("new registrations must be probed before ever verified", 1, registry.candidates().size());
        assertEquals(first.id, registry.register("node-one", "source", "电脑").id);
        try { registry.resolve(first.id); fail(); } catch (IllegalStateException expected) { }
        registry.verified(first.id, first.lease, true);
        assertEquals(first.port, registry.resolve(first.id));
        assertTrue(registry.list().get(0).remote);
        assertEquals("source", registry.list().get(0).sourceInstanceId);
        clock.addAndGet(RemoteEnvironmentRegistry.LEASE_MILLIS);
        assertFalse(registry.list().get(0).online);
        RemoteEnvironmentRegistry.Entry next = registry.register("node-one", "source", "电脑");
        assertEquals(first.id, next.id); assertNotEquals(first.lease, next.lease);
        registry.verified(next.id, first.lease, true);
        assertFalse(registry.list().get(0).online);
        registry.verified(next.id, next.lease, true);
        registry.verified(next.id, first.lease, false);
        assertTrue(registry.list().get(0).online);
        RemoteEnvironmentRegistry recovered = new RemoteEnvironmentRegistry(store, clock::get);
        assertEquals(first.id, recovered.list().get(0).instanceId);
        assertFalse(recovered.list().get(0).online);
    }
    @Test public void rejectsInvalidLeasesAndArbitraryProxyPorts() throws Exception {
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(new RegistryConfigStore(temporary.newFolder().toPath()));
        RemoteEnvironmentRegistry.Entry entry = registry.register("node", "source", "电脑");
        try { registry.heartbeat(entry.id, "bad"); fail(); } catch (IllegalArgumentException expected) { }
        assertTrue(registry.tunnelAllowed(entry.id, entry.lease, entry.port, null));
        assertFalse(registry.tunnelAllowed(entry.id, entry.lease, 22, null));
        assertFalse(registry.tunnelAllowed(entry.id, "wrong", entry.port, null));
        registry.unregister(entry.id, entry.lease);
        assertFalse(registry.tunnelAllowed(entry.id, entry.lease, entry.port, null));
        assertFalse(registry.list().get(0).online);
    }

    @Test public void replacesOfflineNamesAndPersistsOnlyTheNewNode() throws Exception {
        RegistryConfigStore store = new RegistryConfigStore(temporary.newFolder().toPath());
        AtomicLong clock = new AtomicLong(100_000);
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(store, clock::get);
        RemoteEnvironmentRegistry.Entry old = registry.register("old-node", "old-source", "共享环境");
        registry.verified(old.id, old.lease, true);
        clock.addAndGet(RemoteEnvironmentRegistry.LEASE_MILLIS);

        RemoteEnvironmentRegistry.Entry replacement = registry.register("new-node", "new-source", " 共享环境 ");
        assertEquals("new-node", replacement.nodeId);
        assertEquals("共享环境", replacement.name);
        assertNotEquals(old.id, replacement.id);
        assertFalse(registry.tunnelAllowed(old.id, old.lease, old.port, null));
        registry.verified(old.id, old.lease, true);
        assertEquals(1, registry.list().size());
        assertEquals("new-source", registry.list().get(0).sourceInstanceId);

        RemoteEnvironmentRegistry recovered = new RemoteEnvironmentRegistry(store, clock::get);
        assertEquals(1, recovered.list().size());
        assertEquals(replacement.id, recovered.register("new-node", "new-source", "共享环境").id);
    }

    @Test public void rejectsAnotherNodesOnlineNameOnRegistrationAndRename() throws Exception {
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(new RegistryConfigStore(temporary.newFolder().toPath()));
        RemoteEnvironmentRegistry.Entry live = registry.register("live-node", "live-source", "在线环境");
        registry.verified(live.id, live.lease, true);
        RemoteEnvironmentRegistry.Entry other = registry.register("other-node", "other-source", "其他环境");
        for (String node : new String[]{"new-node", "other-node"}) {
            try {
                registry.register(node, "other-source", " 在线环境 ");
                fail("Accepted a name owned by another online node");
            } catch (RemoteEnvironmentRegistry.NameConflict expected) { }
        }
        assertEquals(2, registry.list().size());
        assertEquals(live.port, registry.resolve(live.id));
        assertEquals(other.id, registry.register("other-node", "other-source", "其他环境").id);
    }

    @Test public void collapsesLegacyOfflineDuplicatesWhenTheNameRegistersAgain() throws Exception {
        RegistryConfigStore store = new RegistryConfigStore(temporary.newFolder().toPath());
        RemoteEnvironmentRegistry legacy = new RemoteEnvironmentRegistry(store);
        RemoteEnvironmentRegistry.Entry first = legacy.register("old-a", "source", "共享环境");
        RemoteEnvironmentRegistry.Entry second = legacy.register("old-b", "source", "临时环境");
        second.name = first.name;
        store.write("environments.json", JSON.toJSONString(java.util.Arrays.asList(first, second)));

        RemoteEnvironmentRegistry recovered = new RemoteEnvironmentRegistry(store);
        assertEquals(2, recovered.list().size());
        RemoteEnvironmentRegistry.Entry replacement = recovered.register("new-node", "source", "共享环境");
        assertEquals(1, recovered.list().size());
        assertEquals(replacement.id, recovered.list().get(0).instanceId);
    }
    @Test public void removesOnlyOfflineEnvironmentsAndAllowsFreshRegistration() throws Exception {
        AtomicLong clock = new AtomicLong(100_000);
        RegistryConfigStore store = new RegistryConfigStore(temporary.newFolder().toPath());
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(store, clock::get);
        RemoteEnvironmentRegistry.Entry offline = registry.register("old-node", "old-source", "旧环境");
        RemoteEnvironmentRegistry.Entry online = registry.register("live-node", "live-source", "在线环境");
        registry.verified(offline.id, offline.lease, true);
        clock.addAndGet(RemoteEnvironmentRegistry.LEASE_MILLIS - 1);
        registry.heartbeat(online.id, online.lease);
        registry.verified(online.id, online.lease, true);
        clock.incrementAndGet();
        try { registry.removeOffline(online.id); fail("Removed an online environment"); }
        catch (IllegalStateException expected) { }
        registry.removeOffline(offline.id);
        registry.removeOffline(offline.id);
        registry.verified(offline.id, offline.lease, true);
        assertEquals(0, registry.resolve(offline.id));
        assertFalse(registry.tunnelAllowed(offline.id, offline.lease, offline.port, null));
        RemoteEnvironmentRegistry recovered = new RemoteEnvironmentRegistry(store, clock::get);
        assertEquals(1, recovered.list().size());
        assertEquals(online.id, recovered.list().get(0).instanceId);
        RemoteEnvironmentRegistry.Entry fresh = registry.register("old-node", "old-source", "重新连接");
        assertNotEquals(offline.id, fresh.id);
        assertEquals(2, registry.list().size());
    }

    @Test public void failedRemovalPreservesTheInMemoryEntry() throws Exception {
        Path directory = temporary.newFolder().toPath();
        RegistryConfigStore store = new RegistryConfigStore(directory);
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(store);
        RemoteEnvironmentRegistry.Entry entry = registry.register("old-node", "old-source", "旧环境");
        Path metadata = directory.resolve("environments.json");
        Files.move(metadata, directory.resolve("saved-environments.json"));
        Files.createDirectory(metadata);
        try { registry.removeOffline(entry.id); fail("Removal should fail when persistence fails"); }
        catch (IOException expected) { }
        assertEquals(entry.id, registry.list().get(0).instanceId);
    }

    @Test public void teamCallerIdentityRequiresOnlineCurrentLeaseAndExpires() throws Exception {
        AtomicLong clock = new AtomicLong(100_000);
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(new RegistryConfigStore(temporary.newFolder().toPath()), clock::get);
        RemoteEnvironmentRegistry.Entry entry = registry.register("node", "actual-source", "电脑");
        try { registry.authorizeParticipant(entry.id, entry.lease); fail(); } catch (IllegalArgumentException expected) { }
        registry.verified(entry.id, entry.lease, true);
        assertEquals("actual-source", registry.authorizeParticipant(entry.id, entry.lease));
        try { registry.authorizeParticipant(entry.id, "forged"); fail(); } catch (IllegalArgumentException expected) { }
        clock.addAndGet(RemoteEnvironmentRegistry.LEASE_MILLIS);
        try { registry.authorizeParticipant(entry.id, entry.lease); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void oldConnectionCloseAndProbeCannotInvalidateReplacement() throws Exception {
        RemoteEnvironmentRegistry registry = new RemoteEnvironmentRegistry(new RegistryConfigStore(temporary.newFolder().toPath()));
        RemoteEnvironmentRegistry.Entry entry = registry.register("node", "source", "电脑");
        registry.tunnelConnected(entry.id, entry.lease, "old");
        registry.verified(entry.id, entry.lease, "old", true);
        registry.tunnelConnected(entry.id, entry.lease, "new");
        assertFalse(registry.tunnelAllowed(entry.id, entry.lease, entry.port, "old"));
        registry.verified(entry.id, entry.lease, "new", true);
        registry.verified(entry.id, entry.lease, "old", false);
        registry.tunnelDisconnected(entry.id, entry.lease, "old");
        assertTrue(registry.list().get(0).online);
        registry.tunnelDisconnected(entry.id, entry.lease, "new");
        registry.verified(entry.id, entry.lease, "new", true);
        assertFalse(registry.list().get(0).online);
    }
    @Test public void validatesCenterUrlAndLoadsLegacySettingsWithoutCredentials() throws Exception {
        assertEquals("http://192.168.0.1:10528", RegistryConfig.normalizeUrl("192.168.0.1:10528"));
        assertEquals("https://example.com:443", RegistryConfig.normalizeUrl("https://example.com:443/"));
        for (String url : new String[]{"file:///etc/passwd", "http://user:pass@host", "http://host/path", "http://host?x=y", "http://host:0"}) {
            try { RegistryConfig.normalizeUrl(url); fail(url); } catch (IllegalArgumentException expected) { }
        }
        RegistryConfigStore store = new RegistryConfigStore(temporary.newFolder().toPath());
        RegistryConfig config = new RegistryConfig(); config.clientEnabled = true; config.centerUrl = "http://localhost:10528";
        JSONObject legacy = (JSONObject) JSON.toJSON(config);
        legacy.put("serverCredential", "old-server-secret"); legacy.put("clientCredential", "old-client-secret");
        store.write("config.json", legacy.toJSONString());
        RegistryConfig restored = store.load(); assertEquals(config.nodeId, restored.nodeId); assertTrue(restored.clientEnabled);
        store.save(restored);
        JSONObject saved = JSON.parseObject(new String(java.nio.file.Files.readAllBytes(store.directory().resolve("config.json")), java.nio.charset.StandardCharsets.UTF_8));
        assertFalse(saved.containsKey("serverCredential")); assertFalse(saved.containsKey("clientCredential"));
    }
}
