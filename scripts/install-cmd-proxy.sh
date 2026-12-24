#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "用法: bash install-cmd-proxy.sh <中心地址> <namespace>"
    echo "中心地址支持 host:port 或 http(s)://host:port。"
    echo "namespace 支持字母、数字、点、下划线和连字符，须以字母或数字开头。"
    echo "首次安装会配置星核 Agent。请通过 CMD_PROXY_API_KEY 提供密钥，或在终端按提示输入。"
    echo "默认从 Gitee 下载应用，可用 CMD_PROXY_DOWNLOAD_URL 指定其他 HTTP/HTTPS 下载目录。"
    echo "可用 CMD_PROXY_API_BASE_URL 和 CMD_PROXY_MODEL 覆盖默认 API 地址和模型。"
}

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

if [[ ${1:-} == --help ]]; then
    usage
    exit 0
fi
if [[ $# != 2 ]]; then
    usage >&2
    exit 2
fi

center_url=$1
namespace=$2
[[ $namespace =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]{0,119}$ ]] || fail "namespace 格式无效。"
for dependency in java curl flock md5sum nohup; do
    command -v "$dependency" >/dev/null || fail "缺少命令: $dependency"
done

center_url=${center_url#"${center_url%%[![:space:]]*}"}
center_url=${center_url%"${center_url##*[![:space:]]}"}
[[ $center_url == *://* ]] || center_url=http://$center_url
center_pattern='^https?://([A-Za-z0-9.-]+|\[[0-9A-Fa-f:.]+\])(:([0-9]{1,5}))?/?$'
[[ $center_url =~ $center_pattern ]] ||
    fail "中心地址格式无效，请填写 host:port 或 http(s)://host:port。"
center_port=${BASH_REMATCH[3]}
[[ -z $center_port ]] || ((10#$center_port > 0 && 10#$center_port <= 65535)) ||
    fail "中心端口必须在 1 到 65535 之间。"
center_url=${center_url%/}

umask 077
install_dir=${HOME:?HOME 未设置}/cmd-proxy/$namespace
mkdir -p -- "$install_dir/data/registry"
cd -- "$install_dir"

# Java 进程继承锁，防止重复运行脚本时替换正在使用的 JAR。
exec 9>.install.lock
flock -n 9 || fail "此 namespace 已在安装或运行: $install_dir"

installer_api_key=${CMD_PROXY_API_KEY-}
unset CMD_PROXY_API_KEY

jar_tmp=
acp_tmp=
registry_tmp=
trap 'rm -f -- "$jar_tmp" "$acp_tmp" "$registry_tmp"' EXIT
download_dir=${CMD_PROXY_DOWNLOAD_URL:-https://gitee.com/molamolaxxx/cmd-proxy-releases/releases/download/latest}
download_dir=${download_dir%/}
jar_tmp=$(mktemp .cmd-proxy.jar.XXXXXXXX)
curl_args=(--fail --silent --show-error --location --proto '=http,https'
    --connect-timeout 15 --retry 3)
if [[ ${download_dir,,} == https://* ]]; then
    curl_args+=(--proto-redir '=https')
fi
printf '下载 cmd-proxy.jar 到 %s\n' "$install_dir"
expected_md5=$(curl "${curl_args[@]}" --max-time 60 "$download_dir/cmd-proxy.jar.md5")
[[ $expected_md5 =~ ^[[:xdigit:]]{32}$ ]] || fail "下载站返回的 JAR MD5 格式无效。"
curl "${curl_args[@]}" --max-time 900 --output "$jar_tmp" "$download_dir/cmd-proxy.jar"
printf '%s  %s\n' "${expected_md5,,}" "$jar_tmp" | md5sum --check --status ||
    fail "JAR 下载校验失败，请重试。"

# 复用发布 JAR 内置的 Groovy 和 JSON 解析器，在同目录暂存配置。
acp_tmp=$(mktemp data/.acpConfig.json.XXXXXXXX)
registry_tmp=$(mktemp data/registry/.config.json.XXXXXXXX)
installer_config=$(cat <<'GROOVY'
import groovy.json.JsonException
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

Map readConfig(File file) {
    String content = file.exists() ? file.getText('UTF-8').trim() : ''
    if (!content) return [:]
    try {
        def value = new JsonSlurper().setCheckDates(false).parseText(content)
        if (value instanceof Map) return value
    } catch (JsonException ignored) {
        // 解析器的出错片段可能包含配置中的密钥。
    }
    throw new IllegalArgumentException("配置文件必须是有效的 JSON 对象：${file.path}")
}

void writeConfig(File file, Map config) {
    file.setText(JsonOutput.prettyPrint(JsonOutput.toJson(config)) + '\n', 'UTF-8')
}

String modelBaseUrl() {
    String value = System.getenv('CMD_PROXY_API_BASE_URL')
    value = (value == null ? 'https://llm-lab.mcd.ai/v1' : value).trim()
    URI url = null
    try {
        url = new URI(value)
    } catch (URISyntaxException ignored) {
        // 下方统一提示格式错误。
    }
    if (url == null || !(url.scheme in ['http', 'https']) || !url.host ||
            url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null ||
            url.port == 0 || url.port > 65535) {
        throw new IllegalArgumentException('CMD_PROXY_API_BASE_URL 必须是 HTTP/HTTPS API 地址。')
    }
    return value
}

String readApiKey() {
    String key = System.getenv('CMD_PROXY_API_KEY')?.trim()
    if (!key) {
        def terminal = System.console()
        if (terminal == null) throw new IllegalArgumentException('首次安装请设置 CMD_PROXY_API_KEY。')
        char[] input = terminal.readPassword('星核 API Key：')
        key = input == null ? '' : new String(input).trim()
    }
    if (!key || key == '********' || (key =~ /\s/)) {
        throw new IllegalArgumentException('星核 API Key 格式无效。')
    }
    return key
}

try {
    String center = args[0]
    String namespace = args[1]
    Map acp = readConfig(new File('data/acpConfig.json'))
    Map registry = readConfig(new File('data/registry/config.json'))
    def robots = acp.containsKey('robots') ? acp.robots : []
    if (!(robots instanceof List) || robots.any { !(it instanceof Map) }) {
        throw new IllegalArgumentException('acpConfig.json 中的 robots 必须是 Agent 数组。')
    }
    String name = namespace + '-starcore'
    Map existing = robots.find { it.name == name }
    if (existing != null && existing.agentProvider != 'JAVA_PI_ACP') {
        throw new IllegalArgumentException('星核 Agent 名称与已有 Agent 冲突：' + name)
    }
    if (existing == null) {
        String baseUrl = modelBaseUrl()
        String model = System.getenv('CMD_PROXY_MODEL')
        model = (model == null ? 'mcd/deepseek-v4.1-flash' : model).trim()
        if (!model) throw new IllegalArgumentException('CMD_PROXY_MODEL 不能为空。')
        robots.add([
            name: name,
            enabled: true,
            agentProvider: 'JAVA_PI_ACP',
            abilityAutoRefresh: false,
            workDir: new File('workspace').canonicalPath,
            model: model,
            embeddedPi: [baseUrl: baseUrl, apiKey: readApiKey(), contextWindow: 262144, maxTokens: 16192]
        ])
        acp.robots = robots
        writeConfig(new File(args[2]), acp)
    }
    if (!registry.containsKey('nodeId')) registry.nodeId = UUID.randomUUID().toString()
    registry.putAll([clientEnabled: true, centerUrl: center, displayName: namespace])
    writeConfig(new File(args[3]), registry)
} catch (IllegalArgumentException | IOException error) {
    System.err.println(error.message)
    System.exit(1)
}
GROOVY
)
# Groovy 3.0.6 的 ASM 无法读取 Java 17 字节码，安装配置脚本改用类加载器解析。
CMD_PROXY_API_KEY=$installer_api_key java -Dfile.encoding=UTF-8 -cp "$jar_tmp" groovy.ui.GroovyMain \
    --disableopt=asmResolving -e "$installer_config" "$center_url" "$namespace" "$acp_tmp" "$registry_tmp"
unset installer_api_key

if [[ -s $acp_tmp ]]; then
    mkdir -p -- workspace
    mv -f -- "$acp_tmp" data/acpConfig.json
fi
mv -f -- "$registry_tmp" data/registry/config.json
mv -f -- "$jar_tmp" cmd-proxy.jar

export CMD_PROXY_HOME="$install_dir/data"
export CMD_PROXY_INSTANCE_ID="$namespace"
nohup java -jar "$install_dir/cmd-proxy.jar" acp >>cmd-proxy.log 2>&1 </dev/null &
java_pid=$!
sleep 2
kill -0 "$java_pid" 2>/dev/null || fail "cmd-proxy 启动失败，查看 $install_dir/cmd-proxy.log"
printf '%s\n' "$java_pid" > cmd-proxy.pid
printf 'cmd-proxy 已启动，PID %s，中心 %s，日志 %s\n' "$java_pid" "$center_url" "$install_dir/cmd-proxy.log"
