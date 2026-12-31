package com.example.agentdeepseek.asset.service;

import com.example.agentdeepseek.asset.model.entity.FileAsset;
import com.example.agentdeepseek.asset.model.entity.FileReference;
import com.example.agentdeepseek.asset.model.vo.CloudFileDeleteResultVO;
import com.example.agentdeepseek.asset.model.vo.CloudFileListVO;
import com.example.agentdeepseek.asset.model.vo.FileAssetVO;
import com.example.agentdeepseek.asset.model.vo.FilePageVO;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 文件资产服务（asset 域对外门面，批次 4 抽取）。
 *
 * <p>职责：文件上传（远端 Files API + 本地副本双写）、分页列表、重命名、删除、
 * 云端文件浏览、消息引用建立与清理。所有出参脱敏且校验归属（userId）。</p>
 *
 * <p><b>跨域约定</b>：本接口是 asset 域唯一的对外入口。其他域（chat 的上下文组装、
 * conversation 的会话删除级联）不得直接注入本域的 Mapper，只能经这里的
 * {@link #referencesByConversation}、{@link #referencedAssetIds}、{@link #clearReferences}
 * 三个方法访问引用关系。</p>
 */
public interface FileAssetService {

    /** 上传单个文件（远端 Files API 优先，失败降级本地存储） */
    FileAssetVO upload(MultipartFile file, Long userId, String providerCode, String source);

    /** 上传内存字节（工具侧截图、编辑器粘贴等无 MultipartFile 的场景） */
    FileAssetVO uploadLocalBytes(byte[] bytes, String filename, Long userId,
                                 String providerCode, String source);

    /** 上传本地文件（已有磁盘文件，不重复读入内存） */
    FileAssetVO uploadLocalFile(Path path, String filename, Long userId,
                                String providerCode, String source);

    /**
     * 保存内存文本内容为本地资产（AI 生成的页面等文本类产物）。
     *
     * <p>与 {@link #uploadLocalBytes} 的区别：不做图片魔数校验（那会拒绝 html 等文本），
     * 由调用方显式给出 MIME；只落本地副本 + 写记录，不上传任何云端。</p>
     */
    FileAssetVO saveLocalBytes(byte[] bytes, String filename, Long userId, String mimeType, String source);

    /** 列表（游标分页，兼容旧前端调用） */
    List<FileAssetVO> list(Long userId, Long afterId, Integer limit, String order,
                           String keyword, String status, String storageType,
                           Long conversationId, boolean withRefs);

    /** 列表（页码分页，管理页使用） */
    FilePageVO listPaged(Long userId, int page, int pageSize, String order,
                         String keyword, String status, String storageType,
                         Long conversationId, boolean withRefs);

    /** 详情（校验归属） */
    FileAssetVO get(Long id, Long userId);

    /** 重命名显示名 */
    FileAssetVO rename(Long id, Long userId, String displayName);

    /** 删除（连带远端文件与本地副本） */
    void delete(Long id, Long userId);

    /** 浏览 Provider 云端文件（DeepSeek / Anthropic Files API） */
    CloudFileListVO listCloudFiles(String providerCode);

    /** 删除云端文件 */
    CloudFileDeleteResultVO deleteCloudFile(String fileId, String providerCode, Long userId);

    /** 当前 Provider 的能力声明（是否支持文件、大小上限等） */
    Map<String, Object> supported(String providerCode);

    /** 按 id 批量取本人名下的资产（越权即报错） */
    List<FileAsset> getOwnedAssets(List<Long> ids, Long userId);

    /** 解析本地文件路径（工具读取附件内容用） */
    Path resolveLocalFileForTool(Long assetId, Long userId);

    /** 建立「资产 → 会话/消息」引用，返回成功条数 */
    int linkToMessage(List<Long> fileAssetIds, Long userId, Long conversationId, Long messageId);

    /** 删除某资产在某会话下的引用（删轮次清理用），返回删除条数 */
    int clearAssetReference(Long fileAssetId, Long conversationId);

    /** 引用归零时清理文件本体 */
    void cleanupIfUnreferenced(Long fileAssetId);

    /** 重试历史遗留的孤儿文件清理 */
    void retryOrphanCleanup();

    /** 预览数据（本地路径 + MIME 类型） */
    PreviewData loadPreview(Long id, Long userId);

    // ==================== 引用关系（供其他域经门面访问，禁止直连本域 Mapper）====================

    /** 某会话的全部文件引用（chat 域重建桌面截图消息用） */
    List<FileReference> referencesByConversation(Long conversationId);

    /** 某会话引用到的资产 id 列表（conversation 域删除会话前收集） */
    List<Long> referencedAssetIds(Long conversationId);

    /** 清空某会话的全部文件引用（会话删除级联） */
    void clearReferences(Long conversationId);

    /** 预览数据 */
    record PreviewData(Path path, String mimeType) {
    }
}