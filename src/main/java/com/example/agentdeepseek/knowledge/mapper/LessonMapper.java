package com.example.agentdeepseek.knowledge.mapper;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 踩坑经验数据访问接口。
 *
 * <p>确定性索引：{@code error_signature} 唯一去重 + {@code (project_key, tool_name, error_category, error_code)}
 * 复合索引硬过滤。</p>
 *
 * <p><b>批次 6a 起 SQL 全部外置</b>：{@code src/main/resources/mapper/knowledge/LessonMapper.xml}。
 * 列清单、全局共享池标识（{@code __global__}）、模糊检索的 ESCAPE 规则都在 XML 里，
 * 改这些口径只需改 XML 一处。</p>
 */
@Mapper
@Repository
public interface LessonMapper {

    /** 新增经验（自增主键回填） */
    int insert(Lesson lesson);

    /** 按 id 查 */
    Optional<Lesson> selectById(Long id);

    /** 指纹查重：同坑不重复入库 */
    Optional<Lesson> selectBySignature(@Param("signature") String signature);

    /** 第一级硬过滤：项目内优先 + 全局共享池兜底，按成功率/命中数排序 */
    List<Lesson> selectByScope(@Param("projectKey") String projectKey,
                               @Param("toolName") String toolName,
                               @Param("errorCategory") String errorCategory,
                               @Param("errorCode") String errorCode,
                               @Param("type") String type,
                               @Param("limit") int limit);

    /** 第三级兜底模糊检索：多词 OR 匹配（五字段），大小写不敏感 */
    List<Lesson> selectFuzzy(@Param("projectKey") String projectKey,
                             @Param("toolName") String toolName,
                             @Param("keywords") List<String> keywords,
                             @Param("type") String type,
                             @Param("limit") int limit);

    /** 检索命中计数（原子自增） */
    int incrementHitCount(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 反馈有效：计数 +1，草稿且成功 ≥2 次自动转正 */
    int feedbackSuccess(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 反馈失败：计数 +1，连续失败 ≥5 次自动隐藏 */
    int feedbackFail(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 补全经验内容：只更新非空字段，status 保持草稿 */
    int updateContent(@Param("id") Long id,
                      @Param("rootCause") String rootCause,
                      @Param("solution") String solution,
                      @Param("paramsJson") String paramsJson,
                      @Param("applicableCond") String applicableCond,
                      @Param("keywords") String keywords,
                      @Param("goal") String goal,
                      @Param("updatedAt") LocalDateTime updatedAt);

    /** 列出项目最近经验（巡检/管理用） */
    List<Lesson> selectRecent(@Param("projectKey") String projectKey, @Param("limit") int limit);

    /** 管理页分页查询 */
    List<Lesson> selectPage(@Param("projectKey") String projectKey,
                            @Param("status") Integer status,
                            @Param("toolName") String toolName,
                            @Param("errorCode") String errorCode,
                            @Param("type") String type,
                            @Param("zeroHit") Boolean zeroHit,
                            @Param("offset") int offset,
                            @Param("size") int size);

    /** 分页总数（筛选条件与 selectPage 完全对齐） */
    long countByFilter(@Param("projectKey") String projectKey,
                       @Param("status") Integer status,
                       @Param("toolName") String toolName,
                       @Param("errorCode") String errorCode,
                       @Param("type") String type,
                       @Param("zeroHit") Boolean zeroHit);

    /** 经验库统计（成长看板）：单行聚合 */
    Map<String, Object> selectStats(@Param("projectKey") String projectKey,
                                    @Param("since") LocalDateTime since);

    /** 聚类查询：同 project+tool+category+code 的重复组 */
    List<Map<String, Object>> selectClusterGroups(@Param("projectKey") String projectKey,
                                                  @Param("limit") int limit);

    /** 归并结果回写（计数汇聚 + canonical 码 + 新签名） */
    int updateMerged(@Param("id") Long id,
                     @Param("hitCount") int hitCount,
                     @Param("successCount") int successCount,
                     @Param("failCount") int failCount,
                     @Param("errorCode") String errorCode,
                     @Param("signature") String signature,
                     @Param("updatedAt") LocalDateTime updatedAt);

    /** 物理删除（管理操作） */
    int deleteById(@Param("id") Long id);

    /** 归一化管线回写：只补空不覆盖，且仅更新 error_code 仍为 UNKNOWN 的草稿 */
    int updateNormalized(@Param("id") Long id,
                         @Param("errorCategory") String errorCategory,
                         @Param("errorCode") String errorCode,
                         @Param("rootCause") String rootCause,
                         @Param("signature") String signature,
                         @Param("updatedAt") LocalDateTime updatedAt);
}