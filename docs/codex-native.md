# Codex CLI 直连

在智能体配置中，选择「Codex」可由 Java 直接启动所选版本的 `codex app-server`。原有「Codex · ACP」继续使用 `@agentclientprotocol/codex-acp`。切换时请分别选择版本，两个版本号彼此独立。

## 配置示例

```json
{
  "agentProvider": "CODEX",
  "providerVersion": "0.177.1",
  "model": "gpt-6.3-astra[medium]",
  "codexHome": "~/.codex",
  "permissionPolicy": "REJECT"
}
```

- 固定版本可通过「安装 / 更新」安装。npm 用于下载发行包，托管版本直接执行平台二进制。版本目录为 `~/.cmd-proxy/runtimes/providers/codex/<版本>`。缓存清理和运行锁服从现有 Provider 管理器。
- 留空表示跟随 latest，首次使用需要等待后台准备完成。选择「系统 PATH」时，宿主机须能找到 codex 或 codex.exe。该模式下版本由宿主机管理。
- 「测试 CLI 连接」执行本机初始化、账户类型查询和模型枚举。它不会发送推理请求，无法保证账户额度或真实 API 可用。
- 可复用已登录的 Codex Home。首次登录可用对应 CLI 的 `codex login` 命令。显式填写的 API Key 以临时凭据传给独立进程，不覆盖共享的 Codex 登录文件。智能体配置中的 Key 仍由原有配置系统保存。
- 新建直连智能体默认在工作区内写入并拒绝审批请求，包括需要审批的 MCP 调用。在配置界面编辑已有「Codex · ACP」智能体并切换为直连时，如果没有显式权限配置，会预选原有的「完全访问」。保存前可改选其他策略。选择「自动批准单次请求」会自动批准每次收到的命令、文件变更及无需填写字段的 MCP 审批。选择「完全访问」将开启 danger-full-access，执行工具可能访问工作区之外的文件。
- 模型选项根据 CLI 的 `model/list` 生成，推理强度可以附在模型名后的方括号中。仅本轮附件会作为原生输入，历史路径继续按原有方式显示。CLI 未声明相应模型能力时，保留文件路径并在提示中注明降级。

## 会话和诊断

修改智能体模型并应用配置时，仍会重启 Codex CLI。恢复原会话时优先使用当前指定的模型。清空模型后，直连引擎通过 `config/read` 读取当前工作目录的有效默认模型。若未配置模型，则使用 `model/list` 中标为默认的模型。两者均不可用时会提示指定模型，原历史保留。

保持相同的 Codex Home、工作目录和会话 ID，结束原进程的活动轮次后再切换。恢复失败时保留原会话并报告错误。使用者可以重试或显式新建。不要让两个进程同时写入一个 thread。

内部仍使用 AcpClient 现有消息接口。CodexAppServerTransport 在 JVM 内转换请求，CodexRpc 通过标准输入输出和 CLI 通信。协议响应按 ID 配对，反向审批请求由独立读取线程处理。需要填写字段的 MCP 表单会取消，requestUserInput 会返回空回答。上层保持原有排队策略。分支、查询、追加输入和压缩的协议入口不等同于新增前端操作按钮。

排查音频时先检查实际选择的 CLI 版本和模型能力，再看当前 turn 的输入类型。模型返回的自然语言描述不能证明音频是否传递成功。测试可在隔离的 CODEX_HOME 中使用本地 Responses 服务，对 input_audio 的字节进行比对。

## 回归测试

```bash
mvn -pl cmd-proxy-app -am -Dtest='ConfigUiLayoutContractTest,Codex*,AudioPromptTest,NpmProviderRuntimeManagerTest,AbstractAcpClient*,AcpClient*,AcpPermissionPolicyTest,AgentModelCatalogTest,ChannelInboundDeliveryTest,McpConfigLoaderTest,MemoryAcpClient*,AcpLaunchConcurrencyGuardTest,CmdProxyToolCardSuppressionTest' -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false package
node --test scripts/test/agent-defaults.test.mjs
```


## 与 Codex · ACP 对照验证

在仓库根目录运行以下命令。需要已安装对应的托管版本、本地模型目录缓存、JDK 和 Python 3。浏览器用例需要 Playwright，可用 CHROME_BIN 指定 Chromium 可执行文件。

```bash
jar=$(echo cmd-proxy-app/target/*-jar-with-dependencies.jar)
python3 scripts/test/codex/clients.py "$jar" CODEX 0.177.1 --cross-version 2.14.0
python3 scripts/test/codex/clients.py "$jar" CODEX 0.176.1
python3 scripts/test/codex/clients.py "$jar" CODEX_ACP 2.14.0
node scripts/test/codex/ui.cjs
```

测试在临时目录启动真实客户端和 CLI，以本地 Responses 服务提供确定的模型输出。主会话在新建和唤醒后分别调用外部 HTTP MCP、宿主 `list_agents` 和终端命令。测试检查工具事件配对、工具输出回传、上下文用量、取消后续聊、重启后显式切换模型及清空后恢复默认模型、记忆会话恢复、能力反思和子智能体。直连额外检查图片输入和 WAV 字节。后台标题请求与主会话分开统计。

cmd-proxy 从本地历史恢复界面，静默消费旧适配器的回放。直连通过 `thread/resume` 恢复推理上下文，不重复发送历史卡片。工具调用若在中断或进程退出时缺少结束事件，直连会把未结束的卡片标成失败。原生子智能体活动只显示为工具卡片，独立子线程的回复不会拼入主会话正文。

测试使用本地响应，无法验证线上账号额度、远端模型实际理解音频的效果或外部渠道投递。
