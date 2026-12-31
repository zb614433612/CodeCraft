package com.example.agentdeepseek.asset.mapper;

import com.example.agentdeepseek.asset.model.entity.FileReference;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 文件引用关联数据访问接口。
 *
 * <p><b>批次 4 起 SQL 全部外置</b>：{@code src/main/resources/mapper/asset/FileReferenceMapper.xml}。
 * 跨域调用方（会话删除、上下文组装）不得直接引用本接口，统一经
 * {@code asset.service.FileAssetService} 的三个引用关系方法。</p>
 */
@Mapper
@Repository
public interface FileReferenceMapper {

    /** 插入引用记录（自增主键回填） */
    int insert(FileReference reference);

    /** 查询会话的全部引用 */
    List<FileReference> selectByConversationId(Long conversationId);

    /** 查询资产的全部引用 */
    List<FileReference> selectByAssetId(Long fileAssetId);

    /** 查询某条消息引用的资产ID列表（按引用创建顺序） */
    List<Long> selectAssetIdsByMessageId(@Param("messageId") Long messageId);

    /** 统计资产被引用次数（"引用归零"判定） */
    int countByAssetId(Long fileAssetId);

    /** 查询会话引用的资产ID列表（去重） */
    List<Long> selectAssetIdsByConversationId(Long conversationId);

    /** 删除会话的全部引用（会话级联删除） */
    int deleteByConversationId(Long conversationId);

    /** 删除资产的全部引用（文件删除） */
    int deleteByAssetId(Long fileAssetId);

    /** 删除某资产在某会话下的引用（删轮次清理用） */
    int deleteByAssetAndConversation(@Param("fileAssetId") Long fileAssetId,
                                     @Param("conversationId") Long conversationId);
}