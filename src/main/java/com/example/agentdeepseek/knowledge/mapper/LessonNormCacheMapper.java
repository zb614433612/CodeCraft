package com.example.agentdeepseek.knowledge.mapper;

import com.example.agentdeepseek.knowledge.model.entity.LessonNormCache;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 归一化缓存数据访问接口。
 *
 * <p><b>批次 6a 起 SQL 全部外置</b>：{@code src/main/resources/mapper/knowledge/LessonNormCacheMapper.xml}。</p>
 *
 * <p>TTL 判断在 Service 层（{@code updated_at} 超期视为未命中），SQL 只负责读写与清理。</p>
 */
@Mapper
@Repository
public interface LessonNormCacheMapper {

    /** 按缓存键查询 */
    Optional<LessonNormCache> selectByKey(@Param("cacheKey") String cacheKey);

    /** 写入缓存 */
    int insert(LessonNormCache cache);

    /** 更新缓存内容与最后命中时间 */
    int update(LessonNormCache cache);

    /** 清理过期条目（TTL 由 Service 计算） */
    int deleteExpired(@Param("before") LocalDateTime before);

    /** 总条数（容量裁剪判定） */
    long count();

    /** 裁剪最旧 N 条（容量超限时按最后命中时间清理） */
    int deleteOldest(@Param("n") int n);
}