---
name: cmd-proxy-center-deploy
description: Build the current cmd-proxy workspace and deploy it to the Starweave center node. Use for center releases, updating the public JAR and MCP ZIP, or verifying the center and its connected environments immediately after a release.
---

# 部署 Starweave 中心节点

从仓库当前工作区构建，包含用户已有的未提交改动。保留用户的源码编辑。发布前核对部署目标和构建范围。

```bash
.agents/skills/cmd-proxy-center-deploy/scripts/deploy-center.sh
```

- 默认目标为 `mola@106.54.193.10`，中心入口为 `http://106.54.193.10:10528/`。脚本使用 SSH 配置或密钥，也支持调用方通过环境提供 `SSHPASS`。凭据留在环境中，读取旧构建脚本时也应避免输出其内容。
- 构建默认执行 `mvn clean package -DskipTests=true`。用户要求运行全量测试时传入 `--run-tests`。指定 `--build-only` 可在本地验证打包流程，结束后清理制品暂存目录。
- 脚本先完整上传并准备目标文件，再停止中心、原子切换运行 JAR，复用刚停止进程的 Java 路径及启动参数。确认中心自身和原在线实例恢复后，再切换公网 JAR、MCP ZIP 和 MD5。仅更新中心运行包时传入 `--center-only`。
- 验收检查运行进程、中心 API 及原在线实例。上传暂存目录用完即清理。按当前发布约定，无需下载制品回拉校验，也无需保存本地或中心的发布副本及旧包。
- 启动或在线检查失败时，脚本会报出阶段和日志路径。查看该次中心日志后决定是否修复并重新部署。中心尚未恢复时，公网制品保持原版。

`deploy-center.sh --help` 列出配置项。`build-release.sh` 负责将标准制品打入临时目录，`activate-release.sh` 由发布入口上传后在中心执行。

## 双源发布

完整发布需要本地 Python 3 和 requests，默认从当前用户的 `~/.config/cmd-proxy/gitee-token` 读取令牌（目录 0700、文件 0600）。可用环境变量 `GITEE_TOKEN` 临时覆盖。令牌须能查询当前用户并管理 `molamolaxxx/cmd-proxy-releases` 的发行版与附件。通过本机密钥管理或 CI 注入，不要把令牌写入项目、命令参数、客户端配置或日志。`--build-only` 和 `--center-only` 均跳过 Gitee。

构建后预检仓库、登录身份、包大小和 MD5。中心验收和公网文件切换成功后，脚本用同一构建产物更新 Gitee 的固定标签 `latest`，先替换 `cmd-proxy.jar`，再替换 `cmd-proxy.jar.md5`。首次迁移成功后删除已知的手工发行版 `v2026.12.17`（ID 1479700），不清理其他仓库内容。MCP ZIP 和一键安装脚本 `install-cmd-proxy.sh` 仅在中心发布。安装脚本默认从 Gitee 下载 JAR 与 MD5，可用 `CMD_PROXY_DOWNLOAD_URL` 覆盖下载目录。

两个站点之间没有原子切换。若中心已发布而 Gitee 失败，脚本返回非零，不能报告双源成功。更正权限或网络问题后，可将中心当前公网目录中的 JAR 和 MD5 通过 SSH 取到本地临时目录，使用以下命令补发同一版本，完成后清理临时目录。无需重启中心。

```bash
python3 .agents/skills/cmd-proxy-center-deploy/scripts/publish_gitee.py "$stage"
```

Gitee 同名附件需要先删后传，替换期间可能短暂不可用。旧 MD5 与新 JAR 不匹配时客户端会放弃替换，下一次检查会重试。
