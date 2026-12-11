package com.example.agentdeepseek.asset.mapper;

import com.example.agentdeepseek.asset.model.entity.FileAsset;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 文件资产数据访问接口。
 *
 * <p><b>批次 4 起 SQL 全部外置</b>：{@code src/main/resources/mapper/asset/FileAssetMapper.xml}。
 * 列表、计数、占用统计三条语句共用同一段筛选条件（XML 里的 {@code filterClause}），
 * 改筛选口径必须改那一处，保证「总数 / 页数 / 列表」永远一致。</p>
 */
@Mapper
@Repository
public interface FileAssetMapper {

    /** 插入文件资产记录（自增主键回填） */
    int insert(FileAsset asset);

    /** 按本地主键查询（不存在返回 null） */
    FileAsset selectById(Long id);

    /**
     * 按用户查询文件列表（动态条件 + 游标翻页 / offset 分页）。
     *
     * @param userId         用户ID（必填，"仅本人"数据隔离）
     * @param afterId        游标：上一页最后一条 id（可空；与 offset 二选一）
     * @param offset         偏移量（可空；offset=(page-1)*pageSize）
     * @param limit          条数上限
     * @param orderDesc      true=按 id 倒序 / false=正序
     * @param keyword        文件名/显示名模糊筛选（可空）
     * @param status         状态筛选（可空）
     * @param storageType    存储类型筛选：cloud/local（可空）
     * @param conversationId 按引用会话筛选（可空）
     */
    List<FileAsset> selectByUser(@Param("userId") Long userId,
                                 @Param("afterId") Long afterId,
                                 @Param("offset") Integer offset,
                                 @Param("limit") int limit,
                                 @Param("orderDesc") boolean orderDesc,
                                 @Param("keyword") String keyword,
                                 @Param("status") String status,
                                 @Param("storageType") String storageType,
                                 @Param("conversationId") Long conversationId);

    /** 统计筛选条件下的文件总数（筛选条件与 selectByUser 完全对齐） */
    long countByUser(@Param("userId") Long userId,
                     @Param("keyword") String keyword,
                     @Param("status") String status,
                     @Param("storageType") String storageType,
                     @Param("conversationId") Long conversationId);

    /** 统计筛选条件下的占用空间合计（无记录返回 0，避免 null 拆箱） */
    Long sumSizeByUser(@Param("userId") Long userId,
                       @Param("keyword") String keyword,
                       @Param("status") String status,
                       @Param("storageType") String storageType,
                       @Param("conversationId") Long conversationId);

    /** 更新本地显示名 */
    int updateDisplayName(@Param("id") Long id, @Param("displayName") String displayName);

    /** 更新状态（active/deleted/orphan） */
    int updateStatus(@Param("id") Long id, @Param("status") String status);

    /** 按状态查询（orphan 补偿任务扫描：全用户范围，按 id 升序） */
    List<FileAsset> selectByStatus(@Param("status") String status, @Param("limit") int limit);

    /** 查询指定 Provider 下的全部本地记录（与云端 Files API 清单比对用） */
    List<FileAsset> selectByProvider(@Param("providerCode") String providerCode);

    /** 按 Provider + 远端 fileId 查询本地记录 */
    List<FileAsset> selectByProviderAndFileId(@Param("providerCode") String providerCode,
                                              @Param("fileId") String fileId);

    /** orphan 补偿重试计数 +1 */
    int incrementOrphanRetry(Long id);

    /** 删除文件资产记录 */
    int deleteById(Long id);
}