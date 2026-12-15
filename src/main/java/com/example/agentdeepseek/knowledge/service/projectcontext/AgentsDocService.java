package com.example.agentdeepseek.knowledge.service.projectcontext;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 项目说明书读取器：把仓库根目录的 {@code AGENTS.md} / {@code CLAUDE.md} 变成可注入的一段文本。
 *
 * <p><b>它解决什么问题</b>：用户写在仓库里的「AI 项目说明书」（构建命令、代码规范、禁区、目录说明）
 * 本来是给 Cursor / Copilot / Claude Code 看的，CodeCraft 以前只是把这个文件名列进入口清单做
 * 「存在性检查」，从不读内容。结果是用户每开一个新会话都要口头重复一遍
 * 「用 pnpm 不用 npm」「改完跑哪个测试」「别碰 migrations 目录」。</p>
 *
 * <p><b>三条设计原则</b>：</p>
 * <ol>
 *   <li><b>只读不写。</b>本类没有任何写盘调用。它读到的内容只用于拼提示词，
 *       绝不回写、绝不自动创建文件——{@code AGENTS.md} 是要进代码评审的团队资产，
 *       让 AI 自动改它等于让它在没人看的时候改团队规范。</li>
 *   <li><b>可预期优先于聪明。</b>不做语义合并、不做智能摘要。两个文件同时存在就按配置顺序取第一个，
 *       并把「另一个存在但没生效」如实告诉用户和模型；大文件不截断成半句话，而是降级成章节清单。</li>
 *   <li><b>零成本兜底。</b>读文件失败、文件为空、内容超限且无可用章节——一律返回 {@code null}
 *       静默跳过，绝不影响对话主流程。这个功能是锦上添花，不能成为新的故障点。</li>
 * </ol>
 *
 * @see ProjectContextConfig#getAgentsDocFiles()
 */
@Slf4j
@Component
public class AgentsDocService {

    /** 降级模式下列出的章节标题上限（再多就没信息量了，反而占预算） */
    private static final int MAX_OUTLINE_ITEMS = 20;

    /** 缓存条目上限：多项目切换时不至于无限堆积 */
    private static final int MAX_CACHE_ENTRIES = 50;

    /** Markdown 标题行：1~6 个 #，后接空格与标题文字 */
    private static final Pattern HEADING_PATTERN =
            Pattern.compile("^(#{1,6})[ \\t]+(.+?)[ \\t]*$");

    /** 代码块围栏：提取标题时要跳过围栏内部的 # （比如 Dockerfile 片段里的注释） */
    private static final String CODE_FENCE = "```";

    /** 判定「可能已过时」的阈值：半年 */
    private static final long STALE_MILLIS = 180L * 24 * 60 * 60 * 1000;

    private final ProjectContextConfig config;

    /**
     * 缓存：项目根 → 上一次的读取结果。
     * <p>失效条件是「命中文件名 / mtime / 文件大小」三者任一变化——只要文件没被改，
     * 每轮对话都读一次盘是纯浪费（长会话可能有上百轮）。</p>
     */
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public AgentsDocService(ProjectContextConfig config) {
        this.config = config;
    }

    private record CacheEntry(long mtime, long size, AgentsDoc doc) {
    }

    /**
     * 读取结果。
     *
     * @param fileName     实际命中的文件名（如 {@code AGENTS.md}）
     * @param content      全文字符串；降级或跳过时为 {@code null}
     * @param outline      降级时的章节标题清单（每行一个，已缩进）；未降级时为 {@code null}
     * @param charCount    文件字符数（不是字节数，中文按 1 算）
     * @param mtimeMillis  最后修改时间
     * @param degraded     是否因超长降级为章节清单
     * @param skipReason   非 {@code null} 表示没注入正文的原因（超长且不允许降级 / 空文件）
     * @param shadowed     同时存在但按优先级未生效的文件名（用于冲突提示）
     */
    public record AgentsDoc(String fileName, String content, String outline, int charCount,
                            long mtimeMillis, boolean degraded, String skipReason,
                            List<String> shadowed) {

        /** 是否真的拿到了可注入的内容 */
        public boolean usable() {
            return (content != null && !content.isBlank()) || (outline != null && !outline.isBlank());
        }
    }

