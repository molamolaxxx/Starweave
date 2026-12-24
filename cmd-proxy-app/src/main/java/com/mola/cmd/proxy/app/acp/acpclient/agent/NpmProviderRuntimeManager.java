package com.mola.cmd.proxy.app.acp.acpclient.agent;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mola.cmd.proxy.app.acp.AcpRobotParam;
import com.mola.cmd.proxy.app.acp.common.PathResolver;
import com.mola.cmd.proxy.app.utils.CmdProxyHome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/**
 * Versioned runtime store for providers distributed through npm.
 *
 * <p>Each exact package version is installed into an isolated prefix and is always
 * launched through an absolute executable path. Existing versions are immutable;
 * installing another version never modifies a running provider process.</p>
 */
public final class NpmProviderRuntimeManager {

    private static final Logger logger =
            LoggerFactory.getLogger(NpmProviderRuntimeManager.class);

    public static final String ENV_EXECUTABLE = "CMD_PROXY_PROVIDER_EXECUTABLE";
    public static final String ENV_VERSION = "CMD_PROXY_PROVIDER_RUNTIME_VERSION";
    public static final String DEFAULT_REGISTRY = "https://registry.npmmirror.com/";
    public static final String REGISTRY_SETTING = "npmRegistry";

    private static final Pattern EXACT_VERSION = Pattern.compile(
            "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?(?:\\+[0-9A-Za-z.-]+)?");
    private static final long INSTALL_TIMEOUT_MINUTES = 15L;
    private static final int MOVE_RETRY_COUNT = 8;
    private static final int MAX_CATALOG_VERSIONS = 100;
    private static final long AUTO_LATEST_INTERVAL_HOURS = 6L;
    private static final long UNUSED_VERSION_GRACE_MILLIS =
            TimeUnit.HOURS.toMillis(24L);
    private static final String RUNTIME_LEASE_DIRECTORY = ".runtime-use";
    private static final NpmProviderRuntimeManager INSTANCE =
            new NpmProviderRuntimeManager();

