package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.memory.model.MemoryEntry;
import java.util.*;
import java.util.regex.*;

/** Per-index lexicon. Never loads a global dictionary or shares terms across workspaces. */
final class MemoryTokenizer {
    private static final Pattern RUN = Pattern.compile("[\\p{IsHan}]+|[a-zA-Z0-9_]+(?:[./-][a-zA-Z0-9_]+)*+");
    private static final Pattern PART = Pattern.compile("[_./-]|(?<=[a-z])(?=[A-Z])");
    private static final Set<String> STOP = words(
            "这个 那个 一下 怎么 如何 什么 现在 目前 应该 可以 帮我 请你 进行 一些 相关 是否 比较 然后 进一步 哪些 "
            + "为什么 请问 需要 这个问题 一起 我们 你的 我的 时候 还有 一次 执行 的是 示意 以及 通过 再次 为了 反馈 "
            + "问题 用户 优先 多少 几条 关于 能否 已经 其中 到底 你看 你好 谢谢 收到 the and for with "
            + "from to of is an it in on no");
    private static final Set<String> GENERAL = words(
            "自动 后台 系统 会话 智能体 配置 使用 支持 当前 任务 失败 成功 处理 修复 优化 模型 刷新 检查 更新 历史 "
            + "服务 操作 规则 设置 功能 说明 方法 原生 时间 实例 恢复 列表 版本 相关 执行 错误 原因 进行 结果 测试 "
            + "问题 消息 发送 开启 关闭 分析 方案 逻辑 接口 数据 状态 新建 内容 运行 默认 输入 控制 记录 方式 管理 "
            + "确认 信息 agent id");
    private static Set<String> words(String text) { return new HashSet<>(Arrays.asList(text.split(" "))); }
    // Aliases add a searchable concept while retaining the literal bigrams.
    private static final Map<String, String> ALIASES = new HashMap<>();
    static {
        ALIASES.put("发版", "部署");
        ALIASES.put("发布新版", "部署");
        ALIASES.put("软件发布", "部署");
        ALIASES.put("重名", "同名");
        ALIASES.put("下线", "离线");
        ALIASES.put("掉线", "断线");
        ALIASES.put("卡顿", "延迟");
        ALIASES.put("正中间", "居中");
        ALIASES.put("群里", "群聊");
        ALIASES.put("私信", "私聊");
        ALIASES.put("清单", "列表");
        ALIASES.put("在线环境", "在线实例");
        ALIASES.put("环境在线", "在线实例");
        ALIASES.put("实例在线", "在线实例");
    }
    private final Set<String> dictionary = words(
            "签名 证书 密钥 令牌 容器 端口 域名 租约 事务 备份 快照 "
            + "记忆 召回 召回率 相关性 分词 上下文 持久化 白名单 部署 构建 工具 权限 授权 浏览器 代理 隧道 超时 重启 "
            + "断线 重连 排序 活跃 跨实例 中心 安装 脚本 接管 离线 同名 预览 交接 身份 编辑 删除 访问 登录 通知 注册 "
            + "并发 请求 连接 同步 附件 缓存 搜索 索引 迁移 发布 验收 推送 回执 触发 渠道 交互 桌面 安全 手机 终端 "
            + "副本 路由 清理 延迟 排队 主题 重复 回滚 统计 首轮 增量 预算 过滤");
    private static final int MAX_WORD = 16;
    private final Map<Character, Integer> lengths = new HashMap<>();

    MemoryTokenizer(List<MemoryEntry> entries) {
        dictionary.addAll(ALIASES.keySet());
        dictionary.addAll(ALIASES.values());
        dictionary.addAll(STOP);
        dictionary.addAll(GENERAL);
        for (MemoryEntry e : entries) {
            learn(e.getTitle());
            if (e.getTags() != null) for (String tag : e.getTags()) learn(tag);
        }
        for (String term : dictionary) {
            if (term.length() > 2 && han(term)) {
                lengths.merge(term.charAt(0), 1 << term.length(), (a, b) -> a | b);
            }
        }
    }

    private void learn(String text) {
        if (text == null) return;
        Matcher m = RUN.matcher(text);
        while (m.find()) {
            String word = m.group();
            if (han(word) && word.length() >= 2 && word.length() <= MAX_WORD) dictionary.add(word);
        }
    }

    static boolean han(String s) { return Character.UnicodeScript.of(s.codePointAt(0)) == Character.UnicodeScript.HAN; }
    static boolean general(String word) {
        if (GENERAL.contains(word)) return true;
        for (int i=0; i<word.length(); i++) if (!Character.isDigit(word.charAt(i))) return false;
        return true;
    }

    // Whole terms, constituents and low-confidence overlapping pairs use the same posting.
    // Repeated paths through the lexicon never multiply a token's score.
    Map<String, Double> terms(String text) {
        Map<String, Double> terms = new HashMap<>();
        if (text == null) return terms;
        Matcher m = RUN.matcher(text);
        while (m.find()) {
            String run = m.group();
            if (!han(run)) {
                put(terms, run, 1);
                for (String part : PART.split(run)) if (part.length() >= 3) put(terms, part, .2);
                continue;
            }
            for (int i = 0; i + 1 < run.length(); i++) {
                String pair = run.substring(i, i + 2);
                put(terms, pair, dictionary.contains(pair) ? .8 : .2);
                // Probe only lengths present for this prefix. Keep shorter constituents too.
                int mask = lengths.getOrDefault(run.charAt(i), 0);
                while (mask != 0) {
                    int length = Integer.numberOfTrailingZeros(mask);
                    if (i + length > run.length()) break;
                    String word = run.substring(i, i + length);
                    if (dictionary.contains(word)) put(terms, word, 1);
                    mask &= mask - 1;
                }
            }
        }
        return terms;
    }

    private static void put(Map<String, Double> result, String raw, double weight) {
        String word = raw.toLowerCase(Locale.ROOT);
        if (word.length() >= 2 && !STOP.contains(word)) result.merge(word, weight, Math::max);
        String alias = ALIASES.get(word);
        if (alias != null) result.merge(alias, weight, Math::max);
    }
}