    // ==================== 对外接口 ====================

    /**
     * 扫描项目根目录，返回命中的项目说明书；没有则返回 {@code null}。
     *
     * @param root 项目根目录（绝对路径优先）
     */
    public AgentsDoc load(String root) {
        if (root == null || root.isBlank()) {
            return null;
        }
        Path rootPath;
        try {
            rootPath = Paths.get(root).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            log.debug("项目根目录不合法，跳过项目说明书读取: {}", root);
            return null;
        }

        List<String> names = safeFileNames();
        if (names.isEmpty()) {
            return null;
        }

        // 1) 找出所有存在的候选（第一个即命中，其余记为 shadowed 用于提示冲突）
        List<String> existing = new ArrayList<>();
        for (String name : names) {
            try {
                if (Files.isRegularFile(rootPath.resolve(name))) {
                    existing.add(name);
                }
            } catch (RuntimeException ignore) {
                // 单个文件名探测失败不影响其他候选
            }
        }
        if (existing.isEmpty()) {
            cache.remove(root);
            return null;
        }

        String hit = existing.get(0);
        List<String> shadowed = existing.size() > 1
                ? List.copyOf(existing.subList(1, existing.size()))
                : List.of();

        Path file = rootPath.resolve(hit);
        long mtime;
        long size;
        try {
            mtime = Files.getLastModifiedTime(file).toMillis();
            size = Files.size(file);
        } catch (IOException e) {
            log.debug("读取项目说明书元信息失败: {} - {}", file, e.getMessage());
            return null;
        }

        // 2) 缓存命中（文件名 / mtime / 大小三者一致才算没变）
        CacheEntry cached = cache.get(root);
        if (cached != null && cached.mtime() == mtime && cached.size() == size
                && cached.doc().fileName().equals(hit)
                && cached.doc().shadowed().size() == shadowed.size()) {
            return cached.doc();
        }

        // 3) 读内容
        String text;
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length > config.getMaxFileSize()) {
                log.debug("项目说明书过大，跳过读取: {} ({} 字节 > {} 字节上限)",
                        file, bytes.length, config.getMaxFileSize());
                AgentsDoc tooLarge = new AgentsDoc(hit, null, null, bytes.length, mtime,
                        false, "文件超过 " + config.getMaxFileSize() + " 字节上限", shadowed);
                putCache(root, mtime, size, tooLarge);
                return tooLarge;
            }
            text = stripBom(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.debug("读取项目说明书失败: {} - {}", file, e.getMessage());
            return null;
        }

        if (text.isBlank()) {
            AgentsDoc empty = new AgentsDoc(hit, null, null, 0, mtime, false, "文件内容为空", shadowed);
            putCache(root, mtime, size, empty);
            return empty;
        }

        // 4) 超长处理：降级为章节清单，而不是粗暴截断
        int charCount = text.length();
        int budget = config.getBudgetAgentsDoc();
        AgentsDoc doc;
        if (charCount <= budget) {
            doc = new AgentsDoc(hit, text, null, charCount, mtime, false, null, shadowed);
        } else {
            String outline = extractOutline(text);
            if (!config.isAgentsDocOutlineFallback()) {
                doc = new AgentsDoc(hit, null, null, charCount, mtime, false,
                        "内容 " + charCount + " 字符，超过 " + budget + " 字符上限（未启用章节降级）", shadowed);
            } else if (outline.isBlank()) {
                // 超长且没有可用的 Markdown 标题 —— 降级也没东西可给，如实说明
                doc = new AgentsDoc(hit, null, null, charCount, mtime, false,
                        "内容 " + charCount + " 字符，超过 " + budget + " 字符上限，且未找到章节标题", shadowed);
            } else {
                doc = new AgentsDoc(hit, null, outline, charCount, mtime, true, null, shadowed);
            }
        }