    private final Path providersRoot;
    private final long unusedVersionGraceMillis;
    private final Object runtimeMutationMonitor = new Object();
    private final Map<AgentProviderType, Distribution> distributions =
            new EnumMap<>(AgentProviderType.class);
    private final ConcurrentHashMap<String, Object> installLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, InstallJob> jobs = new ConcurrentHashMap<>();
    private final ExecutorService installerExecutor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "provider-runtime-installer");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService autoLatestExecutor =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "provider-auto-latest-updater");
                thread.setDaemon(true);
                return thread;
            });
    private final ExecutorService cleanupExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "provider-runtime-cleaner");
                thread.setDaemon(true);
                return thread;
            });
    private volatile Map<AgentProviderType, Set<String>> configuredVersions =
            Collections.emptyMap();
    private volatile Set<AgentProviderType> autoLatestProviders = Collections.emptySet();
    private final AtomicBoolean cleanupRequested = new AtomicBoolean();
    private final AtomicBoolean cleanupWorkerScheduled = new AtomicBoolean();
    private volatile String latestCleanupReason = "unspecified";
    private volatile boolean autoLatestStarted;

    private NpmProviderRuntimeManager() {
        this(CmdProxyHome.resolve("runtimes", "providers"),
                UNUSED_VERSION_GRACE_MILLIS);
    }

    NpmProviderRuntimeManager(Path providersRoot, long unusedVersionGraceMillis) {
        this.providersRoot = providersRoot.toAbsolutePath().normalize();
        this.unusedVersionGraceMillis = Math.max(0L, unusedVersionGraceMillis);
        register(new Distribution(AgentProviderType.OPENCODE,
                "opencode", "opencode-ai", "opencode"));
        register(new Distribution(AgentProviderType.CLAUDE_AGENT_ACP,
                "claude-agent-acp", "@agentclientprotocol/claude-agent-acp",
                "claude-agent-acp"));
        register(new Distribution(AgentProviderType.CODEX, "codex", "@openai/codex", "codex"));
        register(new Distribution(AgentProviderType.CODEX_ACP,
                "codex-acp", "@agentclientprotocol/codex-acp", "codex-acp"));
        register(new Distribution(AgentProviderType.DEEPSEEK_HARNESS_ACP,
                "deepseek-harness", "@deepseek-ai/dsh", "dsh"));
    }

    public static NpmProviderRuntimeManager getInstance() {
        return INSTANCE;
    }

    public boolean supports(AgentProviderType type) {
        return distributions.containsKey(type);
    }

    public boolean supportsManagedInstall(AgentProviderType type) {
        return supports(type);
    }

    /**
     * Replaces the set of configured providers that follow npm's mutable latest tag.
     * Registry access and installation happen only on the dedicated background executor;
     * this method never blocks ACP startup.
     */
    public synchronized void configureAutoLatest(Collection<AcpRobotParam> robots) {
        updateConfiguredReferences(robots);
        if (!autoLatestStarted) {
            autoLatestStarted = true;
            autoLatestExecutor.scheduleWithFixedDelay(this::updateConfiguredLatestSafely,
                    AUTO_LATEST_INTERVAL_HOURS, AUTO_LATEST_INTERVAL_HOURS, TimeUnit.HOURS);
        }
        autoLatestExecutor.execute(this::updateConfiguredLatestSafely);
        requestCleanup("configuration-updated");
        logger.info("Provider 自动 latest 后台任务已配置, providers={}",
                autoLatestProviders);
    }

    void updateConfiguredReferences(Collection<AcpRobotParam> robots) {
        Map<AgentProviderType, Set<String>> exactVersions =
                new EnumMap<>(AgentProviderType.class);
        Set<AgentProviderType> latestProviders = new HashSet<>();
        if (robots != null) {
            for (AcpRobotParam robot : robots) {
                if (robot == null) continue;
                AgentProviderType type = AgentProviderType.fromString(
                        robot.getAgentProvider());
                if (!supports(type)) continue;
                String exactVersion = trimToNull(robot.getProviderVersion());
                if (exactVersion != null && isExactVersion(exactVersion)) {
                    exactVersions.computeIfAbsent(type, ignored -> new HashSet<>())
                            .add(exactVersion);
                } else if (followsAutoLatest(robot)) {
                    latestProviders.add(type);
                }
            }
        }
        Map<AgentProviderType, Set<String>> immutable =
                new EnumMap<>(AgentProviderType.class);
        for (Map.Entry<AgentProviderType, Set<String>> entry : exactVersions.entrySet()) {
            immutable.put(entry.getKey(), Collections.unmodifiableSet(
                    new HashSet<>(entry.getValue())));
        }
        configuredVersions = Collections.unmodifiableMap(immutable);
        autoLatestProviders = Collections.unmodifiableSet(
                new HashSet<>(latestProviders));
    }

    public void prepareLaunch(AgentProviderType type, AcpRobotParam robot,
                              Map<String, String> environment) throws IOException {
        RuntimeInstall installed = prepareInstalledRuntime(type, robot);
        applyPreparedRuntime(installed, environment);
    }

    public AgentProvider.RuntimeLease prepareRuntimeLaunch(
            AgentProviderType type, AcpRobotParam robot,
            Map<String, String> environment) throws IOException {
        RuntimeInstall installed = prepareInstalledRuntime(type, robot);
        applyPreparedRuntime(installed, environment);
        synchronized (runtimeMutationMonitor) {
            return acquireRuntimeLease(installed.home, type, installed.version);
        }
    }

    private RuntimeInstall prepareInstalledRuntime(AgentProviderType type,
                                                   AcpRobotParam robot)
            throws IOException {
        return ensureInstalled(type,
                robot == null ? null : robot.getProviderVersion());
    }

    private void applyPreparedRuntime(RuntimeInstall installed,
                                      Map<String, String> environment) {
        environment.put(ENV_EXECUTABLE, installed.executable.toString());
        environment.put(ENV_VERSION, installed.version);
        prependPath(environment, installed.executable.getParent().toString());
    }

    public String preparedCommand(Map<String, String> environment) {
        String executable = environment == null ? null : environment.get(ENV_EXECUTABLE);
        if (executable == null || executable.trim().isEmpty()) {
            throw new IllegalStateException("provider runtime executable was not prepared");
        }
        return executable;
    }

    public Path runtimeHome(AgentProviderType type, String exactVersion) {
        Distribution distribution = requireDistribution(type);
        requireExactVersion(exactVersion);
        return providerRoot(distribution).resolve(exactVersion).toAbsolutePath().normalize();
    }

    public ReleaseCatalog fetchReleases(AgentProviderType type) throws IOException {
        return fetchReleases(type, configuredRegistry());
    }

    private ReleaseCatalog fetchReleases(AgentProviderType type, String registry) throws IOException {
        Distribution distribution = requireDistribution(type);
        JsonObject root = readRegistryMetadata(registry, distribution.packageName);
        Map<String, String> distTags = readDistTags(root);
        List<String> versions = new ArrayList<>();
        JsonObject versionObject = root.getAsJsonObject("versions");
        if (versionObject != null) {
            for (String version : versionObject.keySet()) {
                // OpenAI publishes platform payloads under the same package name as the CLI.
                if (type == AgentProviderType.CODEX && version.matches(".*-(linux|darwin|win32)-(arm64|x64)$")) continue;
                if (isExactVersion(version)) versions.add(version);
            }
        }
        versions.sort(VERSION_DESCENDING);
        if (versions.size() > MAX_CATALOG_VERSIONS) {
            versions = new ArrayList<>(versions.subList(0, MAX_CATALOG_VERSIONS));
        }
        if (type == AgentProviderType.CODEX) {
            for (String version : installedVersions(type)) if (!versions.contains(version)) versions.add(version);
        }
        return new ReleaseCatalog(type, distribution.packageName,
                Collections.unmodifiableMap(distTags), Collections.unmodifiableList(versions),
                installedVersions(type));
    }

    private static Map<String, String> readDistTags(JsonObject root) {
        Map<String, String> distTags = new LinkedHashMap<>();
        JsonObject tags = root.getAsJsonObject("dist-tags");
        if (tags != null) {
            for (Map.Entry<String, JsonElement> entry : tags.entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    distTags.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }
        return distTags;
    }

    public RuntimeStatus status(AgentProviderType type) {
        Distribution distribution = requireDistribution(type);
        RuntimeInstall defaultInstall = readDefaultInstall(distribution);
        return new RuntimeStatus(type, distribution.packageName, installedVersions(type),
                defaultInstall == null ? null : defaultInstall.version);
    }

    public InstallJob startInstall(AgentProviderType type, String exactVersion) {
        requireDistribution(type);
        requireExactVersion(exactVersion);
        String jobId = UUID.randomUUID().toString();
        InstallJob job = new InstallJob(jobId, type, exactVersion);
        jobs.put(jobId, job);
        installerExecutor.submit(() -> {
            try {
                job.update("RESOLVING", 10, "正在核验发行版本");
                String registry = configuredRegistry();
                verifyPublishedVersion(type, exactVersion, registry);
                job.update("INSTALLING", 35, "正在安装 npm package");
                RuntimeInstall installed = ensureExactInstalled(
                        requireDistribution(type), exactVersion, registry);
                job.update("VERIFYING", 85, "正在核验实际安装版本");
                verifyInstalled(requireDistribution(type), installed.home, exactVersion);
                job.update("DONE", 100, "版本已安装，保存并刷新 Robot 后生效");
            } catch (Exception e) {
                job.fail(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        });
        return job.snapshot();
    }

    public InstallJob job(String jobId) {
        InstallJob job = jobs.get(jobId);
        return job == null ? null : job.snapshot();
    }

    RuntimeInstall ensureInstalled(AgentProviderType type, String requestedVersion) throws IOException {
        Distribution distribution = requireDistribution(type);
        String version = trimToNull(requestedVersion);
        if (version == null) {
            RuntimeInstall installed = readDefaultInstall(distribution);
            if (installed == null) {
                throw new IOException("automatic latest runtime is not ready for "
                        + distribution.packageName
                        + "; wait for the background provider updater or install a version in ConfigUI");
            }
            return installed;
        }
        requireExactVersion(version);
        return ensureExactInstalled(distribution, version, configuredRegistry());
    }

    private void updateConfiguredLatestSafely() {
        try {
            for (AgentProviderType type : autoLatestProviders) {
                try {
                    updateLatest(type, configuredRegistry());
                } catch (Exception e) {
                    logger.warn("Provider 自动 latest 更新失败, provider={}", type, e);
                }
            }
        } finally {
            requestCleanup("auto-latest-check-completed");
        }
    }

    private void updateLatest(AgentProviderType type, String registry) throws IOException {
        Distribution distribution = requireDistribution(type);
        String latest = readDistTags(readRegistryMetadata(registry, distribution.packageName)).get("latest");
        if (latest == null || latest.trim().isEmpty()) {
            throw new IOException("npm registry did not publish a latest version for "
                    + distribution.packageName);
        }
        requireExactVersion(latest);
        RuntimeInstall current = readDefaultInstall(distribution);
        if (current != null && latest.equals(current.version)) {
            logger.debug("Provider latest 已是当前默认版本, provider={}, version={}",
                    type, latest);
            return;
        }

        RuntimeInstall installed = ensureExactInstalled(distribution, latest, registry);
        verifyInstalled(distribution, installed.home, latest);
        writeDefaultVersion(distribution, latest);
        logger.info("Provider 自动 latest 已准备完成, provider={}, previous={}, latest={}; 下次 ACP 启动生效",
                type, current == null ? null : current.version, latest);
    }

    public static String registryFromConfig(JSONObject config) {
        Object value = config == null ? null : config.get(REGISTRY_SETTING);
        if (value == null || value instanceof String && ((String) value).trim().isEmpty()) {
            return DEFAULT_REGISTRY;
        }
        if (value instanceof String) {
            String address = ((String) value).trim();
            try {
                URI uri = URI.create(address);
                if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getUserInfo() == null
                        && uri.getQuery() == null && uri.getFragment() == null) {
                    return address.endsWith("/") ? address : address + "/";
                }
            } catch (IllegalArgumentException ignored) {
                // Report a consistent validation error in ConfigUI.
            }
        }
        throw new IllegalArgumentException("npm 镜像源须为有效的 HTTP 或 HTTPS 地址");
    }

    private String configuredRegistry() throws IOException {
        Path path = CmdProxyHome.resolve("acpConfig.json");
        JSONObject config = Files.exists(path)
                ? JSON.parseObject(new String(Files.readAllBytes(path), StandardCharsets.UTF_8)) : null;
        return registryFromConfig(config);
    }

    Map<String, String> prepareInstallerEnvironment(
            Map<String, String> source) {
        Map<String, String> environment = source == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(source);
        String inheritedPath = pathValue(environment);
        String path = isWindows() ? inheritedPath : PathResolver.enrichPath(
                System.getProperty("user.home"), inheritedPath);
        putPath(environment, path);
        return environment;
    }

    private RuntimeInstall ensureExactInstalled(Distribution distribution, String version,
                                                String registry)
            throws IOException {
        Path target = providerRoot(distribution).resolve(version);
        if (isInstalled(distribution, target, version)) {
            return new RuntimeInstall(target, executable(distribution, target), version);
        }
        Object lock = installLocks.computeIfAbsent(distribution.runtimeKey + "@" + version,
                ignored -> new Object());
        synchronized (lock) {
            Path providerRoot = providerRoot(distribution);
            Files.createDirectories(providerRoot);
            Path lockFile = providerRoot.resolve(".install-" + version + ".lock");
            try (FileChannel lockChannel = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                FileLock acquired = lockChannel.tryLock();
                if (acquired == null) {
                    throw new IOException("another cmd-proxy process is installing provider "
                            + distribution.type + "@" + version);
                }
                try (FileLock ignored = acquired) {
                    if (isInstalled(distribution, target, version)) {
                        return new RuntimeInstall(target, executable(distribution, target), version);
                    }
                    Path staging = providerRoot.resolve(
                            ".install-" + version + "-" + UUID.randomUUID());
                    try {
                        Files.createDirectories(staging);
                        runNpmInstall(distribution, version, staging, registry);
                        verifyInstalled(distribution, staging, version);
                        promoteInstalledDirectory(distribution, version, staging, target);
                    } catch (Exception e) {
                        deleteTree(staging);
                        if (e instanceof IOException) throw (IOException) e;
                        throw new IOException("provider runtime install failed: "
                                + e.getMessage(), e);
                    }
                    return new RuntimeInstall(target, executable(distribution, target), version);
                }
            } finally {
                installLocks.remove(distribution.runtimeKey + "@" + version, lock);
            }
        }
    }

    private void verifyPublishedVersion(AgentProviderType type, String version, String registry)
            throws IOException {
        Distribution distribution = requireDistribution(type);
        JsonObject metadata = readRegistryMetadata(registry, distribution.packageName);
        JsonObject versions = metadata.getAsJsonObject("versions");
        if (versions == null || !versions.has(version)) {
            throw new IOException("npm version is not published: " + version);
        }
    }

    private void runNpmInstall(Distribution distribution, String version, Path prefix,
                               String registry) throws IOException {
        Map<String, String> effective = prepareInstallerEnvironment(System.getenv());
        String npm = locateCommand(platformCommand("npm"), effective.get("PATH"));
        List<String> command = new ArrayList<>();
        command.add(npm);
        command.addAll(npmInstallArguments(prefix, registry,
                distribution.packageName + "@" + version));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        copyEnvironment(effective, builder.environment());
        Process process = builder.start();
        Deque<String> tail = new ArrayDeque<>();
        Thread reader = new Thread(() -> drain(process, tail), "npm-provider-install-output");
        reader.setDaemon(true);
        reader.start();
        boolean finished;
        try {
            finished = process.waitFor(INSTALL_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("npm install interrupted", e);
        }
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("npm install timed out after " + INSTALL_TIMEOUT_MINUTES
                    + " minutes");
        }
        if (process.exitValue() != 0) {
            throw new IOException("npm install failed (exitCode=" + process.exitValue()
                    + "): " + tail);
        }
    }

    private JsonObject readRegistryMetadata(String registry, String packageName) throws IOException {
        String encoded = URLEncoder.encode(packageName, "UTF-8").replace("+", "%20");
        URL url = new URL(registry + encoded);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("Accept", "application/json");
        int code = connection.getResponseCode();
        if (code != 200) {
            throw new IOException("npm registry returned HTTP " + code + " for " + packageName);
        }
        try (InputStream input = connection.getInputStream();
             InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                throw new IOException("npm registry response is not an object");
            }
            return parsed.getAsJsonObject();
        } finally {
            connection.disconnect();
        }
    }

    private List<String> installedVersions(AgentProviderType type) {
        Distribution distribution = requireDistribution(type);
        Path root = providerRoot(distribution);
        if (!Files.isDirectory(root)) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        try (DirectoryStream<Path> directories = Files.newDirectoryStream(root)) {
            for (Path directory : directories) {
                String version = directory.getFileName().toString();
                if (isExactVersion(version) && isInstalled(distribution, directory, version)) {
                    result.add(version);
                }
            }
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
        result.sort(VERSION_DESCENDING);
        return Collections.unmodifiableList(result);
    }

    private void verifyInstalled(Distribution distribution, Path home, String version)
            throws IOException {
        Path manifest = packageManifest(distribution, home);
        if (!Files.isRegularFile(manifest)) {
            throw new IOException("installed package manifest is missing: " + manifest);
        }
        JsonObject json;
        try (BufferedReader reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
            json = JsonParser.parseReader(reader).getAsJsonObject();
        }
        String actual = json.has("version") ? json.get("version").getAsString() : "";
        if (!version.equals(actual)) {
            throw new IOException("installed version mismatch: expected=" + version
                    + ", actual=" + actual);
        }
        Path executable = executable(distribution, home);
        if (!Files.isRegularFile(executable)) {
            throw new IOException("provider executable is missing: " + executable);
        }
        if (!isWindows() && !Files.isExecutable(executable)) {
            throw new IOException("provider executable is not executable: " + executable);
        }
        if (distribution.type == AgentProviderType.CODEX_ACP) {
            verifyCodexPlatformPackage(distribution, home);
        }
    }

    private boolean isInstalled(Distribution distribution, Path home, String version) {
        try {
            verifyInstalled(distribution, home, version);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private Path packageManifest(Distribution distribution, Path home) {
        return packageRoot(nodeModules(home), distribution.packageName).resolve("package.json");
    }

    private Path nodeModules(Path home) {
        return isWindows() ? home.resolve("node_modules")
                : home.resolve("lib").resolve("node_modules");
    }

    private Path packageRoot(Path nodeModules, String packageName) {
        Path packagePath = nodeModules;
        for (String segment : packageName.split("/")) {
            packagePath = packagePath.resolve(segment);
        }
        return packagePath;
    }

    private void verifyCodexPlatformPackage(Distribution distribution, Path home)
            throws IOException {
        String platformPackage = requiredCodexPlatformPackage();
        Path rootModules = nodeModules(home);
        Path adapterRoot = packageRoot(rootModules, distribution.packageName);
        List<Path> moduleRoots = Arrays.asList(
                rootModules,
                adapterRoot.resolve("node_modules"),
                packageRoot(adapterRoot.resolve("node_modules"), "@openai/codex")
                        .resolve("node_modules"));
        for (Path moduleRoot : moduleRoots) {
            if (Files.isRegularFile(packageRoot(moduleRoot, platformPackage)
                    .resolve("package.json"))) {
                return;
            }
        }
        throw new IOException("Codex platform package is missing: " + platformPackage
                + "; npm optional dependencies were not installed");
    }

    static String requiredCodexPlatformPackage() throws IOException {
        String os;
        if (isWindows()) {
            os = "win32";
        } else {
            String osName = System.getProperty("os.name", "").toLowerCase();
            if (osName.contains("mac") || osName.contains("darwin")) {
                os = "darwin";
            } else if (osName.contains("linux")) {
                os = "linux";
            } else {
                throw new IOException("unsupported Codex operating system: " + osName);
            }
        }
        String architecture = System.getProperty("os.arch", "").toLowerCase();
        String arch;
        if (architecture.equals("amd64") || architecture.equals("x86_64")) {
            arch = "x64";
        } else if (architecture.equals("aarch64") || architecture.equals("arm64")) {
            arch = "arm64";
        } else {
            throw new IOException("unsupported Codex architecture: " + architecture);
        }
        return "@openai/codex-" + os + "-" + arch;
    }

    private Path executable(Distribution distribution, Path home) {
        if (distribution.type == AgentProviderType.CODEX) {
            try {
                Path modules = nodeModules(home);
                Path binary = CodexNativeProvider.nativeBinary(modules);
                if (!Files.isRegularFile(binary)) {
                    binary = CodexNativeProvider.nativeBinary(packageRoot(modules, "@openai/codex").resolve("node_modules"));
                }
                return binary;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return (isWindows() ? home : home.resolve("bin"))
                .resolve(platformCommand(distribution.binName));
    }

    private Path providerRoot(Distribution distribution) {
        return providersRoot.resolve(distribution.runtimeKey)
                .toAbsolutePath().normalize();
    }

    AgentProvider.RuntimeLease acquireRuntimeLease(
            Path runtimeHome, AgentProviderType type, String version) throws IOException {
        Distribution distribution = requireDistribution(type);
        String lockKey = distribution.runtimeKey + "@" + version;
        Object localLock = installLocks.computeIfAbsent(lockKey, ignored -> new Object());
        synchronized (localLock) {
            Path lockFile = providerRoot(distribution)
                    .resolve(".install-" + version + ".lock");
            try (FileChannel versionChannel = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = versionChannel.lock()) {
                return createRuntimeLease(runtimeHome, type, version);
            } finally {
                installLocks.remove(lockKey, localLock);
            }
        }
    }

    private AgentProvider.RuntimeLease createRuntimeLease(
            Path runtimeHome, AgentProviderType type, String version) throws IOException {
        Path normalizedHome = runtimeHome.toAbsolutePath().normalize();
        if (!normalizedHome.startsWith(providersRoot)
                || !Files.isDirectory(normalizedHome)) {
            throw new IOException("provider runtime home is unavailable: " + normalizedHome);
        }
        Path leaseDirectory = normalizedHome.resolve(RUNTIME_LEASE_DIRECTORY);
        Files.createDirectories(leaseDirectory);
        Path leaseFile = leaseDirectory.resolve("lease-" + UUID.randomUUID() + ".lock");
        FileChannel channel = null;
        FileLock lock = null;
        try {
            channel = FileChannel.open(leaseFile, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.READ, StandardOpenOption.WRITE);
            lock = channel.lock();
            return new RuntimeLeaseImpl(type, version, leaseDirectory,
                    leaseFile, channel, lock);
        } catch (IOException | RuntimeException e) {
            if (lock != null) {
                try { lock.release(); } catch (IOException ignored) { }
            }
            if (channel != null) {
                try { channel.close(); } catch (IOException ignored) { }
            }
            try { Files.deleteIfExists(leaseFile); } catch (IOException ignored) { }
            throw e;
        }
    }

    private void requestCleanup(String reason) {
        latestCleanupReason = reason;
        cleanupRequested.set(true);
        if (!cleanupWorkerScheduled.compareAndSet(false, true)) return;
        cleanupExecutor.submit(() -> {
            try {
                do {
                    cleanupRequested.set(false);
                    try {
                        cleanupUnusedInstalledVersions();
                    } catch (Exception e) {
                        logger.warn("Provider 未使用版本自动清理失败, reason={}",
                                latestCleanupReason, e);
                    }
                } while (cleanupRequested.get());
            } finally {
                cleanupWorkerScheduled.set(false);
                if (cleanupRequested.get()) requestCleanup(latestCleanupReason);
            }
        });
    }

    void cleanupUnusedInstalledVersions() {
        List<Path> deletingDirectories = new ArrayList<>();
        synchronized (runtimeMutationMonitor) {
            for (Distribution distribution : distributions.values()) {
                Path root = providerRoot(distribution);
                if (!Files.isDirectory(root)) continue;
                deletingDirectories.addAll(listAbandonedDeletes(root));
                Set<String> protectedVersions = protectedVersions(distribution);
                List<Path> versionDirectories = listVersionDirectories(root);
                for (Path versionDirectory : versionDirectories) {
                    String version = versionDirectory.getFileName().toString();
                    if (protectedVersions.contains(version)
                            || isWithinUnusedGracePeriod(versionDirectory)) {
                        continue;
                    }
                    Path deleting = detachUnusedVersion(
                            distribution, versionDirectory, version);
                    if (deleting != null) {
                        deletingDirectories.add(deleting);
                    }
                }
            }
        }
        for (Path deleting : deletingDirectories) {
            if (deleteTreeWithRetry(deleting)) {
                logger.info("Provider 未使用版本已清理, path={}", deleting);
            }
        }
    }

    private Set<String> protectedVersions(Distribution distribution) {
        Set<String> result = new HashSet<>();
        Set<String> configured = configuredVersions.get(distribution.type);
        if (configured != null) result.addAll(configured);
        if (autoLatestProviders.contains(distribution.type)) {
            String defaultVersion = readDefaultVersion(distribution);
            if (defaultVersion != null) result.add(defaultVersion);
        }
        return result;
    }

    private String readDefaultVersion(Distribution distribution) {
        Path marker = providerRoot(distribution).resolve("default-version.txt");
        if (!Files.isRegularFile(marker)) return null;
        try {
            String value = new String(Files.readAllBytes(marker),
                    StandardCharsets.UTF_8).trim();
            return isExactVersion(value) ? value : null;
        } catch (IOException e) {
            logger.warn("Provider 默认版本标记读取失败, provider={}, path={}",
                    distribution.type, marker, e);
            return null;
        }
    }

    private List<Path> listVersionDirectories(Path root) {
        List<Path> result = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
            for (Path child : children) {
                if (Files.isDirectory(child)
                        && isExactVersion(child.getFileName().toString())) {
                    result.add(child);
                }
            }
        } catch (IOException e) {
            logger.warn("Provider 版本目录扫描失败, path={}", root, e);
        }
        return result;
    }

    private boolean isWithinUnusedGracePeriod(Path versionDirectory) {
        if (unusedVersionGraceMillis <= 0L) return false;
        try {
            long age = System.currentTimeMillis()
                    - Files.getLastModifiedTime(versionDirectory).toMillis();
            return age < unusedVersionGraceMillis;
        } catch (IOException e) {
            logger.warn("Provider 版本时间读取失败，保守跳过清理, path={}",
                    versionDirectory, e);
            return true;
        }
    }

    private Path detachUnusedVersion(Distribution distribution,
                                     Path versionDirectory, String version) {
        Object localLock = installLocks.computeIfAbsent(
                distribution.runtimeKey + "@" + version, ignored -> new Object());
        synchronized (localLock) {
            Path lockFile = providerRoot(distribution)
                    .resolve(".install-" + version + ".lock");
            try (FileChannel channel = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                FileLock installLock;
                try {
                    installLock = channel.tryLock();
                } catch (OverlappingFileLockException e) {
                    return null;
                }
                if (installLock == null) return null;
                try (FileLock ignored = installLock) {
                    if (!Files.isDirectory(versionDirectory)
                            || protectedVersions(distribution).contains(version)
                            || isWithinUnusedGracePeriod(versionDirectory)
                            || hasActiveRuntimeLease(versionDirectory)) {
                        return null;
                    }
                    Path deleting = versionDirectory.resolveSibling(
                            ".deleting-" + version + "-" + UUID.randomUUID());
                    moveDirectoryWithRetry(versionDirectory, deleting);
                    removeDefaultMarkerIfMatches(distribution, version);
                    return deleting;
                }
            } catch (IOException e) {
                logger.warn("Provider 未使用版本暂时无法隔离，等待下次清理, provider={}, version={}",
                        distribution.type, version, e);
                return null;
            } finally {
                installLocks.remove(distribution.runtimeKey + "@" + version, localLock);
            }
        }
    }

    private boolean hasActiveRuntimeLease(Path versionDirectory) {
        Path leaseDirectory = versionDirectory.resolve(RUNTIME_LEASE_DIRECTORY);
        if (!Files.isDirectory(leaseDirectory)) return false;
        try (DirectoryStream<Path> leases = Files.newDirectoryStream(
                leaseDirectory, "*.lock")) {
            for (Path leaseFile : leases) {
                boolean staleLease = false;
                try (FileChannel channel = FileChannel.open(leaseFile,
                        StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    FileLock leaseLock;
                    try {
                        leaseLock = channel.tryLock();
                    } catch (OverlappingFileLockException e) {
                        return true;
                    }
                    if (leaseLock == null) return true;
                    try (FileLock ignored = leaseLock) {
                        staleLease = true;
                    }
                } catch (AccessDeniedException e) {
                    return true;
                } catch (IOException e) {
                    logger.warn("Provider runtime 租约检查失败，保守跳过清理, path={}",
                            leaseFile, e);
                    return true;
                }
                if (staleLease) {
                    try {
                        Files.deleteIfExists(leaseFile);
                    } catch (IOException e) {
                        logger.warn("Provider stale runtime 租约删除失败，保守跳过清理, path={}",
                                leaseFile, e);
                        return true;
                    }
                }
            }
            try { Files.deleteIfExists(leaseDirectory); } catch (IOException ignored) { }
            return false;
        } catch (IOException e) {
            logger.warn("Provider runtime 租约目录读取失败，保守跳过清理, path={}",
                    leaseDirectory, e);
            return true;
        }
    }

    private void removeDefaultMarkerIfMatches(Distribution distribution,
                                              String deletedVersion) {
        if (!deletedVersion.equals(readDefaultVersion(distribution))) return;
        Path marker = providerRoot(distribution).resolve("default-version.txt");
        try {
            Files.deleteIfExists(marker);
        } catch (IOException e) {
            logger.warn("Provider 已删除版本的默认标记清理失败, provider={}, version={}",
                    distribution.type, deletedVersion, e);
        }
    }

    private List<Path> listAbandonedDeletes(Path providerRoot) {
        List<Path> abandoned = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(
                providerRoot, ".deleting-*")) {
            for (Path child : children) {
                if (Files.isDirectory(child)) abandoned.add(child);
            }
        } catch (IOException e) {
            logger.warn("Provider 待删除目录扫描失败, path={}", providerRoot, e);
        }
        return abandoned;
    }

    private RuntimeInstall readDefaultInstall(Distribution distribution) {
        Path marker = providerRoot(distribution).resolve("default-version.txt");
        if (!Files.isRegularFile(marker)) return null;
        try {
            String version = new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).trim();
            Path home = providerRoot(distribution).resolve(version);
            return isExactVersion(version) && isInstalled(distribution, home, version)
                    ? new RuntimeInstall(home, executable(distribution, home), version) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private void writeDefaultVersion(Distribution distribution, String version)
            throws IOException {
        Path root = providerRoot(distribution);
        Files.createDirectories(root);
        Path marker = root.resolve("default-version.txt");
        Path temporary = root.resolve(".default-version-" + UUID.randomUUID());
        Files.write(temporary, (version + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, marker, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void promoteInstalledDirectory(Distribution distribution, String version,
                                           Path source, Path target) throws IOException {
        if (Files.exists(target) && isInstalled(distribution, target, version)) {
            deleteTree(source);
            return;
        }
        Path displaced = null;
        if (Files.exists(target)) {
            displaced = target.resolveSibling(".invalid-" + version + "-" + UUID.randomUUID());
            moveDirectoryWithRetry(target, displaced);
        }
        try {
            moveDirectoryWithRetry(source, target);
        } catch (IOException installError) {
            if (displaced != null && Files.exists(displaced) && !Files.exists(target)) {
                try {
                    moveDirectoryWithRetry(displaced, target);
                } catch (IOException restoreError) {
                    installError.addSuppressed(restoreError);
                }
            }
            throw installError;
        }
        if (displaced != null) {
            deleteTree(displaced);
        }
    }

    private void moveDirectoryWithRetry(Path source, Path target) throws IOException {
        IOException lastError = null;
        for (int attempt = 0; attempt < MOVE_RETRY_COUNT; attempt++) {
            try {
                try {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(source, target);
                } catch (AccessDeniedException atomicDenied) {
                    // Some Windows filesystems/security filters reject an atomic directory
                    // rename even though a normal rename is permitted.
                    try {
                        Files.move(source, target);
                    } catch (IOException normalMoveError) {
                        normalMoveError.addSuppressed(atomicDenied);
                        throw normalMoveError;
                    }
                }
                return;
            } catch (FileAlreadyExistsException e) {
                throw e;
            } catch (FileSystemException e) {
                lastError = e;
                if (!isWindows() || attempt + 1 >= MOVE_RETRY_COUNT) {
                    throw e;
                }
                sleepBeforeMoveRetry(attempt);
            }
        }
        throw lastError == null ? new IOException("failed to move provider runtime directory")
                : lastError;
    }

    private void sleepBeforeMoveRetry(int attempt) throws IOException {
        long delayMillis = Math.min(2000L, 100L << Math.min(attempt, 4));
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("provider runtime directory move interrupted", e);
        }
    }

    private void deleteTree(Path root) {
        deleteTreeWithRetry(root);
    }

    private boolean deleteTreeWithRetry(Path root) {
        if (root == null || !Files.exists(root)) return true;
        IOException lastError = null;
        for (int attempt = 0; attempt < MOVE_RETRY_COUNT; attempt++) {
            try {
                List<Path> paths;
                try (Stream<Path> stream = Files.walk(root)) {
                    paths = stream.sorted(Comparator.reverseOrder())
                            .collect(Collectors.toList());
                }
                for (Path path : paths) Files.deleteIfExists(path);
                return true;
            } catch (IOException e) {
                lastError = e;
                if (!isWindows() || attempt + 1 >= MOVE_RETRY_COUNT) break;
                try {
                    sleepBeforeMoveRetry(attempt);
                } catch (IOException interrupted) {
                    lastError = interrupted;
                    break;
                }
            }
        }
        logger.warn("Provider runtime 目录删除失败，保留并等待后续重试, path={}",
                root, lastError);
        return false;
    }

    private final class RuntimeLeaseImpl implements AgentProvider.RuntimeLease {
        private final AgentProviderType type;
        private final String version;
        private final Path leaseDirectory;
        private final Path leaseFile;
        private final FileChannel channel;
        private final FileLock lock;
        private final AtomicBoolean closed = new AtomicBoolean();

        private RuntimeLeaseImpl(AgentProviderType type, String version,
                                 Path leaseDirectory, Path leaseFile,
                                 FileChannel channel, FileLock lock) {
            this.type = type;
            this.version = version;
            this.leaseDirectory = leaseDirectory;
            this.leaseFile = leaseFile;
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            try { lock.release(); } catch (IOException ignored) { }
            try { channel.close(); } catch (IOException ignored) { }
            try { Files.deleteIfExists(leaseFile); } catch (IOException e) {
                logger.debug("Provider runtime 租约文件将在清理时回收, path={}",
                        leaseFile, e);
            }
            try { Files.deleteIfExists(leaseDirectory); } catch (IOException ignored) { }
            logger.debug("Provider runtime 租约已释放, provider={}, version={}",
                    type, version);
            requestCleanup("runtime-exited");
        }
    }

    void prependPath(Map<String, String> environment, String directory) {
        String current = pathValue(environment);
        if (current == null || current.trim().isEmpty()) {
            putPath(environment, directory);
        } else if (!Arrays.asList(current.split(Pattern.quote(File.pathSeparator)))
                .contains(directory)) {
            putPath(environment, directory + File.pathSeparator + current);
        } else if (isWindows()) {
            putPath(environment, current);
        }
    }

    private String pathValue(Map<String, String> environment) {
        String path = environment.get("PATH");
        if (isWindows() && (path == null || path.trim().isEmpty())) {
            for (Map.Entry<String, String> entry : environment.entrySet()) {
                if ("PATH".equalsIgnoreCase(entry.getKey())
                        && entry.getValue() != null
                        && !entry.getValue().trim().isEmpty()) {
                    return entry.getValue();
                }
            }
        }
        return path == null ? "" : path;
    }

    private void putPath(Map<String, String> environment, String path) {
        if (isWindows()) {
            environment.keySet().removeIf(key -> "PATH".equalsIgnoreCase(key));
        }
        environment.put("PATH", path);
    }

    private void copyEnvironment(Map<String, String> source, Map<String, String> target) {
        for (String key : Arrays.asList("PATH", "HOME", "HTTP_PROXY", "HTTPS_PROXY",
                "NO_PROXY", "http_proxy", "https_proxy", "no_proxy",
                "NPM_CONFIG_REGISTRY", "npm_config_registry")) {
            String value = source.get(key);
            if (value != null && !value.trim().isEmpty()) {
                if ("PATH".equals(key)) {
                    putPath(target, value);
                } else {
                    target.put(key, value);
                }
            }
        }
    }

    private String locateCommand(String command, String pathValue) throws IOException {
        if (pathValue != null) {
            for (String directory : pathValue.split(Pattern.quote(File.pathSeparator))) {
                if (directory == null || directory.trim().isEmpty()) continue;
                Path candidate = new File(directory.trim(), command).toPath();
                if (Files.isRegularFile(candidate) && (isWindows() || Files.isExecutable(candidate))) {
                    return candidate.toAbsolutePath().normalize().toString();
                }
            }
        }
        throw new IOException("cannot find " + command + " in PATH");
    }

    private static void drain(Process process, Deque<String> tail) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (tail) {
                    if (tail.size() >= 80) tail.removeFirst();
                    tail.addLast(line);
                }
            }
        } catch (IOException ignored) { }
    }

    private void register(Distribution distribution) {
        distributions.put(distribution.type, distribution);
    }

    private Distribution requireDistribution(AgentProviderType type) {
        Distribution distribution = distributions.get(type);
        if (distribution == null) {
            throw new IllegalArgumentException("provider is not npm-managed: " + type);
        }
        return distribution;
    }

    private static void requireExactVersion(String version) {
        if (!isExactVersion(version)) {
            throw new IllegalArgumentException("exact provider version is required: " + version);
        }
    }

    private static boolean isExactVersion(String version) {
        return version != null && EXACT_VERSION.matcher(version.trim()).matches();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static boolean followsAutoLatest(AcpRobotParam robot) {
        return robot != null && robot.isEnabled()
                && trimToNull(robot.getProviderVersion()) == null;
    }

    static List<String> npmInstallArguments(Path prefix, String registry, String packageSpec) {
        return Arrays.asList("install", "--global", "--prefix", prefix.toString(),
                "--registry", registry, "--include=optional", packageSpec);
    }

    private static String platformCommand(String command) {
        return isWindows() ? command + ".cmd" : command;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    private static final Comparator<String> VERSION_DESCENDING = (left, right) ->
            compareVersions(right, left);

    static int compareVersions(String left, String right) {
        String[] leftParts = left.split("[-+]", 2)[0].split("\\.");
        String[] rightParts = right.split("[-+]", 2)[0].split("\\.");
        for (int i = 0; i < 3; i++) {
            int comparison = new BigInteger(leftParts[i]).compareTo(new BigInteger(rightParts[i]));
            if (comparison != 0) return comparison;
        }
        boolean leftPre = left.contains("-");
        boolean rightPre = right.contains("-");
        if (leftPre != rightPre) return leftPre ? -1 : 1;
        return left.compareTo(right);
    }

    private static final class Distribution {
        private final AgentProviderType type;
        private final String runtimeKey;
        private final String packageName;
        private final String binName;

        private Distribution(AgentProviderType type, String runtimeKey,
                             String packageName, String binName) {
            this.type = type;
            this.runtimeKey = runtimeKey;
            this.packageName = packageName;
            this.binName = binName;
        }
    }

    static final class RuntimeInstall {
        final Path home;
        final Path executable;
        final String version;

        RuntimeInstall(Path home, Path executable, String version) {
            this.home = home;
            this.executable = executable;
            this.version = version;
        }
    }

    public static final class ReleaseCatalog {
        private final AgentProviderType provider;
        private final String packageName;
        private final Map<String, String> distTags;
        private final List<String> versions;
        private final List<String> installedVersions;

        ReleaseCatalog(AgentProviderType provider, String packageName,
                       Map<String, String> distTags, List<String> versions,
                       List<String> installedVersions) {
            this.provider = provider;
            this.packageName = packageName;
            this.distTags = distTags;
            this.versions = versions;
            this.installedVersions = installedVersions;
        }

        public AgentProviderType getProvider() { return provider; }
        public String getPackageName() { return packageName; }
        public Map<String, String> getDistTags() { return distTags; }
        public List<String> getVersions() { return versions; }
        public List<String> getInstalledVersions() { return installedVersions; }
    }

    public static final class RuntimeStatus {
        private final AgentProviderType provider;
        private final String packageName;
        private final List<String> installedVersions;
        private final String defaultVersion;

        RuntimeStatus(AgentProviderType provider, String packageName,
                      List<String> installedVersions, String defaultVersion) {
            this.provider = provider;
            this.packageName = packageName;
            this.installedVersions = installedVersions;
            this.defaultVersion = defaultVersion;
        }

        public AgentProviderType getProvider() { return provider; }
        public String getPackageName() { return packageName; }
        public List<String> getInstalledVersions() { return installedVersions; }
        public String getDefaultVersion() { return defaultVersion; }
    }

    public static final class InstallJob {
        private final String jobId;
        private final AgentProviderType provider;
        private final String version;
        private volatile String status = "QUEUED";
        private volatile int progress;
        private volatile String message = "等待安装";

        InstallJob(String jobId, AgentProviderType provider, String version) {
            this.jobId = jobId;
            this.provider = provider;
            this.version = version;
        }

        synchronized void update(String status, int progress, String message) {
            this.status = status;
            this.progress = progress;
            this.message = message;
        }

        synchronized void fail(String message) {
            update("FAILED", 100, message == null ? "安装失败" : message);
        }

        synchronized InstallJob snapshot() {
            InstallJob copy = new InstallJob(jobId, provider, version);
            copy.status = status;
            copy.progress = progress;
            copy.message = message;
            return copy;
        }

        public String getJobId() { return jobId; }
        public AgentProviderType getProvider() { return provider; }
        public String getVersion() { return version; }
        public String getStatus() { return status; }
        public int getProgress() { return progress; }
        public String getMessage() { return message; }
    }
}
