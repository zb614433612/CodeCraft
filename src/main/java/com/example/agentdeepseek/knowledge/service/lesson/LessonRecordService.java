package com.example.agentdeepseek.knowledge.service.lesson;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;

import java.util.Optional;

/**
 * 经验写入与反馈：登记、查重合并、验证结果回写、草稿补全。
 *
 * <p><b>这是经验库的写入闭环</b>，与检索组（只读）和管组（面向页面）分开维护。
 * 三条规则不可退让：</p>
 * <ol>
 *   <li><b>同坑不重复入库</b>：同一指纹（同项目 + 同工具 + 同错误码 + 同参数）只保留一条，
 *       再次出现时命中次数 +1 并返回既有记录；</li>
 *   <li><b>只补空不覆盖</b>：去重命中时，只有旧记录缺内容（无解法 / 无根因）才用新内容补，
 *       避免后来的粗糙记录冲掉前面写过的详细经验；</li>
 *   <li><b>转正靠验证而非时间</b>：草稿连续成功 2 次转正、连续失败 5 次隐藏，
 *       没人验证的经验不该被当成知识用。</li>
 * </ol>
 */
public interface LessonRecordService {

    /**
     * 记录一条踩坑经验。
     * 同指纹已存在时不新增行，命中次数 +1 并返回已有记录。默认类型 FAILURE。
     *
     * @return 入库（或命中已有）的 lesson，含 id
     */
    Lesson recordLesson(String projectKey, String toolName, String errorCategory, String errorCode,
                        String symptom, String rootCause, String solution,
                        String paramsJson, String applicableCond, String keywords,
                        String source);

    /**
     * 记录一条踩坑经验，并返回「是否新增 / 是否发生解法合并」标志。
     *
     * <p>并发安全：插入时捕获唯一键冲突（两个线程同时先查后插的竞态），降级为查已有记录。</p>
     *
     * <p>类型分叉：{@code type=DETOUR}（弯路经验）时指纹按 goal 维度算，
     * 与 FAILURE 的工具维度指纹互不影响。</p>
     *
     * @param type 经验类型：FAILURE（默认）/ DETOUR；null 或空白按 FAILURE
     * @param goal DETOUR 专用：任务目标（检索维度 + 指纹维度）；FAILURE 忽略
     */
    RecordResult recordLessonWithResult(String projectKey, String toolName, String errorCategory, String errorCode,
                                        String symptom, String rootCause, String solution,
                                        String paramsJson, String applicableCond, String keywords,
                                        String source, String type, String goal);

    /**
     * 同坑浅查重：同 project+tool+category+code 已有「项目内」条目时，
     * 把新内容补空合并进既有条目，返回合并目标；无既有条目返回 {@code null}。
     *
     * <p>用于高产的复盘通道：库里已有同类坑时不再新建条目，防碎片累积。</p>
     */
    Lesson mergeIntoExisting(String projectKey, String toolName, String category, String code,
                             String rootCause, String solution, String paramsJson,
                             String applicableCond, String keywords);

    /**
     * 反馈经验应用结果。
     * <p>有效 → 成功次数 +1，草稿且成功 ≥2 次自动转正；
     * 无效 → 失败次数 +1，连续失败 ≥5 次自动隐藏。</p>
     *
     * @return 供调用方直接展示的提示文本
     */
    String feedbackLesson(Long id, boolean effective);

    /**
     * 补全草稿经验内容。
     * <p>只更新非空字段，status 保持草稿（转正仍由反馈闭环驱动）。</p>
     *
     * @return 补全结果提示文本
     */
    String completeLesson(Long id, String rootCause, String solution,
                          String paramsJson, String applicableCond, String keywords);

    /**
     * 查询单条经验详情。
     *
     * <p>反馈与补全都要先读记录，所以写服务自带这个读方法；
     * 管理页用的是 {@link LessonAdminService#getLesson}，两者口径必须一致。</p>
     */
    Optional<Lesson> getLesson(Long id);

    /** 记录结果：含入库经验、是否新增、是否发生解法合并（供调用方区分三种情况） */
    class RecordResult {
        public final Lesson lesson;
        /** true=本次新增入库；false=同坑已存在（命中次数 +1 后返回已有记录） */
        public final boolean created;
        /** true=旧草稿无解法，已用新记录的解法/根因等补全 */
        public final boolean merged;

        public RecordResult(Lesson lesson, boolean created, boolean merged) {
            this.lesson = lesson;
            this.created = created;
            this.merged = merged;
        }
    }
}