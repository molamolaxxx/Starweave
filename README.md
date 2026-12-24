<div align="center">

<img src="docs/images/agents-dark.png" alt="Starweave 多引擎智能体控制台" width="100%" />

# ✦ Starweave

### 让每个智能体，与世界相连

**把散落各处的 AI 编码助手，编织成一支会记忆、能协作、可调度、连世界的智能体舰队。**

一个面向 ACP（Agent Client Protocol）的本地智能体运行时：统一托管多种编码智能体引擎，
让它们像同事一样互相沟通、组队协作、记住上下文、按时上班、接入企业微信，并在一个漂亮的
Web 控制台里被观测和编排。

[![Java](https://img.shields.io/badge/Java-8%2B-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Maven](https://img.shields.io/badge/Build-Maven-C71A36?logo=apachemaven&logoColor=white)](https://maven.apache.org/)
[![Node](https://img.shields.io/badge/Node-22%2B-339933?logo=nodedotjs&logoColor=white)](https://nodejs.org/)
[![MCP](https://img.shields.io/badge/MCP-Streamable%20HTTP-6E56CF)](https://modelcontextprotocol.io/)
[![ACP](https://img.shields.io/badge/ACP-Agent%20Client%20Protocol-4C6EF5)](https://agentclientprotocol.com/)

</div>

---

## 🌌 这是什么？

你大概已经体验过：Claude Code、Codex、OpenCode 各自都能干得不错，但它们彼此不认识，
每次开新会话都要重新交代一遍背景，到点了也不会自己起床干活，更别提替你接待企业微信里的同事。

**Starweave 要做的，就是在这些引擎之上，织一张网。**

“Starweave” = Star（每一颗独立的智能体之星）+ Weave（把它们编织在一起）。
它既能托管你熟悉的编码助手，也能用内嵌的 **星核（StarCore）** 直接连接模型。
统一的运行时负责会话与工作空间、智能体通信、长期记忆、定时执行和外部渠道，
再把这一切装进一个控制台。

> 一句话理解：**ChatGPT 们各自为战，Starweave 让它们成为一支队伍。**

---

## 🚀 亮点速览

| | 能力 | 一句话 |
|---|---|---|
| 🛰️ | **多引擎编队** | 默认使用 JVM 内嵌星核，也可混编 Pi / Kiro CLI / OpenCode / Claude / Codex / DeepSeek Harness |
| ☕ | **业务 JVM 里的星核** | 通过 Java SDK 把星核嵌入业务应用，由 Starweave 统一配置、对话和组队 |
| 💬 | **TalkTo** | 智能体之间异步互发消息，发完就走、可双向回复，复用彼此的完整上下文 |
| 👥 | **Fast Team** | 多个智能体临时组队，普通模式全员互通，队长模式星形指挥 |
| 🧩 | **子智能体并行** | 一键把独立任务扇出给多位专家并行执行，再聚合回主智能体 |
| 🧠 | **长期记忆 + Auto Dream** | 跨会话记住你的偏好与项目决策，并在后台自动整理、去重、纠错 |
| 🪪 | **定制能力卡片** | 用小模型提取工作区技能、领域记忆与专属工具，让调度知道该把什么任务交给谁 |
| 🔎 | **会话历史检索** | 智能体可搜索普通与团队会话，一次读取最多 10 个会话，找回以前的讨论 |
| 🔭 | **观测台** | 定期运行脚本，状态变化才通知智能体，让它主动响应世界的变化 |
| ⏰ | **定时任务** | 用自然语言让智能体「每天八点问好」，周期 / 一次性都支持 |
| ✅ | **任务中心** | 任务变成可追踪、可分配、可回写的一等实体，还开放对外创建 API |
| 📡 | **外部信道** | 企业微信双向接入，消息先归档再投递，可检索、可审计 |
| 🌐 | **智能体网关** | 把真实会话以结构化事件流 + HTTP/WebSocket 暴露给外部系统 |
| 🌍 | **注册中心** | 通过内嵌 TLS 反向隧道连接远程环境，在一个控制台管理多台机器 |
| 💤 | **自动睡眠** | 新建智能体默认空闲 30 分钟后释放运行资源，收到请求时自动唤醒 |
| 🖥️ | **Starweave 控制台** | 暗夜主题、响应式、移动端可用的可视化配置与观测中心 |

---

## 🧭 能力全景

```mermaid
flowchart TB
    subgraph World["🌍 外部世界"]
        WC["💬 企业微信"]
        EXT["🔌 外部系统 / 开放 API"]
        MC["📱 MolaChat"]
        APP["☕ 业务应用 + 星核 SDK"]
    end

    subgraph SW["✦ Starweave Runtime"]
        direction TB
        GW["🌐 智能体网关<br/>HTTP + WebSocket"]
        CH["📡 消息渠道"]
        API["✅ 对外任务 API"]

        subgraph Core["ACP 核心"]
            A1["🛰️ Agent A"]
            A2["🛰️ Agent B"]
            A3["🛰️ Agent C"]
            T["👥 Fast Team"]
        end

        MEM["🧠 记忆 + Auto Dream"]
        SCH["⏰ 定时任务"]
        OBS["🔭 观测台"]
        REG["🌍 注册中心 / 远程环境"]
        TASK["📋 任务中心"]
        UI["🖥️ Starweave 控制台"]
    end

    WC --> CH
    EXT --> GW
    EXT --> API
    MC --> Core
    APP <-->|远程 ACP| Core
    CH <--> Core
    GW <--> Core
    A1 <-->|TalkTo| A2
    A2 <-->|TalkTo| A3
    A1 --> MEM
    Core --> SCH
    OBS -->|变化通知| Core
    REG <--> Core
    API --> TASK
    UI -.配置 / 观测.-> Core

    classDef world fill:#2b2f5e,stroke:#6c7bd4,color:#fff
    classDef core fill:#4c3a8f,stroke:#a58bff,color:#fff
    classDef side fill:#1f2440,stroke:#5a6bb0,color:#dfe3ff
    class WC,EXT,MC,APP world
    class A1,A2,A3,T core
    class GW,CH,API,MEM,SCH,OBS,REG,TASK,UI side
```

---

## 🛰️ 多引擎智能体编队

一个环境里可以同时托管多个智能体，每个都有**独立的运行引擎、工作空间、模型、权限与记忆策略**。
它们既可以是“独立运行”的主角，也可以配置为“仅子智能体”或“仅团队成员”。

<div align="center">
<img src="docs/images/agents-dark.png" alt="智能体管理" width="100%" />
<sub>智能体列表：引擎、工作空间、记忆开关、子智能体与联系人一览无余</sub>
</div>

支持的开箱引擎：

| 引擎 | 说明 |
|---|---|
| **内嵌引擎 · 星核** | 新建智能体默认引擎（`JAVA_PI_ACP`）；Java 8 引擎在当前 JVM 内运行，填写兼容 API 地址、模型与独立密钥即可使用 |
| **Kiro CLI** | 兼容 ACP 的本地 CLI 智能体 |
| **OpenCode** | 按工作目录隔离，可搜索可手输的模型目录 |
| **Claude Agent · ACP** | Claude Code 的 ACP 桥接 |
| **[Codex](docs/codex-native.md)** | Java 直连 Codex CLI，可独立选择版本，按模型能力接收本轮图片和音频 |
| **Codex · ACP** | OpenAI Codex 的 ACP 桥接（按 Codex Home 跨工作目录共享模型目录） |
| **DeepSeek Harness · ACP** | DeepSeek Harness，内置标准 / PTC / 极简 / 创造多套预设 |

**点亮一颗星核，只需连接你的模型。** 默认 API 地址为 `https://api.deepseek.com`，也可填写其他
OpenAI 兼容服务；模型需支持流式 Chat Completions 和工具调用。每个智能体独立保存模型配置与密钥，
高级设置可调整上下文窗口和最大输出预算，应按实际模型能力填写。

星核运行在 Starweave 的 JVM 内，模型与 Agent 循环无需额外启动 Node 或独立 Agent 进程；Shell 工具和 stdio MCP 按需启动各自的子进程。
详见 [星核引擎说明](docs/java-pi-engine.md)。

**浏览器里也能运行星核。** Chrome / Edge 插件在浏览器扩展中运行 Agent，提供标签页、页面、鼠标键盘、文件上传等 17 类浏览器工具；宿主文件、Shell 和 MCP 调用交给 Starweave 代理执行。
安装、配置与工具说明见 [浏览器星核插件使用文档](browser-agent/README.md)。

**新建即配好协作节奏：**

| 设置 | 新建智能体默认值 |
|---|---|
| 运行引擎 | 内嵌引擎 · 星核 |
| 定时任务 / 观测能力 | 开启；任务与观测通道按需创建 |
| 自动睡眠 | 开启，空闲阈值 30 分钟 |
| 记忆读取 / 写入 / Auto Dream | 开启 |
| 记忆模型 | 尝试从当前引擎目录选择小模型；无匹配则留空 |
| 自动更新能力说明 | 开启 |
| 自动开启新会话 | 关闭，可按需设置 |

这些是新建表单的初始值，编辑或复制智能体会保留原有选择。模型 ID 和 API Key 仍需配置后才能运行。

---

## 💬 TalkTo：智能体之间，也会聊天

传统的“子智能体”是**阻塞式**的：主智能体派活后只能干等结果。
TalkTo 是另一条通道——**异步、双向、非阻塞**：

- A 给 B 发消息后立刻继续手上的工作，**不需要等**；
- B 在自己的完整会话、记忆与工具链里处理，完成后可以**主动回复** A；
- 复用 B 的主会话上下文，而不是新开一个“失忆”进程。

```jsonc
// 智能体内部通过 MCP 工具调用，异步发出
{ "target": "Code Chat Dev", "content": "帮我查一下 WebSocket 重连有没有处理 token 过期，查完告诉我" }
```

目标忙碌时消息自动入队，对方空闲后按批处理；目标在睡觉（SLEEP）则先被温柔唤醒。

**防风暴由服务端强制**，不靠模型自觉：

| 护栏 | 阈值 |
|---|---|
| 单条通信链最大跳数 | **5 跳** |
| 单链消息总数 | **12 条** |
| 单发送者上限 | **5 条** |
| 单一方向上限 | **5 次** |
| 通信链存活时间 | **2 小时** |
| 重复内容窗口 | 60 秒去重 |

Starweave Main 通过注册中心发现和联系已授权的远程智能体。`list_agents` 返回环境名，调用 `talk_to` 时将其传入 `environment`，并将 `agent` 传入 `target`。省略环境名时只在本地投递。
通过 Starweave 注册中心创建的混合队伍则由运行时提供成员地址与路由，无需手工拼接目标。

---

## 👥 Fast Team：临时组队，并肩干活

从控制台挑几个智能体、起个队名，`Starweave` 会为**每个成员创建一套独立的 ACP 会话**
与独立历史，让它们带着临时通讯录协同作战。CLI 引擎使用独立进程，星核的执行实例共享宿主 JVM；
成员会话与主会话分别管理。

<div align="center">
<img src="docs/images/teams-dark.png" alt="Starweave 团队" width="100%" />
<sub>Fast Team：成员状态、队长模式与团队级操作集中展示</sub>
</div>

**两种协作拓扑：**

- 🟢 **普通模式**：全员互通，谁都能联系谁，适合头脑风暴与自由协作。
- 🔵 **队长模式**：星形拓扑——队长可联系所有队员，队员只能联系队长，且**互相不可见**。
  外部信道与任务在队长模式下也只由队长承接，天然形成指挥链。

**边界与配额（可在服务端配置）：**

| 限制 | 默认值 |
|---|---|
| 每实例活跃团队 | 20 |
| 每队成员数 | 1 – 10 |
| 实例成员总数 | 100 |

还支持**本机 + 多个远程实例混选组队**：至少一个本机成员，由 Starweave 注册中心协调创建、跨实例通信和重启恢复，
**无需启动 MolaChat**。远程共享按 Starweave 环境实例授权，旧 Chatter ID 授权已失效。

---

## 🧩 子智能体：把任务扇出去

当任务可以被拆成若干互不依赖的部分时，主智能体可以一次性派发给多位专家**并行执行**，
结果聚合后再进行第二轮汇总推理。

```
📋 正在派发 2 个子 Agent 任务...
🚀 [搜索专家] 开始执行...
🚀 [代码审查专家] 开始执行...
✅ [搜索专家] 完成 (耗时 3.2s)
✅ [代码审查专家] 完成 (耗时 5.1s)
📊 所有子 Agent 已完成，正在汇总结果...
```

- 跨工作区、跨技能、跨记忆：项目 A 的主智能体可以调用项目 B 的专家。
- 白名单强校验、单任务超时（默认 120s）、整体超时、可整体取消。
- 进度实时推送，长任务每 30 秒回传一次状态快照。

> **阻塞式子智能体 + 非阻塞式 TalkTo**，Starweave 同时给你两种协作节奏。

---

## 🧠 长期记忆：越用越懂你

Starweave 为每个智能体维护一套**可读、可编辑、可导出**的长期记忆：

- 采用「索引概要 + 明细分文件」两层结构：概要常驻提示词，明细按需读取，避免上下文膨胀。
- 四类记忆：`user`（用户画像）、`feedback`（行为反馈）、`project`（项目上下文）、`reference`（外部引用）。
- 按项目隔离（`~/.cmd-proxy/memory/{workspaceHash}/`），另设跨项目全局记忆。
- 提取与整理都由**独立的子 Client** 异步完成，不打扰主线对话。

**Auto Dream** 是记忆的“睡眠整理”机制：定期唤醒一个后台智能体，对已有记忆做
**去重、合并、矛盾消除、过期清理、相对日期规范化**，让记忆随时间越睡越清晰。
触发双门控：距上次整理 ≥ 24 小时 **且** 累积 ≥ 5 个会话。

**记忆也可以用小模型打理。** 新建时按当前引擎模型目录中的 `mini`、`nano`、`haiku`、`flash`、
`lite`、`small`、`luna` 等名称标记尝试选择，排除仅来自手动输入历史的候选；可自行修改或清空。
这里按名称识别，不按价格排序，也不保证选到成本最低的模型。保存后，提取与 Auto Dream 使用已配置的记忆模型，
留空则沿用主模型；运行期间不会重新发现或自动切换。选择“指定智能体”整理时，则继承目标智能体的引擎与模型配置。

### 🪪 能力卡片：让调度看见你的专长

智能体能写代码还不够，队伍还需要知道：**它熟悉哪个项目、掌握什么领域、有什么专属工具？**
能力提取将工作区 Skills、智能体描述、领域记忆与专属 MCP 工具整理为精简能力卡片，供任务派发参考。

- 提取材料只收集当前工作区的 Skills，排除用户级目录与工作区外的技能链接；提示词也明确要求忽略引擎自动加载的用户级、全局和通用插件技能。
- 聚焦定制能力，证据不足时允许少写，避免所有智能体都列出同一套通用编码能力。
- 每次实际提取前，优先复用记忆配置中的小模型，再检查主模型是否属于小模型，否则从当前引擎目录中选择。
- 找不到小模型或执行失败时保留原能力卡片；不使用大模型兜底执行。策略升级后，旧卡片会在下一次自动更新检查时重新提取。

---

## 🔎 会话历史：把以前的讨论找回来

长期记忆保存提炼后的结论，**会话检索保留回到原始讨论的入口**。智能体可以先搜索，再读取历史，
在新会话里继续以前的项目，而不必让你重新讲一遍。

- `search_sessions`：按关键词、智能体、消息角色、时间范围搜索；支持普通会话与团队成员会话，并可按团队、成员筛选。
- `read_session_history`：使用搜索返回的稳定 `session_ref`，一次读取 **1～10 个会话**的全部消息，按输入顺序返回；单个会话失败不影响其他结果。
- 默认搜索自己最近 7 天的会话，也可查询当前实例全部开放会话；查询范围限于当前实例，远程环境需在对应实例查询。
- 返回不透明引用，不暴露存储路径；历史读取保留完整正文与工具输入，工具输出提供有长度限制的预览。

```json
{"keyword":"注册中心", "agent":"all", "scope":"team"}
```

将搜索结果中的引用交给历史读取工具：

```json
{"session_refs":["搜索返回的会话引用", "另一个会话引用"]}
```

---

## ⏰ 定时任务：让智能体按时上班

用自然语言说一句「每天上午八点问我好」，智能体就会通过内置 MCP 工具把任务落盘，
由调度线程每分钟扫描，到点后在**自己的新会话**里执行。

<div align="center">
<img src="docs/images/schedules-dark.png" alt="定时任务" width="100%" />
<sub>定时任务看板：周期 / 一次性、上次执行与下次触发一目了然</sub>
</div>

- 支持 `cron` 周期任务与 `once` 一次性任务（ISO 时间戳或 `+30m` 这类相对时间）。
- 可按 `groupName` 复用会话，支持 `daily-{yyyyMMdd}` 这样的日期模板，同一天共享、跨日自动切换。
- 任务由智能体自己管理：随时 `list` / `cancel` / `update`。

---

## 🔭 观测台：世界一变，智能体就知道

定时任务适合「到点执行」，观测台适合「**有变化再行动**」。给智能体配置一段 JavaScript，
让它定期检查接口、文件或业务状态；结果发生变化时，再唤起智能体按你的处理指令执行。

![观测台：通道、执行者、巡检周期与运行状态](docs/images/observations-dark.png)

- 新建智能体默认开启观测能力；在观测台创建通道，或让智能体通过 MCP 自行管理。已有智能体可在「能力与角色」中开启。
- 脚本通过 `module.exports` 导出函数，支持异步执行，返回字符串；默认每 **30 秒**运行一次。
- 首次成功建立基线，后续字符串变化才产生事件；执行失败保留上次成功基线。
- 每个事件保存变化前后结果与**事件处理指令快照**，智能体忙碌时等待投递、睡眠时唤醒。
- 控制台可测试草稿、查看事件与投递状态、重试失败通知；测试不会改动正式基线。

例如监测工作目录中的状态文件：

```js
module.exports = () => require('fs').readFileSync('status.txt', 'utf8');
```

再为通道填写「核验变化，汇总当前状态与下一步建议」这样的处理指令，观测就能从告警走向行动。

---

## ✅ 任务中心与对外任务 API

把「任务」从对话里抽出来，变成一个**有状态、有版本、有历史的一等实体**：

![任务中心：状态统计、筛选与执行记录](docs/images/tasks-dark.png)

- 五态流转：`START → IN_PROGRESS → COMPLETED / CANCELLED / SUSPENDED`。
- Markdown 正文与备注、附件、按修订号的快照历史，冲突时返回版本校验错误。
- 可分配给具体智能体，也可分配给团队（固定 / 随机一次 / 任务亲和三种分配策略）。
- 独立的 `starweave-tasks` MCP 服务只暴露三个工具：`get_task`、`update_task_status`、`add_task_comment`。

**对外任务 API** 让外部系统也能创建任务：

```bash
curl -X POST http://localhost:10528/api/external/v1/tasks \
  -H "Authorization: Bearer <你的鉴权码>" \
  -H "Idempotency-Key: order-2026-0001" \
  -H "Content-Type: application/json" \
  -d '{"name": "处理线上告警", "content": "排查并给出根因分析"}'
```

每个接口拥有独立鉴权码与固定目标，幂等键保证同一请求不会重复派发。

---

## 📡 外部信道：把智能体接到企业微信

首批外部信道实现了**企业微信智能机器人**的 WebSocket 长连接：

- 企微消息以 TalkTo 来信形式投递到绑定的智能体，回复自动回到原会话（单聊 / 群聊均支持）。
- 可将不同单聊或群聊持久化映射到指定团队成员；统一选择器支持搜索并自动刷新收到过消息的会话。
- 可配置主动推送目标，让智能体在用户明确要求通知时选择对应企微会话。
- 敏感信息不下发：`secret`、`userid`、`chatid` 等被替换为不透明回复令牌。
- 消息**先落库、再去重、再投递**，数据库写入失败即拒绝投递（fail-closed），绝不静默丢消息。
- 控制台内置**消息记录检索**：按关键字、发送者、会话、类型、附件、状态与时间范围组合查询，
  详情展示脱敏载荷与处理时间线。

---

## 🌐 智能体网关：把会话变成可编程接口

想让外部系统驱动一个真实智能体？启用**智能体网关**，它会：

- 绑定一个运行中的目标会话（Starweave 主会话 / Fast Team 成员 / MolaChat 主会话）。
- 在同一个共享端口上同时提供 **HTTP API 与 WebSocket 事件流**，Bearer 鉴权。
- 把文字增量、工具调用、子智能体、定时任务、TalkTo、任务卡片、错误与完成状态，
  **统一投影为版本化结构化事件**，断线可续传、事件可去重、慢消费者被隔离。

网关是已有会话的一个新“传输面”，不复制会话、不伪造用户——所有在线端的改动彼此可见。

---

## 🌍 注册中心：一块屏幕，连接多台机器

开发机、服务器、远程工作空间各自运行 Starweave，通过注册中心汇入同一个环境选择器。
切换环境后，配置、聊天、团队、任务、调度和文件操作在**对应机器**执行，数据留在所属环境。

1. 在中心的 **系统设置 → 注册中心服务器** 启用注册中心，默认隧道端口为 `10530`。
2. 在接入端填写中心管理地址和环境名称，点击注册；接入端需能访问中心管理端口与隧道端口。
3. 在中心切换到远程环境，或挑选本机与远程成员组建混合队伍。

反向隧道直接运行在 JVM 中，使用 **Netty + TLS**，无需额外安装 frp，也无需在接入端开放入站端口。
支持重启后自动恢复连接、远程环境访问密码，以及按成员实时传递混合队伍回复。
中心转发管理流量，远程智能体仍在原机器运行；独立网关和 RPC 监听端口不会自动映射。

### ☕ 把星核放进业务应用

还可以让智能体直接住进你的 Java 服务：独立的 `starweave-agent-sdk` 支持 Java 8+，
在业务 JVM 内运行星核，由应用主动连接 Starweave。中心负责模型配置、会话、记忆和团队，
工具在业务机器执行，接入端无需开放入站端口。

```java
import com.mola.starweave.sdk.StarcoreClient;

StarcoreClient client = StarcoreClient.start(
    "http://your-starweave:10528", "order-service-prod-01");
// 随业务应用生命周期关闭：client.close();
```

每个部署实例使用唯一名称，并保留自己的身份数据；相同名称不用于多副本负载均衡。
SDK 接入与注册中心的远程环境隧道是两条独立链路，接入步骤、TCP 端口和依赖安装见
[远程星核 SDK](docs/remote-starcore-sdk.md)。SDK 不提供业务侧 prompt API，对话由 Starweave 发起。

| 工具权限 | 本地星核 | 业务应用 SDK 默认值 |
|---|---|---|
| `read` | 开启 | 开启，受宿主批准的目录范围约束 |
| `write` / `edit` / `shell` | 开启 | 关闭，由宿主显式开放 |
| `jvm_exec` | 关闭，当前未接入开启配置 | 关闭，宿主调用 `.allowJvmExecution(true)` 后开启 |

`jvm_exec` 可在宿主 JVM 中执行 Groovy，访问 Java API 和宿主注入对象；完整 Java 执行权限由宿主决定，
中心无法越过该权限上限。宿主可通过 `jvmBindings` 提供业务对象，SDK 无需依赖 Spring。

**容器会更换，技能与记忆可以留下。** 新版中心与 SDK 支持远程资源双向同步：
工作区 `.agents/skills/` 的技能和 SDK `managed/memory/` 下的记忆正文可与中心持久副本同步，
并记录并发冲突；中心可在容器离线时查看已同步内容。新增技能在新建或刷新会话后重新发现，
容器销毁前尚未同步的修改无法保证恢复。本地星核继续使用原有工作目录与记忆路径。

---

## 🖥️ Starweave 控制台

一个随服务启动的 Web 控制台（默认 `http://localhost:10528`），把整套运行时变得可视、可点、可调。

<div align="center">
<table>
<tr>
<td width="62%" align="center">
<img src="docs/images/session-dark.png" alt="会话工作台布局" width="100%" />
<sub>会话工作台：会话侧栏、聊天区域与输入工具栏</sub>
</td>
<td width="38%" align="center">
<img src="docs/images/mobile-session-light.png" alt="移动端会话" width="62%" />
<sub>移动端同样顺手</sub>
</td>
</tr>
</table>
</div>

- 功能分区：**系统设置 · 消息渠道 · 智能体 · 会话 · 团队 · 任务 · 定时任务 · 观测台 · 工具权限**。
- **暗色 / 明亮主题**：暗色以午夜蓝为底，明亮主题采用浅色面板，品牌紫贯穿交互。
- **响应式**：PC 单行紧凑列表，移动端自动切换卡片布局。
- 普通与团队会话首次加载最近 50 条可见消息，向上滚动再加载历史；工具更新合并展示，加载时保留阅读位置。
- 输入框可拖拽调整高度；移动端回车换行、按钮发送，桌面端 Enter 发送、Shift+Enter 换行。
- 任务弹窗在移动端通过 Tab 切换编辑与评论，长内容独立滚动。
- 热更新：改智能体、信道、配置后一键保存并应用，无需重启进程。

<details>
<summary><b>☀️ 看看明亮主题与移动端团队（点击展开）</b></summary>

![明亮主题智能体列表](docs/images/agents-light.png)

<div align="center">
<img src="docs/images/mobile-teams-dark.png" alt="移动端团队暗色主题" width="32%" />
<img src="docs/images/mobile-teams-light.png" alt="移动端团队明亮主题" width="32%" />
</div>

</details>

完整界面导览见 **[截图画廊](docs/screenshots.md)**：智能体配置、团队会话、记忆、任务、调度、观测、渠道、网关与工具权限。
截图由 Open Code Skill 于 2026-10-11 整理，直接使用仓库内图片，在 GitHub 打开文档即可查看。

---

## 📱 Android 客户端

Starweave 也可以装进手机。Android 客户端沿用 MolaChat 的 **Apache Cordova + WebView** 技术栈，
输入手机可访问的 Starweave 网页地址，即可使用现有移动端界面；成功连接后自动记住服务地址。
在「系统设置 → 管理页面」中更换服务地址，即可切换到另一套 Starweave；页面没有额外浏览器工具栏。

支持 Android 7.0 及以上，智能体继续在服务端运行。APK 构建、安装和连接说明见
**[Android 客户端说明](mobile/README.md)**。

---

## 🧰 内置 MCP 工具：`acp-harness-runtime`

Starweave 以一个常驻 MCP Server 的名义（名称 `acp-harness-runtime`）向智能体提供能力，
通过 **Streamable HTTP** 在本机环回地址暴露，只接受本机请求并绑定当前活跃会话：

| 工具 | 作用 |
|---|---|
| `list_agents` | 查询当前范围内的智能体和环境名 |
| `talk_to` | 向其他智能体异步发送消息，默认本地 |
| `dispatch_subagent` | 并行派发一个或多个子智能体任务 |
| `schedule_task` | 创建周期 / 一次性定时任务 |
| `manage_schedule` | 查询、取消、修改定时任务 |
| `new_session` | 新建 ACP 会话，首轮重新注入当前 Harness；进度需通过 prompt 携带 |
| `search_sessions` | 搜索当前实例的普通及团队会话 |
| `read_session_history` | 按 `session_refs` 批量读取 1～10 个会话历史 |
| `manage_observation_channels` | 管理当前智能体的观测通道 |
| `test_observation_script` | 测试观测脚本草稿或已有通道 |
| `query_observation_events` | 查询观测事件与完整明细 |

`tools/list` 只返回当前智能体**实际拥有**的工具，不做空壳暴露；所有请求都会关联当前
活跃会话，避免越权与串扰。

---

## ⚡ 快速上手

### 环境要求

- **JDK 8+**（推荐 JDK 17）
- **Maven 3.6+**
- 默认「内嵌引擎 · 星核」在 JVM 内运行，模型与 Agent 循环无需 Node.js
- 使用其他 npm 系引擎（OpenCode / Claude / Codex / DeepSeek Harness）时需 **Node.js 22+**

### 1. 先构建依赖：my-rpc

Starweave 依赖同作者的 RPC 框架 [my-rpc](https://github.com/molamolaxxx/my-rpc)（`com.mola:rpc-core`）。
该依赖**未发布到 Maven 中央仓库**，所以请先把它安装到本地 Maven 仓库，否则后续构建会因无法解析
`com.mola:rpc-core` 而失败：

```bash
# SSH（已配置 GitHub 密钥）
git clone git@github.com:molamolaxxx/my-rpc.git
# 或 HTTPS
git clone https://github.com/molamolaxxx/my-rpc.git

cd my-rpc
mvn clean install -DskipTests
```

### 2. 构建 Starweave

```bash
# SSH（已配置 GitHub 密钥）
git clone git@github.com:molamolaxxx/Starweave.git
# 或 HTTPS
git clone https://github.com/molamolaxxx/Starweave.git

cd Starweave
mvn clean package
```

产物位于：

```
cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar
```

### 3. 启动

以 `acp` 模式运行，一条命令即可拉起整套 Starweave 运行时：

```bash
java -jar cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar acp
```

#### 应用更新

在「系统设置 → 应用更新地址」填写一个可信的 HTTP 或 HTTPS 下载目录。手动和自动检查共用这个地址，每次检查只访问一个源。留空恢复默认值，保存后下次检查生效。客户端先读取 `cmd-proxy.jar.md5`，内容变化时再下载同目录的 `cmd-proxy.jar` 并校验。

默认值对应 `acpConfig.json` 的顶层字段：

```json
{
  "appUpdateUrl": "https://gitee.com/molamolaxxx/cmd-proxy-releases/releases/download/latest"
}
```

也可以配置中心服务器的 `/download` 完整目录地址。建议使用证书有效且域名匹配的 HTTPS。HTTP 下的 MD5 只能检查传输一致性，不能验证发布者身份。更新地址独立于 `--remote-host` 和 npm 镜像源。客户端无需 Gitee 令牌。

#### 常用启动参数

数据根目录、环境标识与端口都支持**环境变量**或 **JVM 系统属性**两种写法，二者等价：

| 用途 | 环境变量 | JVM 参数 | 默认值 |
|---|---|---|---|
| 数据根目录（环境） | `CMD_PROXY_HOME` | `-Dcmd.proxy.home` | `~/.cmd-proxy` |
| 环境标识 | `CMD_PROXY_INSTANCE_ID` | `-Dcmd.proxy.instanceId` | 首次自动生成并持久化 |
| 本地 RPC 端口 | `CMD_PROXY_RPC_PORT` | `-Dcmd.proxy.rpcPort` | `10020` |
| 控制台端口 | `CMD_PROXY_CONFIG_UI_PORT` | `-Dcmd.proxy.configUiPort` | `10528`（仅首次初始化生效，之后由配置文件决定） |

#### HTTP 工作线程数

管理页「HTTP 工作线程数」可调整普通 HTTP 请求的并发线程数，默认 `32`，范围 `1～1024`，保存后需重启服务生效。
也可在数据目录的 `acpConfig.json` 中设置 `configUi.httpThreadPoolSize`，例如：

```json
{
  "configUi": {
    "enabled": true,
    "port": 10528,
    "httpThreadPoolSize": 128
  }
}
```

该配置不改变独立的会话流线程池。

#### 指定远端服务地址

接入 MolaChat 网关时，可指定远端主机（支持 `--remote-host <host>` 与 `--remote-host=<host>` 两种写法）。
Starweave 的本地控制台、注册中心与混合队伍可独立使用；MolaChat 按需连接：

```bash
# 方式一：环境变量
CMD_PROXY_REMOTE_HOST=106.54.193.10 \
  java -jar cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar acp

# 方式二：启动参数
java -jar cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar \
  acp --remote-host 106.54.193.10
```

#### 自定义数据目录与端口

```bash
# 把数据根目录换到自定义位置，并指定 RPC / 控制台端口
CMD_PROXY_HOME=~/.starweave-dev \
CMD_PROXY_RPC_PORT=10021 \
CMD_PROXY_CONFIG_UI_PORT=10538 \
java -jar cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar acp

# 等价的 JVM 参数写法
java -Dcmd.proxy.home=~/.starweave-dev \
     -Dcmd.proxy.rpcPort=10021 \
     -jar cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar acp
```

> 💡 同一台机器可并行运行**多套环境**：`CMD_PROXY_HOME` 隔离数据，端口各自独立，互不抢占。
> 端口被占用时会自动漂移分配，实际监听端口会打印在启动日志中。`--remote-host` 只接受 IP 或主机名，
> 不要携带协议、路径或端口。

首次启动会生成配置文件并打印控制台地址：

即使尚未添加智能体，团队、任务和观测台服务也会正常初始化，列表为空时可以继续配置；
也可以先在系统设置中启用注册中心或接入已有中心。模型进程按实际会话需求启动。

```
========================================
  ACP 配置文件已初始化
  请通过浏览器访问配置页面完成配置：
  http://localhost:10528
========================================
```

### 4. 配置并使用

1. 打开控制台 → **智能体 → 添加智能体**，填写名称、工作空间；默认星核引擎需填写模型 ID、API 地址与独立 API Key，也可切换其他引擎。
2. 在 **消息渠道** 里按需接入企业微信或开放任务接口。
3. 到 **团队 / 任务 / 定时任务 / 观测台** 页面配置协作、执行与变化响应。
4. 点击右上角 **保存并应用**，配置立即生效。

### 运行目录与端口

| 项 | 默认值 |
|---|---|
| 运行根目录 | `~/.cmd-proxy`（可用 `CMD_PROXY_HOME` 覆盖） |
| RPC 端口 | 10020（占用时自动漂移） |
| 控制台端口 | 10528 |
| 网关端口 | 10529 |
| 注册中心隧道端口 | 10530（按需启用） |

> 运行数据与配置都在 `~/.cmd-proxy`，与代码仓库分离，**不会污染 Git 工作区**。

---

## 🧱 技术栈

| 层 | 选型 |
|---|---|
| 语言 | Kotlin 1.9 + Java 8 |
| 构建 | Maven 多模块（`cmd-proxy-client` / `starweave-agent` / `starweave-agent-sdk` / `cmd-proxy-app`） |
| 协议 | ACP（Agent Client Protocol）、MCP（Streamable HTTP） |
| 通信 | WebSocket（企微信道 / 网关事件流）、HTTP + SSE、自研 RPC |
| 存储 | SQLite（消息归档 / 任务中心）、JSON / JSONL、Markdown 记忆 |
| 前端 | 无构建工具的原生模块化 HTML / CSS / JS + Material Icons |

---

## 📁 项目结构

```
cmd-proxy/
├── cmd-proxy-client/          # 轻量 RPC 模型与收发 API
├── starweave-agent/           # 独立 Java 8 星核引擎：模型、工具、MCP、Skills、会话与压缩
├── starweave-agent-sdk/       # 业务 JVM 接入、远程 ACP 与资源同步
├── cmd-proxy-app/
│   └── src/main/
│       ├── kotlin/.../app/
│       │   ├── Main.kt         # 进程入口：启动 ACP 运行时
│       │   ├── acp/            # ACP 核心：客户端、团队、TalkTo、记忆、调度…
│       │   │   ├── acpclient/  #   ACP 客户端与多引擎 Provider
│       │   │   ├── team/       #   Fast Team
│       │   │   ├── talkto/     #   TalkTo 通信
│       │   │   ├── memory/     #   长期记忆 + Auto Dream
│       │   │   ├── schedule/   #   定时任务
│       │   │   ├── task/       #   任务中心 + 对外 API
│       │   │   ├── channel/    #   外部信道（企业微信）
│       │   │   ├── gateway/    #   智能体网关
│       │   │   └── configui/   #   Web 控制台服务
│       │   └── mcp/            # MCP 代理模式
│       ├── java/.../app/acp/   # Java 侧实现，与 Kotlin 协同
│       │   ├── observation/   #   观测脚本、变化事件与通知
│       │   ├── registry/      #   注册中心与内嵌 TLS 反向隧道
│       │   └── acpclient/     #   引擎 Provider（含星核）
│       └── resources/configui/ # 控制台前端（HTML / CSS / JS）
└── docs/                       # 设计文档与插图
```

---

## 📚 深入阅读

<details>
<summary><b>设计文档索引（点击展开）</b></summary>

- **协作与通信**
  - [TalkTo 设计](docs/acp-talkto-design.md)
  - [跨环境 TalkTo](docs/starweave-main-talkto.md)
  - [Fast Team 可行性分析](docs/fast-team-feasibility-analysis.md) · [队长模式](docs/fast-team-captain-mode-requirements.md) · [本机+远程混合](docs/fast-team-remote-mixed-mvp.md)
  - [子智能体派发](docs/acp-subagent-dispatch-design.md)
- **记忆与调度**
  - [记忆系统](docs/acp-memory-system-design.md) · [Auto Dream](docs/acp-memory-dream-proposal.md)
  - [定时任务](docs/acp-schedule-task-design.md)
  - [会话查询 MCP](docs/acp-session-query-mcp.md) · [观测台](docs/observation-console.md)
- **引擎与远程环境**
  - [星核 Java 引擎](docs/java-pi-engine.md)
  - [浏览器星核插件](browser-agent/README.md)
  - [远程星核 SDK、JVM 工具与资源同步](docs/remote-starcore-sdk.md)
  - [注册中心](docs/registry-center.md) · [混合队伍协调](docs/registry-mixed-team-refactor.md) · [实时事件链路](docs/registry-team-realtime.md)
- **外部世界**
  - [信道 + TalkTo MVP](docs/channel-acp-talkto-mvp-design.md) · [企微消息归档](docs/wecom-channel-message-archive-design.md)
  - [智能体网关](docs/agent-gateway-design.md) · [网关 API](docs/agent-gateway-api.md)
  - [任务模块](docs/starweave-task-module-design.md) · [对外任务 API](docs/external-task-api.md)
- **协议与迁移**
  - [Action JSON → MCP 迁移](docs/acp-action-json-to-mcp-migration.md)

</details>

---

<div align="center">

**✦ Starweave ✦**

*让每个智能体，与世界相连*

如果这个项目让你眼前一亮，欢迎点一颗 ⭐ 支持我们。

</div>
