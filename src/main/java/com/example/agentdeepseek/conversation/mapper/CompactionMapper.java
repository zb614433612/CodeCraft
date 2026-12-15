package com.example.agentdeepseek.conversation.mapper;

import com.example.agentdeepseek.conversation.model.entity.CompactionRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 上下文压缩记录数据访问接口。
 *
 * <p><b>批次 8a 起 SQL 全部外置</b>：
 * {@code src/main/resources/mapper/conversation/CompactionMapper.xml}。</p>
 *
 * <p>压缩模型（写法B）：每会话只需一条有效记录，摘要本身是累进的完整记录。
 * 因此 {@link #selectLatestActive} 与 {@link #markSupersededExcept} 是配套的——
 * 新记录产出后必须废弃旧记录，否则「最新一条有效记录」会取到旧摘要。</p>
 */
@Mapper
@Repository
public interface CompactionMapper {

    int createTable();

    int insert(CompactionRecord record);

    Optional<CompactionRecord> selectById(Long id);

    List<CompactionRecord> selectActiveByConversationId(Long conversationId);

    /** 最新一条有效记录（写法B 下即当前生效的完整摘要） */
    CompactionRecord selectLatestActive(Long conversationId);

    /** 新记录产出后废弃同会话其余有效记录 */
    int markSupersededExcept(@Param("conversationId") Long conversationId, @Param("keepId") Long keepId);

    int markSuperseded(Long id);

    int deleteByConversationId(Long conversationId);
}