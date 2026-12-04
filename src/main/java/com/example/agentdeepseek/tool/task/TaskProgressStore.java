package com.example.agentdeepseek.tool.task;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 会话级任务清单共享状态。
 *
 * <p><b>为什么要抽出来</b>：搭车式进度更新发生在统一执行管道里（每次工具调用都可能带进度），
 * 而清单原来存在任务工具的私有内存里。不共享就会出现「执行器改一份、工具读另一份」，
 * 进度看似更新了、下一次查清单又变回去。</p>
 *
 * <p><b>合并规则（防丢任务，最容易出事的地方）</b>：</p>
 * <ol>
 *   <li>新清单是权威——状态以它为准；</li>
 *   <li>新清单里<b>消失且已完成</b>的任务：从内存移除（台账历史仍保留）；</li>
 *   <li>新清单里<b>消失但仍未完成</b>的任务：<b>保留</b>并计数告警（模型少传几行不能把任务删掉）；</li>
 *   <li>新清单里<b>新增</b>的任务：允许追加，编号顺延；</li>
 *   <li>空清单：拒绝，不改动（防止误清空）。</li>
 * </ol>
 *
 * <p>失败一律只记日志，不抛异常——进度是记忆增强，不是主链路。</p>
 */
@Slf4j
@Component
public class TaskProgressStore {

    /** 会话 ID → 任务清单 */
    private final Map<Long, List<TaskItem>> taskMap = new ConcurrentHashMap<>();

    /** 会话 ID → 读写锁（同一会话的清单操作串行化） */
    private final Map<Long, ReadWriteLock> sessionLocks = new ConcurrentHashMap<>();

    /** 会话 ID → 最后访问时间（用于过期清理） */
    private final Map<Long, Long> lastAccessTime = new ConcurrentHashMap<>();

    /** 会话超时时间：30 分钟 */
    private static final long SESSION_TIMEOUT_MS = 30 * 60 * 1000;

    /** 回显里单个描述的最大长度 */
    private static final int ACK_DESC_MAX = 30;

    private final TaskProgressConfig config;

    public TaskProgressStore(TaskProgressConfig config) {
        this.config = config;
    }

    // ==================== 基础读写 ====================

    /** 读清单；不存在或为空时返回 null（与任务工具既有语义一致） */
    public List<TaskItem> getTasks(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        List<TaskItem> tasks = taskMap.get(conversationId);
        return (tasks == null || tasks.isEmpty()) ? null : tasks;
    }

    /** 整体替换清单（create 用） */
    public void putTasks(Long conversationId, List<TaskItem> tasks) {
        if (conversationId == null) {
            return;
        }
        if (tasks == null || tasks.isEmpty()) {
            taskMap.remove(conversationId);
        } else {
            taskMap.put(conversationId, tasks);
        }
        touch(conversationId);
    }

    /** 记录访问时间 */
    public void touch(Long conversationId) {
        if (conversationId != null) {
            lastAccessTime.put(conversationId, System.currentTimeMillis());
        }
    }

    /** 取会话对应的锁 */
    public ReadWriteLock lockFor(Long conversationId) {
        return sessionLocks.computeIfAbsent(conversationId, k -> new ReentrantReadWriteLock());
    }

    /** 清理过期会话（由任务工具入口调用） */
    public void cleanExpired() {
        long now = System.currentTimeMillis();
        for (Map.Entry<Long, Long> entry : lastAccessTime.entrySet()) {
            Long id = entry.getKey();
            Long last = entry.getValue();
            if (last != null && now - last > SESSION_TIMEOUT_MS) {
                taskMap.remove(id);
                sessionLocks.remove(id);
                lastAccessTime.remove(id);
                log.debug("清理过期任务会话: {}", id);
            }
        }
    }

    // ==================== 搭车式更新 ====================