        putCache(root, mtime, size, doc);
        return doc;
    }

    /**
     * 构建可注入 system 消息的段落；无需注入时返回 {@code null}。
     *
     * <p>段落里刻意写清三件事，缺一都会造成实际问题：</p>
     * <ul>
     *   <li><b>来源与分工</b>：这是人写的通用约定，与 {@code .codecraft/rules.md}
     *       （AI 自己沉淀的项目知识）并存。不写清，模型会以为是同一套东西，
     *       发现两处说法不同时无所适从。</li>
     *   <li><b>修改约束</b>：仅限用户明确要求时才可改。这是团队要评审的文件，
     *       AI 擅自改等于偷偷改团队规范。</li>
     *   <li><b>可反驳</b>：约定可能与项目现状不符（文件过时了）。要明确告诉模型
     *       「不符就告知用户」，否则它会硬按过时规则执行、或默默忽略而不吭声。</li>
     * </ul>
     *
     * @param root 项目根目录
     */
    public String buildSection(String root) {
        if (!config.isEnabled() || !config.isInjectAgentsDoc()) {
            return null;
        }
        AgentsDoc doc = load(root);
        if (doc == null) {
            return null;
        }
        // 文件存在但完全没内容可给（空文件 / 超限且不可降级）——只有「有原因」时才说话，
        // 空文件属于用户的合法状态，不值得占用 token
        if (!doc.usable()) {
            if (doc.skipReason() == null || "文件内容为空".equals(doc.skipReason())) {
                return null;
            }
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append("【项目说明书】项目根目录下检测到 ").append(doc.fileName())
                .append("（人工维护的项目约定，").append(doc.charCount()).append(" 字符，最后修改于 ")
                .append(humanAgo(doc.mtimeMillis())).append("）。\n");

        // 冲突提示：不能悄悄选一个，用户会以为是 bug
        if (!doc.shadowed().isEmpty()) {
            sb.append("注意：同时检测到 ")
                    .append(String.join("、", doc.shadowed()))
                    .append("，按优先级以 ").append(doc.fileName()).append(" 为准，")
                    .append("其余文件的内容不会被读取。若两者约定不一致，请以本文件为准并在必要时提醒用户。\n");
        }

        sb.append("定位：本文件管「人写的通用约定」（构建命令 / 代码规范 / 禁区 / 目录说明）；")
                .append("项目内另有 .codecraft/rules.md 存放「AI 自己沉淀的项目知识」，两者并存、各管一摊。\n");
        sb.append("修改约束：只有在用户明确要求时才可修改本文件；未获明确指令时不得擅自改动——")
                .append("它是团队共享文件，改动需要走代码评审。\n");

        if (isStale(doc.mtimeMillis())) {
            sb.append("⚠️ 本文件已半年以上未更新，其中的约定可能与项目现状不符；")
                    .append("若发现与其他线索矛盾，请告知用户，不要默不作声地按过时约定执行。\n");
        } else {
            sb.append("若下文约定与项目实际不符（例如文档说用 npm、实际是 pnpm），请明确告知用户，不要强行按错的约定执行。\n");
        }

        if (doc.content() != null) {
            sb.append("\n---- 以下是 ").append(doc.fileName()).append(" 全文 ----\n");
            sb.append(doc.content().strip()).append("\n");
        } else if (doc.degraded()) {
            sb.append("\nⓘ 该文件共有 ").append(doc.charCount()).append(" 字符，超过单次注入上限 ")
                    .append(config.getBudgetAgentsDoc()).append(" 字符，因此只给出章节清单（未注入正文）。\n")
                    .append("需要某节的具体内容时，用 file_explorer action=read 读取 ")
                    .append(doc.fileName()).append(" 的对应段落。\n")
                    .append("\n---- ").append(doc.fileName()).append(" 章节清单 ----\n")
                    .append(doc.outline()).append("\n");
        } else {
            // 超限且不可降级：告诉模型「有这么个文件但没读到」，比完全不知道要好
            sb.append("\nⓘ 未注入正文：").append(doc.skipReason())
                    .append("。需要时用 file_explorer action=read 自行读取 ").append(doc.fileName()).append("。\n");
        }

        return sb.toString();
    }

    /** 当前项目是否命中了项目说明书（供其他功能判断，不读内容） */
    public boolean hasAgentsDoc(String root) {
        return load(root) != null;
    }

    /**
     * 给定文件名是否属于配置里的项目说明书（忽略大小写）。
     *
     * <p>给写类工具做「留痕提醒」用：<b>不阻止修改</b>（用户明确要求时本来就该改），
     * 但在工具结果里明说一句，让用户在对话里立刻看见——而不是等下次发现规矩变了才疑惑。</p>
     */
    public boolean isAgentsDocFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String name = fileName.trim();
        for (String configured : safeFileNames()) {
            if (configured.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    // ==================== 内部实现 ====================

    /**
     * 取配置里的文件名清单，并过滤掉不合法的值。
     *
     * <p>配置是用户可改的，必须挡住 {@code ../} 这类路径穿越——否则一个错配的 yml
     * 就能让程序去读项目外的文件，并把内容拼进提示词发给模型。</p>
     */
    private List<String> safeFileNames() {
        List<String> configured = config.getAgentsDocFiles();
        if (configured == null || configured.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(configured.size());
        for (String raw : configured) {
            if (raw == null) {
                continue;
            }
            String name = raw.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (name.contains("/") || name.contains("\\") || name.contains("..")) {
                log.warn("项目说明书文件名不合法（不允许包含路径），已跳过: {}", raw);
                continue;
            }
            result.add(name);
        }
        return result;
    }

    /**
     * 提取 Markdown 章节标题，最多 {@value #MAX_OUTLINE_ITEMS} 条。
     *
     * <p>跳过三行以上的代码围栏内部，避免把代码片段里的 {@code # 注释} 当成章节；
     * 按层级缩进两级空格，让模型的「章节结构感」和原文一致。</p>
     */
    private String extractOutline(String text) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        boolean inFence = false;
        for (String line : text.split("\\R", -1)) {
            String trimmed = line.strip();
            if (trimmed.startsWith(CODE_FENCE)) {
                inFence = !inFence;
                continue;
            }
            if (inFence || count >= MAX_OUTLINE_ITEMS) {
                continue;
            }
            Matcher m = HEADING_PATTERN.matcher(trimmed);
            if (!m.matches()) {
                continue;
            }
            int level = m.group(1).length();
            String title = m.group(2).strip();
            if (title.isEmpty()) {
                continue;
            }
            sb.append("  ".repeat(Math.max(0, level - 1)))
                    .append("- ").append(title).append("\n");
            count++;
        }
        if (count >= MAX_OUTLINE_ITEMS) {
            sb.append("  …（章节较多，仅列前 ").append(MAX_OUTLINE_ITEMS).append(" 项）\n");
        }
        return sb.toString().stripTrailing();
    }

    private String stripBom(String text) {
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    private boolean isStale(long mtimeMillis) {
        return System.currentTimeMillis() - mtimeMillis > STALE_MILLIS;
    }

    /** 人类可读的相对时间（用于让模型感知「这份约定是不是老古董」） */
    private String humanAgo(long mtimeMillis) {
        long diff = System.currentTimeMillis() - mtimeMillis;
        if (diff <= 0) {
            return "刚刚";
        }
        long minutes = diff / 60_000;
        if (minutes < 1) {
            return "刚刚";
        }
        if (minutes < 60) {
            return minutes + " 分钟前";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return hours + " 小时前";
        }
        long days = hours / 24;
        if (days < 30) {
            return days + " 天前";
        }
        long months = days / 30;
        if (months < 12) {
            return months + " 个月前";
        }
        return (months / 12) + " 年前";
    }

    private void putCache(String root, long mtime, long size, AgentsDoc doc) {
        if (cache.size() > MAX_CACHE_ENTRIES) {
            cache.clear();
            log.debug("项目说明书缓存超过 {} 项，已清空重来", MAX_CACHE_ENTRIES);
        }
        cache.put(root, new CacheEntry(mtime, size, doc));
    }
}
