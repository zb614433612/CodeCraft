package com.example.agentdeepseek.knowledge.service.lesson;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;

import java.util.List;

/**
 * 经验检索：三级确定性漏斗（硬过滤 → 参数等值比对 → LIKE 兜底）。
 *
 * <p><b>设计原则：踩坑经验是「确定性知识」</b>。检索靠结构化字段精确匹配，
 * 不引入向量语义——参数差一个值就是两条不同的坑，向量相似度反而分不清。</p>
 *
 * <p>从 {@code LessonRecordService} 拆出的第二批（批次 6c-2）：这块与记录/反馈链路的区别在于
 * 「只读」，它只需要读取器与排序器，不参与写入闭环，因此可以独立演进。</p>
 */
public interface LessonSearchService {

    /** 检索返回条数上限 */
    int SEARCH_LIMIT = 10;

    /** 最终展示条数 */
    int RESULT_TOP_K = 3;

    /** 模糊检索候选上限（多词 OR 命中面更大，多取一些供词命中数精排） */
    int FUZZY_SEARCH_LIMIT = 20;

    /** 提示类型：有可用解法（直接指导解决问题） */
    String HINT_TYPE_SOLUTION = "SOLUTION";

    /** 提示类型：无解法的草稿（仅告知存在，引导补全） */
    String HINT_TYPE_DRAFT = "HINT";

    /**
     * 检索经验，返回供 LLM 直接阅读的格式化文本。
     *
     * @param projectKey 项目标识，空白时取当前工作目录名
     * @param toolName   工具名过滤（可空）
     * @param errorCode  错误码（可空，内部做归一化与大小写对齐）
     * @param keyword    自然语言关键词（可空，走模糊兜底）
     * @param paramsJson 当前场景参数 [{name,value},...]，可为 null
     * @param type       经验类型过滤：DETOUR / FAILURE / null=全部
     */
    String searchLessons(String projectKey, String toolName, String errorCode,
                         String keyword, String paramsJson, String type);

    /**
     * LLM 主动检索专用入口：在结果文本之上附带「命中引用」（有解法的 Top 条目），
     * 供工具经会话通道投递、主循环并入追踪（检索采用后自动验证）。
     */
    SearchOutcome searchLessonsForTool(String projectKey, String toolName, String errorCode,
                                       String keyword, String paramsJson, String type);

    /**
     * 工具线程投递检索命中（best-effort，容量超限整体清理防泄漏）。
     */
    void registerSearchHits(Long conversationId, List<SearchHitTrack> hits);

    /** 主循环领取并清空（drain）本会话的检索命中引用 */
    List<SearchHitTrack> drainSearchHits(Long conversationId);

    /**
     * 检索被动提示（双通道）：
     * <ol>
     *   <li>SOLUTION：第一条「有可用解法」的经验（指导解决问题）</li>
     *   <li>HINT：第一条「无解法草稿」（告知该坑被记录过，引导补全）</li>
     * </ol>
     * 两条 hint 的 lessonId 必然不同（同一经验不可能同时有/无解法）。
     *
     * @param symptom 失败现象/错误消息原文，用于 LIKE 兜底的关键词来源（可 null）
     */
    List<LessonHint> retrieveLessonHints(String projectKey, String toolName, String errorCode,
                                         String paramsJson, String symptom);

    /** 检索结构化结果（文本 + 命中引用） */
    class SearchOutcome {
        public final String text;
        public final List<SearchHitTrack> hits;

        public SearchOutcome(String text, List<SearchHitTrack> hits) {
            this.text = text;
            this.hits = hits;
        }
    }

    /**
     * 检索命中追踪引用（工具线程产出，主循环消费并登记追踪表）。
     *
     * <p>带上基线计数是为了防「双重计数」：注入时的成功/失败次数记下来，
     * 后续反馈时只认超出基线的增量。</p>
     */
    class SearchHitTrack {
        public final Long lessonId;
        public final String errorSignature;
        public final int baselineSuccess;
        public final int baselineFail;

        public SearchHitTrack(Long lessonId, String errorSignature, int baselineSuccess, int baselineFail) {
            this.lessonId = lessonId;
            this.errorSignature = errorSignature;
            this.baselineSuccess = baselineSuccess;
            this.baselineFail = baselineFail;
        }
    }

    /**
     * 被动提示结果：含经验 ID、提示类型（去重 key 维度）、错误签名（追踪比对）、
     * 注入时的计数基线（防双重计数）。
     */
    class LessonHint {
        public final Long lessonId;
        public final String text;
        public final String type;            // SOLUTION / HINT
        public final String errorSignature;
        public final int baselineSuccess;
        public final int baselineFail;

        public LessonHint(Long lessonId, String text, String type, String errorSignature,
                          int baselineSuccess, int baselineFail) {
            this.lessonId = lessonId;
            this.text = text;
            this.type = type;
            this.errorSignature = errorSignature;
            this.baselineSuccess = baselineSuccess;
            this.baselineFail = baselineFail;
        }
    }
}