    /**
     * 用一份 Markdown 清单更新会话任务状态（全量替换语义 + 防丢合并）。
     *
     * @param conversationId 会话 ID（空则直接返回未生效）
     * @param markdown       形如 {@code - [x] 已完成项} / {@code - [-] 进行中} / {@code - [ ] 待办}
     * @return 更新结果（含用于回显的统计）
     */
    public ApplyResult applyProgress(Long conversationId, String markdown) {
        if (conversationId == null) {
            return ApplyResult.failed("会话无效");
        }
        if (!config.isEnabled()) {
            return ApplyResult.failed("任务进度更新已关闭");
        }
        List<Parsed> parsed = parse(markdown);
        if (parsed.isEmpty()) {
            return ApplyResult.failed("没有识别到有效的清单行（格式：- [ ] / - [-] / - [x] 加描述）");
        }

        ReadWriteLock lock = lockFor(conversationId);
        lock.writeLock().lock();
        try {
            List<TaskItem> existing = taskMap.get(conversationId);
            List<TaskItem> merged = new ArrayList<>();
            int maxSeq = maxSequence(existing);

            /*
              编号复用分两级：① 先按描述匹配（精确 → 互相包含）；
              ② 匹配不到且新旧行数相同 → 按位置兜底复用。

              为什么不再用「文本零匹配才按位置」这种一刀切判据：只要有一行碰巧包含相同片段
              （例如「汇总验证报告并清理测试产物」这种通用描述），整套清单就退化成纯追加，
              旧项又因「消失但仍未完成」被保留，一进一出清单直接翻倍（实测 6 项变 11 项）。
              逐项匹配 + 位置兜底可以同时满足两种诉求：描述没变就按文本对应，措辞变了就按位置对应。
            */
            boolean sameSize = existing != null && !existing.isEmpty()
                    && existing.size() == parsed.size();
            Set<String> claimed = new HashSet<>();

            for (int i = 0; i < parsed.size(); i++) {
                Parsed p = parsed.get(i);
                TaskItem old = findExisting(existing, claimed, p.text());
                boolean byPosition = false;
                if (old == null && sameSize) {
                    TaskItem candidate = existing.get(i);
                    if (candidate != null && (candidate.id == null || !claimed.contains(candidate.id))) {
                        old = candidate;
                        byPosition = true;
                    }
                }
                if (old != null) {
                    if (old.id != null) {
                        claimed.add(old.id);
                    }
                    merged.add(byPosition
                            // 按位置复用：描述以新清单为准，编号/依赖/分组保持
                            ? new TaskItem(old.id, p.text(), old.priority, old.dependsOn, old.group, p.status())
                            : old.withStatus(p.status()));
                } else {
                    maxSeq++;
                    merged.add(new TaskItem("T" + maxSeq, p.text(), TaskPriority.MEDIUM,
                            new ArrayList<>(), null, p.status()));
                }
            }

            // 防丢：新清单里消失、但仍未完成的旧任务必须保留（已认领的不再重复添加）。
            List<String> keptTexts = new ArrayList<>();
            if (existing != null) {
                for (TaskItem old : existing) {
                    if (old.status == TaskStatus.COMPLETED) {
                        continue;   // 已完成且被移出：内存可丢，台账历史还在
                    }
                    if (old.id != null && claimed.contains(old.id)) {
                        continue;   // 本轮清单里已经出现
                    }
                    if (findParsed(parsed, old.description) == null) {
                        merged.add(old);
                        keptTexts.add(old.description);
                    }
                }
            }

            // 规范：同一时间最多一项进行中。多传的降级为待办，
            // 否则面板上会同时出现「三件事在做」，等于没有焦点
            enforceSingleInProgress(merged);

            taskMap.put(conversationId, merged);
            touch(conversationId);

            long completed = merged.stream().filter(t -> t.status == TaskStatus.COMPLETED).count();
            String inProgress = merged.stream()
                    .filter(t -> t.status == TaskStatus.IN_PROGRESS)
                    .map(t -> t.description)
                    .findFirst().orElse(null);
            return new ApplyResult(true, null, parsed, (int) completed, merged.size(), inProgress,
                    keptTexts, List.copyOf(merged));
        } catch (RuntimeException e) {
            log.debug("搭车进度更新失败（已忽略）: {}", e.getMessage());
            return ApplyResult.failed("更新失败：" + e.getMessage());
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** 生成进度回显行（给工具结果追加）；没有清单时返回 null */
    public String snapshotLine(Long conversationId) {
        List<TaskItem> tasks = getTasks(conversationId);
        if (tasks == null) {
            return null;
        }
        long done = tasks.stream().filter(t -> t.status == TaskStatus.COMPLETED).count();
        String inProgress = tasks.stream()
                .filter(t -> t.status == TaskStatus.IN_PROGRESS)
                .map(t -> t.description).findFirst().orElse(null);
        String pending = tasks.stream()
                .filter(t -> t.status == TaskStatus.PENDING)
                .map(t -> t.description).findFirst().orElse(null);
        StringBuilder sb = new StringBuilder("【任务】已完成 ").append(done).append('/').append(tasks.size());
        if (inProgress != null) {
            sb.append(" · 进行中「").append(clamp(inProgress)).append('」');
        } else if (pending != null) {
            sb.append(" · 下一步「").append(clamp(pending)).append('」');
        }
        return sb.toString();
    }

    // ==================== 解析 ====================

    /** 解析结果：一行有效条目 */
    public record Parsed(TaskStatus status, String text) {
    }

    /**
     * 解析 Markdown 清单。
     *
     * <p>容错：允许省略列表符号（{@code [ ] 文本}）；忽略无法识别的行；
     * 行数与单行长度按配置截断（默认 20 行 / 120 字）。</p>
     */
    public List<Parsed> parse(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return List.of();
        }
        int maxLines = Math.max(1, config.getMaxLines());
        int maxLen = Math.max(10, config.getMaxLineLength());
        List<Parsed> result = new ArrayList<>();
        for (String rawLine : markdown.split("\r?\n")) {
            if (result.size() >= maxLines) {
                break;
            }
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            // 去掉常见的列表符号前缀
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")) {
                line = line.substring(2).strip();
            }
            TaskStatus status = null;
            String text = null;
            if (line.startsWith("[ ]")) {
                status = TaskStatus.PENDING;
                text = line.substring(3);
            } else if (line.startsWith("[-]")) {
                status = TaskStatus.IN_PROGRESS;
                text = line.substring(3);
            } else if (line.startsWith("[x]") || line.startsWith("[X]")) {
                status = TaskStatus.COMPLETED;
                text = line.substring(3);
            }
            if (status == null || text == null) {
                continue;
            }
            text = text.strip();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > maxLen) {
                text = text.substring(0, maxLen);
            }
            result.add(new Parsed(status, text));
        }
        return result;
    }

    // ==================== 内部工具 ====================

    /**
     * 在现有清单里按描述找同一项（先精确、后互相包含）。
     * 已被本轮更高优先级匹配认领过的项跳过——否则两行新描述可能指向同一个旧编号。
     */
    private TaskItem findExisting(List<TaskItem> existing, Set<String> claimed, String text) {
        if (existing == null) {
            return null;
        }
        for (TaskItem t : existing) {
            if (t.id != null && claimed.contains(t.id)) {
                continue;
            }
            if (t.description.equals(text)) {
                return t;
            }
        }
        for (TaskItem t : existing) {
            if (t.id != null && claimed.contains(t.id)) {
                continue;
            }
            if (t.description.contains(text) || text.contains(t.description)) {
                return t;
            }
        }
        return null;
    }

    /** 在解析结果里按描述找同一项 */
    private Parsed findParsed(List<Parsed> parsed, String text) {
        for (Parsed p : parsed) {
            if (p.text().equals(text)) {
                return p;
            }
        }
        for (Parsed p : parsed) {
            if (p.text().contains(text) || text.contains(p.text())) {
                return p;
            }
        }
        return null;
    }

    /** 现有清单里最大的任务编号（解析 T\d+，没有则 0） */
    private int maxSequence(List<TaskItem> existing) {
        int max = 0;
        if (existing == null) {
            return max;
        }
        for (TaskItem t : existing) {
            if (t.id != null && t.id.length() > 1 && t.id.charAt(0) == 'T') {
                try {
                    max = Math.max(max, Integer.parseInt(t.id.substring(1)));
                } catch (NumberFormatException ignored) {
                    // 非 Tn 编号忽略
                }
            }
        }
        return max;
    }

    /** 只保留第一个「进行中」，其余降级为待办 */
    private void enforceSingleInProgress(List<TaskItem> merged) {
        boolean seen = false;
        for (int i = 0; i < merged.size(); i++) {
            TaskItem t = merged.get(i);
            if (t.status != TaskStatus.IN_PROGRESS) {
                continue;
            }
            if (seen) {
                merged.set(i, t.withStatus(TaskStatus.PENDING));
            } else {
                seen = true;
            }
        }
    }

    private String clamp(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= ACK_DESC_MAX ? text : text.substring(0, ACK_DESC_MAX) + "…";
    }

    /**
     * 搭车更新结果。
     *
     * @param applied      是否真的更新了
     * @param error        未更新时的原因（已更新则为 null）
     * @param items        本次解析出的条目（供台账同步）
     * @param completed    更新后已完成数
     * @param total        更新后总数
     * @param inProgress   当前进行中的任务描述
     * @param keptTexts    因「消失但仍未完成」被保留下来的任务描述（用于告警）
     * @param tasks        更新后的完整清单（供输出结构化快照，前端任务面板据此刷新）
     */
    public record ApplyResult(boolean applied, String error, List<Parsed> items,
                              int completed, int total, String inProgress, List<String> keptTexts,
                              List<TaskItem> tasks) {

        public static ApplyResult failed(String reason) {
            return new ApplyResult(false, reason, List.of(), 0, 0, null, List.of(), List.of());
        }

        /** 生成给模型看的回显行（只有变化时才值得回显） */
        public String ackLine() {
            if (!applied) {
                return "【任务】进度未更新：" + error;
            }
            StringBuilder sb = new StringBuilder("【任务】已完成 ")
                    .append(completed).append('/').append(total);
            if (inProgress != null && !inProgress.isBlank()) {
                sb.append(" · 进行中「").append(inProgress.length() > ACK_DESC_MAX
                        ? inProgress.substring(0, ACK_DESC_MAX) + "…" : inProgress).append('」');
            }
            if (!keptTexts.isEmpty()) {
                sb.append("\n⚠️ 有 ").append(keptTexts.size())
                        .append(" 项未出现在新清单里但仍未完成，已保留：")
                        .append(String.join("、", keptTexts.stream()
                                .map(t -> t.length() > 20 ? t.substring(0, 20) + "…" : t)
                                .toList()));
            }
            return sb.toString();
        }
    }
}
