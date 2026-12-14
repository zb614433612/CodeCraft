package com.example.agentdeepseek.knowledge.service.lesson;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 经验库管理：列表、分页、看板统计、删除、聚类与归并。
 *
 * <p>这组能力的共同点是「面向管理页面与巡检」，与检索/记录链路互不依赖——
 * 从 {@code LessonRecordService} 拆出来的第一批就是为了先切走这块低风险逻辑。</p>
 *
 * <p><b>口径约定</b>：管理通道的 projectKey 传空串等于「查全部项目」，
 * 不受项目隔离限制。原因是 LLM 记录经验时用的 projectKey 是项目根目录名，
 * 而页面默认查询值可能与它不一致，若强制按项目过滤会让管理员「查不到明明存在的经验」。</p>
 */
public interface LessonAdminService {

    /**
     * 列出项目最近经验（供工具输出给模型看，按有效优先 + 命中次数排序）。
     *
     * @param projectKey 项目标识，空白时取当前工作目录名
     * @param limit      条数（内部夹到 1~20，默认 10）
     */
    String listLessons(String projectKey, int limit);

    /**
     * 分页查询（管理页面用）。
     *
     * @return 含 items（当前页）、total、page、size
     */
    Map<String, Object> pageQuery(String projectKey, Integer status, String toolName,
                                  String errorCode, String type, Boolean zeroHit, int page, int size);

    /** 经验库统计（成长看板）：总数 / 各状态 / 命中 / 成功率 / 来源分布 / 近 7 天新增 / 归一化与规则指标 */
    Map<String, Object> getStats(String projectKey);

    /** 删除经验（物理删除，管理操作） */
    boolean deleteLesson(Long id);

    /** 聚类查询：返回重复组列表（条数 ≥ 2，排除 DETOUR） */
    List<Map<String, Object>> listClusters(String projectKey, int limit);

    /**
     * 归并重复组：同 project+tool+category+code 的多条合并为一条。
     *
     * <p>选主规则见 {@code LessonMergeSelector}：有解法 → 命中高 → id 小。</p>
     */
    String mergeGroup(String projectKey, String toolName, String errorCategory, String errorCode);

    /** 查询单条经验详情 */
    Optional<Lesson> getLesson(Long id);
}