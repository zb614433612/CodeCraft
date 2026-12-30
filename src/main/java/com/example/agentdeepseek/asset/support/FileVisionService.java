package com.example.agentdeepseek.asset.support;

import com.example.agentdeepseek.asset.mapper.FileAssetMapper;
import com.example.agentdeepseek.asset.model.entity.FileAsset;
import com.example.agentdeepseek.llm.support.ModelCapabilityRules;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 图像理解服务（M3）：把文件资产转换为 LLM 消息内容块（vision 注入链路）
 *
 * <h3>职责</h3>
 * <ol>
 *   <li>{@link #buildFileBlocks}：fileAssetIds → 内容块（支持 Files API → {@code file} 块；
 *       不支持 → 本地副本 base64 降级 {@code image_url} 块）；含数量/大小限额与缓存</li>
 *   <li>{@link #injectBlocksIntoTurnUserMessage}：把块注入<b>本轮那条</b>用户消息（content 数组化，幂等）</li>
 *   <li>{@link #appendVisionWarnings}：失效/跳过项的文本提示（不静默丢图）；拼进首个 text 块，
 *       配合 {@link #plainTextForDb} 保证内存态与库内纯文本一致</li>
 *   <li>{@link #supportsVisionModel}：模型 vision 能力判定（后端防线，M4 前端拦截的兜底）</li>
 * </ol>
 *
 * <h3>注入顺序铁律</h3>
 * 数组化必须在所有"字符串注入"（技能/附件提示/语言指令/detour）<b>之后</b>执行——
 * 上述注入均以 {@code (String) msg.get("content")} 强转方式拼接文本，数组化后再调用会 ClassCastException。
 *
 * <h3>块格式（DeepSeek / OpenAI 兼容）</h3>
 * <ul>
 *   <li>file 块：{@code {"type":"file","file_id":"file-api-..."}}（F1：经 file_id 引用不受 32MiB 单图限制）</li>
 *   <li>降级块：{@code {"type":"image_url","image_url":{"url":"data:<mime>;base64,...","detail":"auto"}}}
 *       （备选：DeepSeek 亦支持 file 块 file_data 内联形态，当前按通用 OpenAI 风格实现）</li>
 * </ul>
 */
@Slf4j
@Service
public class FileVisionService {

    /** 单次请求最多注入的图片数 */
    public static final int MAX_IMAGE_COUNT = 8;

    /** 降级路径（base64）总大小上限：32MiB（估算值 = 原文件大小 × base64 膨胀系数） */
    public static final long MAX_DEGRADED_BASE64_BYTES = 32L * 1024 * 1024;

    /** base64 膨胀系数（4/3 ≈ 1.34，取 1.37 留余量） */
    private static final double BASE64_OVERHEAD = 1.37;

    /** 支持的图片 MIME（对齐 Files API：JPEG/PNG/GIF/WebP） */
    public static final Set<String> SUPPORTED_IMAGE_MIME = Set.of(
            "image/jpeg", "image/png", "image/gif", "image/webp");

    private final FileAssetMapper fileAssetMapper;
    private final FileAssetStore fileAssetStore;
    private final FilesApiClientManager filesApiClientManager;

    /** 块缓存：providerCode::fileAssetId → block（防工具循环/后续轮次重复 IO 与编码） */
    private final Cache<String, Map<String, Object>> blockCache = Caffeine.newBuilder()
            .maximumSize(16)
            .expireAfterWrite(15, TimeUnit.MINUTES)
            .build();

    public FileVisionService(FileAssetMapper fileAssetMapper,
                             FileAssetStore fileAssetStore,
                             FilesApiClientManager filesApiClientManager) {
        this.fileAssetMapper = fileAssetMapper;
        this.fileAssetStore = fileAssetStore;
        this.filesApiClientManager = filesApiClientManager;
    }

    // ==================== 块构建 ====================

    /**
     * 构建图像内容块列表（按 Provider 能力分路）
     *
     * @param fileAssetIds 本地文件资产ID列表（当轮上传 + 历史引用）
     * @param userId       当前用户ID（"仅本人"校验）
     * @param providerCode 目标 Provider code
     * @return 块列表 + 警告列表（失效/超限项不静默丢弃）
     */
    public FileBlocksResult buildFileBlocks(List<Long> fileAssetIds, Long userId, String providerCode) {
        List<Map<String, Object>> blocks = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (fileAssetIds == null || fileAssetIds.isEmpty()) {
            return new FileBlocksResult(blocks, warnings);
        }
        boolean supportsFiles = filesApiClientManager.supportsFilesApi(providerCode);
        long degradedBytesAccum = 0;
        int accepted = 0;
        Set<Long> seen = new HashSet<>();

        for (Long assetId : fileAssetIds) {
            if (assetId == null || !seen.add(assetId)) {
                continue;
            }
            if (accepted >= MAX_IMAGE_COUNT) {
                warnings.add("图片数量超过上限（最多 " + MAX_IMAGE_COUNT + " 张），多余图片已忽略");
                break;
            }
            FileAsset asset = fileAssetMapper.selectById(assetId);
            if (asset == null || !asset.getUserId().equals(userId)) {
                warnings.add("图片 #" + assetId + " 不存在或无权访问，已跳过");
                continue;
            }
            String name = displayNameOf(asset);
            if (!"active".equals(asset.getStatus())) {
                warnings.add("图片「" + name + "」已失效（" + asset.getStatus() + "），已跳过");
                continue;
            }
            if (asset.getMimeType() == null || !SUPPORTED_IMAGE_MIME.contains(asset.getMimeType())) {
                warnings.add("图片「" + name + "」格式不支持（仅 JPEG/PNG/GIF/WebP），已跳过");
                continue;
            }

            String cacheKey = providerCode + "::" + assetId;
            Map<String, Object> cached = blockCache.getIfPresent(cacheKey);
            if (cached != null) {
                // 2026-12-17：返回副本，不把缓存里的对象交出去 —— 否则调用方（stripImageDetail）就地改写会污染缓存
                blocks.add(copyBlock(cached));
                accepted++;
                continue;
            }

            Map<String, Object> block;
            if (supportsFiles) {
                // 路径一：Provider 支持 Files API → file 块（经 file_id 引用）
                block = new LinkedHashMap<>();
                block.put("type", "file");
                block.put("file_id", asset.getFileId());
            } else {
                // 路径二：降级 → 本地副本 base64 → image_url 块
                Path path = fileAssetStore.resolve(asset.getLocalPath());
                if (path == null || !Files.exists(path)) {
                    warnings.add("图片「" + name + "」本地副本缺失，已跳过");
                    continue;
                }
                long estimated = (asset.getSize() == null ? 0 : (long) (asset.getSize() * BASE64_OVERHEAD)) + 128;
                if (degradedBytesAccum + estimated > MAX_DEGRADED_BASE64_BYTES) {
                    warnings.add("图片总大小超过降级上限（32MB），剩余图片已忽略");
                    break;
                }
                try {
                    byte[] bytes = Files.readAllBytes(path);
                    String base64 = Base64.getEncoder().encodeToString(bytes);
                    block = new LinkedHashMap<>();
                    block.put("type", "image_url");
                    Map<String, Object> imageUrl = new LinkedHashMap<>();
                    imageUrl.put("url", "data:" + asset.getMimeType() + ";base64," + base64);
                    imageUrl.put("detail", "auto");
                    block.put("image_url", imageUrl);
                    degradedBytesAccum += estimated;
                    log.info("图像降级注入（base64）: assetId={}, name={}, mime={}, bytes={}",
                            assetId, name, asset.getMimeType(), asset.getSize());
                } catch (IOException e) {
                    warnings.add("图片「" + name + "」读取失败，已跳过");
                    log.warn("读取图片本地副本失败: assetId={}, path={} - {}", assetId, path, e.getMessage());
                    continue;
                }
            }
            blockCache.put(cacheKey, block);
            blocks.add(copyBlock(block));
            accepted++;
            if (supportsFiles) {
                log.info("图像注入（file 块）: assetId={}, name={}, fileId={}", assetId, name, asset.getFileId());
            }
        }
        if (!blocks.isEmpty() || !warnings.isEmpty()) {
            log.info("图像块构建完成: provider={}, filesApi={}, blocks={}, warnings={}",
                    providerCode, supportsFiles, blocks.size(), warnings.size());
        }
        return new FileBlocksResult(blocks, warnings);
    }

    /**
     * 返回块的独立副本（2026-12-17 前缀断裂修复）。
     *
     * <p>块（含内层 image_url map）会被多方共享：缓存里的同一实例会进入不同轮次、不同消息。
     * 而适配器在请求出口会 {@code stripImageDetail(messages)}（去掉 image_url.detail）且是
     * <b>就地改写</b>（Bailian / MiMo / MiniMax）。旧实现直接把缓存实例交出去 → 一次剔除后缓存里的
     * 块永久缺 detail → 下一轮重建出的消息少 13 个字符（flatten 后的「, detail=auto」）
     * → 前缀断裂、整段缓存失效。</p>
     */
    private static Map<String, Object> copyBlock(Map<String, Object> block) {
        Map<String, Object> copy = new LinkedHashMap<>(block);
        Object imageUrl = copy.get("image_url");
        if (imageUrl instanceof Map<?, ?> inner) {
            copy.put("image_url", new LinkedHashMap<>(inner));
        }
        return copy;
    }

    // ==================== 注入（纯函数，供两处调用点复用） ====================

    /**
     * 把图像块注入<b>本轮那条用户消息</b>（content 数组化）
     *
     * <p><b>为什么不再倒序找第一条 user（2026-12-30）</b>：工具循环会在用户消息<u>之后</u>追加
     * 系统续写 user（{@code supplement_inject}）与截图注入 user（{@code desktop_inject}），
     * 倒序找到的第一条往往是这些注入消息。它们落库只存纯文本、重建时不会补回图片块
     * ——内存有图、库里没图，跳轮前缀从该条起断裂；而真正的用户消息丢了块，下一轮又由
     * {@code file_reference} 把图补回原位置，同一张图在两个位置来回跳。</p>
     *
     * <p>幂等：content 已是数组且含图片类块时视为已注入，直接返回成功。</p>
     *
     * @param messages   消息列表（就地修改）
     * @param blocks     图像块（可空/空则 no-op）
     * @param anchorText 锚点：本轮用户消息落库时的正文（用前缀匹配定位）；
     *                   为空时退化为「倒序第一条 user」，仅用于确实拿不到锚点的调用路径
     * @return 是否成功注入（false = 没找到锚点，调用方应放弃注入而不是塞到别的消息上）
     */
    @SuppressWarnings("unchecked")
    public static boolean injectBlocksIntoTurnUserMessage(List<Map<String, Object>> messages,
                                                           List<Map<String, Object>> blocks,
                                                           String anchorText) {
        if (messages == null || messages.isEmpty() || blocks == null || blocks.isEmpty()) {
            return false;
        }
        int index = findTurnUserIndex(messages, anchorText);
        if (index < 0) {
            log.warn("[vision] 未定位到本轮用户消息，已跳过图片块注入"
                    + "（呲到系统注入消息上会造成跳轮前缀断裂）: anchorLen={}",
                    anchorText == null ? -1 : anchorText.length());
            return false;
        }
        Map<String, Object> msg = messages.get(index);
        Object content = msg.get("content");
        if (content instanceof String text) {
            // 字符串 → 数组化：[{type:text,text:原文}, ...图像块]
            List<Object> parts = new ArrayList<>();
            Map<String, Object> textBlock = new LinkedHashMap<>();
            textBlock.put("type", "text");
            textBlock.put("text", text);
            parts.add(textBlock);
            parts.addAll(blocks);
            msg.put("content", parts);
            return true;
        }
        if (content instanceof List<?> list) {
            List<Object> parts = (List<Object>) list;
            // 幂等：重建阶段已按 file_reference 补过块，不重复加
            return parts.stream().anyMatch(FileVisionService::isImageBlock) || parts.addAll(blocks);
        }
        return false;
    }

    /**
     * 倒序定位本轮用户消息。
     *
     * <p>系统注入类 user（续写提示、截图通知）有固定前缀，与用户原文不可能相等，
     * 所以「正文以锚点开头」足以把它们排除在外。</p>
     *
     * @return 命中的下标；未命中返回 -1
     */
    private static int findTurnUserIndex(List<Map<String, Object>> messages, String anchorText) {
        String anchor = anchorText == null ? "" : anchorText.trim();
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> msg = messages.get(i);
            if (!"user".equals(msg.get("role"))) {
                continue;
            }
            if (anchor.isEmpty() || textOf(msg).startsWith(anchor)) {
                return i;
            }
        }
        return -1;
    }

    /** 取一条消息的纯文本形态（String 直接返回；数组拼出此中的 text 块） */
    private static String textOf(Map<String, Object> msg) {
        Object content = msg.get("content");
        if (content instanceof String s) {
            return s;
        }
        if (content instanceof List<?> list) {
            StringBuilder sb = new StringBuilder();
            for (Object item : list) {
                if (item instanceof Map<?, ?> block && "text".equals(block.get("type"))) {
                    Object t = block.get("text");
                    if (t != null) {
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return "";
    }

    /**
     * 把图片处理警告以文本提示形式附加到<b>本轮那条用户消息</b>（不静默丢图）
     *
     * <p>兼容 content 为 String（尾部追加）与数组（拼进首个 text 块）两种形态。</p>
     *
     * <p><b>数组形态为什么必须拼进首个 text 块、不能再新增一个块（2026-12-30）</b>：
     * DB 里存的是纯文本，重建时 {@code buildHistoryUserContent} 只会拼「DB 文本 + 图片块」。
     * 独立块只存在于内存 → 下一轮重建时那段警告文本根本不存在 → 该条起跳轮前缀断裂
     * （而带图消息的 content 在重建阶段就已经是数组了，这条路径几乎必踩）。
     * 并入首个 text 块后，{@link #plainTextForDb} 能取出完整文本回写 DB，
     * 内存态与重建态逐字一致。</p>
     *
     * <p><b>返回是否改写成功</b>：调用方拿这个结果决定要不要同步回库。改写与落库必须同锚点，
     * 否则会出现「内存改的是 A、库里更新的是 B」这种比断裂更糟的内容串行。</p>
     *
     * @param anchorText 锚点，同 {@link #injectBlocksIntoTurnUserMessage}
     */
    @SuppressWarnings("unchecked")
    public static boolean appendVisionWarnings(List<Map<String, Object>> messages, List<String> warnings,
                                               String anchorText) {
        if (messages == null || messages.isEmpty() || warnings == null || warnings.isEmpty()) {
            return false;
        }
        StringBuilder sb = new StringBuilder("\n\n---\n[系统提示] 图片处理警告：\n");
        for (String w : warnings) {
            sb.append("- ").append(w).append("\n");
        }
        sb.append("---\n");
        String text = sb.toString();

        int index = findTurnUserIndex(messages, anchorText);
        if (index < 0) {
            log.warn("[vision] 未定位到本轮用户消息，已跳过警告文本追加: warnings={}", warnings.size());
            return false;
        }
        Map<String, Object> msg = messages.get(index);
        Object content = msg.get("content");
        if (content instanceof String existing) {
            msg.put("content", existing + text);
            return true;
        }
        if (content instanceof List<?> list) {
            List<Object> parts = (List<Object>) list;
            for (Object item : parts) {
                if (item instanceof Map<?, ?> block && "text".equals(block.get("type"))) {
                    // 这些块由 ContextBuilder / 本类用 LinkedHashMap 构造，键恒为 String
                    Map<String, Object> mutable = (Map<String, Object>) block;
                    Object origin = mutable.get("text");
                    mutable.put("text", (origin == null ? "" : String.valueOf(origin)) + text);
                    return true;
                }
            }
            // 一个 text 块都没有（只有图块）：只能独立追加，但这条文本无表可回写，会丢
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "text");
            block.put("text", text);
            parts.add(block);
            log.warn("[vision] 本轮用户消息没有 text 块，警告只能独立追加（无法同步落库，下轮会丢）");
            return false;
        }
        return false;
    }

    /**
     * 取一条消息 content 的「可落库纯文本」形态。
     *
     * <p>给同步落库用：String 直接返回；数组取首个 text 块（图片块本来就不进库，
     * 由 {@code file_reference} 重建）；没有 text 块时返回 {@code null}，调用方应拒写。</p>
     */
    public static String plainTextForDb(Object content) {
        if (content instanceof String s) {
            return s;
        }
        if (content instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> block && "text".equals(block.get("type"))) {
                    Object t = block.get("text");
                    return t == null ? "" : String.valueOf(t);
                }
            }
        }
        return null;
    }

    /**
     * 判定内容块是否为图片类块（file / image_url / image）
     */
    private static boolean isImageBlock(Object item) {
        if (!(item instanceof Map<?, ?> block)) {
            return false;
        }
        Object type = block.get("type");
        return "file".equals(type) || "image_url".equals(type) || "image".equals(type);
    }

    // ==================== 模型能力判定 ====================

    /**
     * 模型 vision 能力判定（后端防线：带图但模型不支持 → 调用方抛明确异常）
     * <p>
     * 判定规则已迁移到 {@link ModelCapabilityRules#supportsVisionModel(String, String)}，
     * 由 {@code llm.model-capabilities.vision-rules} <b>配置驱动</b> ——
     * 新模型上线（如 Qwen4-VL / MiMo v3 / MiniMax M4）只需改配置，无需改代码发版。
     * </p>
     * <p>内置默认规则与历史硬编码行为完全等价（升级零行为变化）：
     * <ul>
     *   <li>deepseek：flash / vision / vl 系列支持，chat / reasoner 不支持</li>
     *   <li>火山方舟：deepseek 系文本模型不支持；豆包 seed / vision / vl 支持；其余宽松放行</li>
     *   <li>小米 MiMo：v2.5 系列原生多模态</li>
     *   <li>MiniMax：M3 / VL / abab 支持；M2.x 纯文本</li>
     *   <li>通义千问：VL / Omni 系列支持；qwen-plus / qwen-max 等纯文本不支持</li>
     *   <li>其他 Provider 与空模型名：宽松放行，由 API 层兜底报错</li>
     * </ul>
     * </p>
     */
    public static boolean supportsVisionModel(String providerCode, String model) {
        return ModelCapabilityRules.supportsVisionModel(providerCode, model);
    }

    // ==================== 内部工具 ====================

    private static String displayNameOf(FileAsset asset) {
        String name = asset.getDisplayName();
        if (name == null || name.isBlank()) {
            name = asset.getFilename();
        }
        return (name == null || name.isBlank()) ? ("#" + asset.getId()) : name;
    }

    /**
     * 块构建结果（blocks + warnings）
     */
    public record FileBlocksResult(List<Map<String, Object>> blocks, List<String> warnings) {
    }
}
