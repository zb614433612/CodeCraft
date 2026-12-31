package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.asset.model.vo.FileAssetVO;
import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.asset.service.MediaGenerationService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 图像生成工具（阿里百炼专属，按 Credits 计费）。
 *
 * <p>固定使用最强图像模型 {@code qwen-image-3.0-pro}（支持文生图与图生图/编辑）；
 * 只支持阿里百炼 Provider（Token Plan / 千问AI平台 / 按量百炼），
 * 非百炼 Provider 在请求级被剔除（见 {@code DeepSeekServiceImpl}），执行级再兜底拒绝。</p>
 *
 * <p>聊天图片输入链路：用户在聊天中上传的图片会以文件资产落库，上下文里带有
 * {@code [图片引用] ... file_asset_id=...} 标记；模型把该 ID 填进
 * {@code ref_image_file_asset_id}，这里读取本地副本转 Base64 data URI 后传给模型
 * （实测百炼接口直接接受 data URI，无需公网 URL / OSS）。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.NETWORK, affectsData = true,
        description = "图像生成（仅阿里百炼，Credits 计费）")
public class ImageGenerateTool implements Tool {

    private final ObjectMapper objectMapper;
    private final MediaGenerationService mediaService;
    private final FileAssetService fileAssetService;

    public ImageGenerateTool(ObjectMapper objectMapper, MediaGenerationService mediaService,
                             FileAssetService fileAssetService) {
        this.objectMapper = objectMapper;
        this.mediaService = mediaService;
        this.fileAssetService = fileAssetService;
    }

    @Override
    public String getName() {
        return "image_generate";
    }

    @Override
    public String getDescription() {
        return "【适用场景】根据文字描述生成图片，或在用户上传图片的基础上做图生图编辑（改风格/换背景/局部修改）。"
                + "固定使用阿里百炼最强图像模型 " + MediaGenerationService.IMAGE_MODEL + "（支持文生图与图生图编辑）。"
                + "【可用条件】仅当当前 Provider 是阿里百炼（含 Token Plan / 千问AI平台镜像 / 按量百炼）时可用；其他 Provider 下本工具不会出现在工具列表中。"
                + "【计费】按阿里百炼 Credits 计费（按次抵扣，非 token 计费），结果会明确标注 Credits 计费。"
                + "【图片输入怎么传】① 用户本轮在聊天里上传的图片：上下文里有 [图片引用] 标记列出 file_asset_id，"
                + "把该数字填入 ref_image_file_asset_id 即可；② 也支持 ref_image 传图片 URL 或本地路径。"
                + "【与 image_generate 相关的产物】生成的图片会保存到工作区 .codecraft/generated-media/ 并登记为文件资产，"
                + "返回的资产ID 可在后续调用里作为 ref_image_file_asset_id 继续编辑。"
                + "【可选参数】size（宽*高；像素面积 512*512~2048*2048、宽高比 1:8~8:1，不传由模型按提示词自动推荐分辨率）、"
                + "n（输出张数 1~6，默认 1）、negative_prompt、prompt_extend、"
                + "enable_thinking（改写提示词时是否思考，仅 prompt_extend 开启时生效）、watermark、seed。"
                + "【多张怎么调】同一提示词的多个变体：一次调用传 n（2~6），一次请求出多张，不要循环调用；"
                + "内容不同的多张（例如「一张橘猫、一张蓝猫」）必须各调用一次——n 只对同一提示词出变体，不会换主体。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("description", "阿里百炼图像生成（qwen-image-3.0-pro，Credits 计费）");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode prompt = properties.putObject("prompt");
        prompt.put("type", "string");
        prompt.put("description", "【必填】图片描述或编辑指令（例如「一只白色背景上的红色苹果，扁平插画风格」/「把图中的红色方块改成蓝色」）");

        ObjectNode refAssetId = properties.putObject("ref_image_file_asset_id");
        refAssetId.put("type", "integer");
        refAssetId.put("description", "【可选】参考图文件资产 ID（图生图/编辑）。用户本轮聊天上传的图片可从上下文 [图片引用] 里的 file_asset_id 取；与 ref_image 二选一");

        ObjectNode refImage = properties.putObject("ref_image");
        refImage.put("type", "string");
        refImage.put("description", "【可选】参考图 URL / 本地文件路径 / data URI；与 ref_image_file_asset_id 二选一");

        ObjectNode size = properties.putObject("size");
        size.put("type", "string");
        size.put("description", "【可选】输出尺寸，格式「宽*高」（如 1024*1024、1280*720、720*1280）；"
                + "像素面积须在 512*512~2048*2048 之间、宽高比 1:8~8:1；不传则由模型按提示词自动推荐分辨率");

        ObjectNode count = properties.putObject("n");
        count.put("type", "integer");
        count.put("description", "【可选】输出张数 1~6，默认 1；多个时每张分别落盘并登记为文件资产。"
                + "只对同一提示词出多个变体；内容不同的图片请分别调用（每次一个提示词）");

        ObjectNode enableThinking = properties.putObject("enable_thinking");
        enableThinking.put("type", "boolean");
        enableThinking.put("description", "【可选】提示词改写时是否开启思考（官方默认开启）：开启后画质可能更好但更慢；"
                + "仅在 prompt_extend 开启时生效");

        ObjectNode negative = properties.putObject("negative_prompt");
        negative.put("type", "string");
        negative.put("description", "【可选】反向提示词，描述不希望出现的内容（如「模糊，低清晰度」）");

        ObjectNode promptExtend = properties.putObject("prompt_extend");
        promptExtend.put("type", "boolean");
        promptExtend.put("description", "【可选】是否开启提示词智能改写：官方默认开启（想保留原提示词/省时间可传 false）");

        ObjectNode watermark = properties.putObject("watermark");
        watermark.put("type", "boolean");
        watermark.put("description", "【可选】是否在图片上添加水印（默认 false）");

        ObjectNode seed = properties.putObject("seed");
        seed.put("type", "integer");
        seed.put("description", "【可选】随机种子，便于复现同一张图");

        parameters.set("properties", properties);
        parameters.putArray("required").add("prompt");
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        // 执行级兜底：仅阿里百炼可用（防子 Agent / 技能 / 历史旧调用绕过请求级过滤）
        if (mediaService == null || !mediaService.isAvailable(ToolContext.getProviderCode())) {
            return "【不支持】当前 Provider 不是阿里百炼，无法调用图像生成（image_generate 仅支持阿里百炼 / Token Plan / 千问AI平台）。"
                    + "请改用其他方式，或让用户切换到阿里百炼 Provider 后重试。";
        }

        String prompt = text(arguments, "prompt");
        if (prompt.isEmpty()) {
            return "【参数缺失】请提供 prompt（图片描述或编辑指令）。";
        }
        if (hasField(arguments, "ref_image_file_asset_id")
                && optionalLong(arguments, "ref_image_file_asset_id") == null) {
            return "【参数错误】ref_image_file_asset_id 必须是整数文件资产 ID（上下文 [图片引用] 里的 file_asset_id）。";
        }
        if (hasField(arguments, "seed") && optionalLong(arguments, "seed") == null) {
            return "【参数错误】seed 必须是整数。";
        }

        String referenceImage = null;
        try {
            referenceImage = resolveReferenceImage(arguments);
        } catch (IllegalArgumentException e) {
            return "【参数错误】" + e.getMessage();
        }

        String size = text(arguments, "size");
        if (!size.isEmpty() && !size.matches("\\d+\\*\\d+")) {
            return "【参数错误】size 格式应为「宽*高」，例如 1024*1024。";
        }
        if (!size.isEmpty()) {
            String sizeError = validateSize(size);
            if (sizeError != null) {
                return "【参数错误】" + sizeError;
            }
        }
        Integer n = optionalInt(arguments, "n");
        if (hasField(arguments, "n") && n == null) {
            return "【参数错误】n 必须是整数（1~6，默认 1）。";
        }
        if (n != null && (n < 1 || n > 6)) {
            return "【参数错误】n 只能是 1~6 之间的整数。";
        }

        MediaGenerationService.ImageRequest request = new MediaGenerationService.ImageRequest(
                prompt,
                referenceImage,
                size.isEmpty() ? null : size,
                textOrNull(arguments, "negative_prompt"),
                optionalBoolean(arguments, "prompt_extend"),
                optionalBoolean(arguments, "watermark"),
                optionalLong(arguments, "seed"),
                n,
                optionalBoolean(arguments, "enable_thinking")
        );

        MediaGenerationService.ImageResult result;
        try {
            String brief = prompt.length() > 30 ? prompt.substring(0, 30) + "…" : prompt;
            ToolContext.reportProgress("generating",
                    (referenceImage == null ? "正在绘制：" : "正在编辑图片：") + brief);
            result = mediaService.generateImage(ToolContext.getProviderCode(), request);
        } catch (RuntimeException e) {
            log.error("图像生成失败: provider={}, promptLen={}", ToolContext.getProviderCode(), prompt.length(), e);
            return "【图像生成失败】" + e.getMessage();
        }

        // 立即下载（结果 URL 约 24 小时过期）：n>1 时逐张落盘并登记资产
        ToolContext.reportProgress("downloading", "图片已生成，正在保存…");
        List<String> imageUrls = resolveImageUrls(result);
        if (imageUrls.isEmpty()) {
            return "【图像生成失败】模型未返回图片地址（requestId=" + result.requestId() + "）";
        }

        Path dir = MediaInputSupport.generatedDir();
        List<SavedImage> saved = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (int i = 0; i < imageUrls.size(); i++) {
            String url = imageUrls.get(i);
            try {
                byte[] bytes = mediaService.downloadBytes(url);
                String mime = MediaInputSupport.detectImageMime(bytes);
                String ext = MediaInputSupport.imageExtension(mime);
                String seq = imageUrls.size() > 1 ? "-" + (i + 1) : "";
                String filename = "image-" + MediaInputSupport.timestamp() + "-"
                        + MediaInputSupport.shortId() + seq + ext;
                Path file = dir.resolve(filename);
                Files.write(file, bytes);
                saved.add(new SavedImage(file, registerAsset(bytes, filename)));
            } catch (Exception e) {
                log.error("下载/保存生成图片失败: index={}, url={}", i + 1, url, e);
                failed.add("第 " + (i + 1) + " 张：" + e.getMessage() + "（临时地址：" + url + "）");
            }
        }
        if (saved.isEmpty()) {
            return "【图像下载失败】图片已生成但下载失败：" + String.join("；", failed);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("【图像生成成功】\n");
        sb.append("模型：").append(MediaGenerationService.IMAGE_MODEL).append("\n");
        sb.append("提示词：").append(prompt.length() > 200 ? prompt.substring(0, 200) + "…" : prompt).append("\n");
        if (referenceImage != null) {
            sb.append("输入图片：").append(referenceImage.startsWith("data:") ? "已按 Base64 传入（1 张）" : referenceImage).append("\n");
        }
        // 首张必须用「键：值」行首格式：前端卡片按 ^键： 解析且只扫前 16 行，带 [1] 前缀会导致卡片取不到图
        SavedImage first = saved.get(0);
        appendImageBlock(sb, "", first);
        Map<String, Object> usage = result.usage();
        Object w = usage.get("output_width");
        Object h = usage.get("output_height");
        if (w != null && h != null) {
            sb.append("尺寸：").append(w).append("×").append(h).append("\n");
        }
        if (size != null && !size.isEmpty()) {
            sb.append("请求尺寸：").append(size).append("\n");
        }
        if (saved.size() > 1) {
            sb.append("数量：").append(saved.size()).append(" 张\n");
            sb.append("其余图片：\n");
            for (int i = 1; i < saved.size(); i++) {
                appendImageBlock(sb, "[" + (i + 1) + "] ", saved.get(i));
            }
        }
        if (!failed.isEmpty()) {
            sb.append("下载失败：").append(String.join("；", failed)).append("\n");
        }
        sb.append("计费：阿里百炼 Credits（按次抵扣，非 token 结算）\n");
        Long firstAssetId = first.assetId();
        if (firstAssetId != null) {
            sb.append("下一步：如需继续编辑这张图，把 资产ID=").append(firstAssetId)
                    .append(" 填进 ref_image_file_asset_id 再次调用本工具即可。");
        }
        log.info("图像生成工具完成: 张数={}, 首张文件={}, size={}x{}",
                saved.size(), MediaInputSupport.displayPath(first.file()), w, h);
        return sb.toString();
    }

    /** 已落盘并登记的一张结果图片 */
    private record SavedImage(Path file, Long assetId) {
    }

    /** 追加一张结果图的「键：值」行（prefix 为空=首张，前端按行首键取值） */
    private static void appendImageBlock(StringBuilder sb, String prefix, SavedImage img) {
        sb.append(prefix).append("文件：").append(MediaInputSupport.displayPath(img.file())).append("\n");
        sb.append(prefix).append("绝对路径：").append(img.file().toAbsolutePath()).append("\n");
        if (img.assetId() != null) {
            sb.append(prefix).append("资产ID：").append(img.assetId()).append("\n");
            sb.append(prefix).append("预览：/api/files/").append(img.assetId()).append("/preview\n");
        }
    }

    /** 收集全部结果图片地址（多图按返回顺序；单图兼容旧字段） */
    private static List<String> resolveImageUrls(MediaGenerationService.ImageResult result) {
        if (result == null) {
            return List.of();
        }
        if (result.imageUrls() != null && !result.imageUrls().isEmpty()) {
            List<String> urls = new ArrayList<>();
            for (String url : result.imageUrls()) {
                if (url != null && !url.isBlank()) {
                    urls.add(url);
                }
            }
            return urls;
        }
        String single = result.imageUrl();
        return single == null || single.isBlank() ? List.of() : List.of(single);
    }

    /** 登记为文件资产（聊天内可预览、后续可作参考图）；失败不影响主结果 */
    private Long registerAsset(byte[] bytes, String filename) {
        if (fileAssetService == null || ToolContext.getUserId() == null) {
            return null;
        }
        try {
            FileAssetVO vo = fileAssetService.uploadLocalBytes(
                    bytes, filename, ToolContext.getUserId(), ToolContext.getProviderCode(), "image_generate");
            return vo == null ? null : vo.getId();
        } catch (Exception e) {
            log.warn("登记生成图片为文件资产失败（已落盘，不影响结果）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 校验 size 是否落在官方支持范围（像素面积 512*512 ~ 2048*2048，宽高比 1:8 ~ 8:1）。
     *
     * <p>口径来自百炼「千问-图像生成与编辑 API 参考」size 参数说明（2026-12-30 版）；
     * 提前拦下可以省掉一次注定 400 的付费请求。返回 null 表示通过。</p>
     */
    private static String validateSize(String size) {
        String[] parts = size.split("\\*");
        long w;
        long h;
        try {
            w = Long.parseLong(parts[0]);
            h = Long.parseLong(parts[1]);
        } catch (RuntimeException e) {
            return "size 格式应为「宽*高」，例如 1024*1024。";
        }
        if (w <= 0 || h <= 0) {
            return "size 的宽高必须是正整数，例如 1024*1024。";
        }
        // 先卡单边上限再乘：避免 w*h 溢出 long 后绕开面积校验
        long maxSide = 2048L * 2048;
        if (w > maxSide || h > maxSide) {
            return "size 超出官方支持范围：单边不能超过 " + maxSide + " 像素（当前 " + w + "*" + h + "）。";
        }
        long area = w * h;
        if (area < 512L * 512 || area > maxSide) {
            return "size 超出官方支持范围：像素面积须在 512*512~2048*2048 之间（当前 " + w + "*" + h + "）。";
        }
        if (Math.max(w, h) > Math.min(w, h) * 8) {
            return "size 宽高比超出官方支持范围：长边与短边之比不能超过 8:1（当前 " + w + "*" + h + "）。";
        }
        return null;
    }

    /**
     * 解析参考图片：file_asset_id 优先 → ref_image（URL/路径/data URI）→ 本轮唯一用户图片自动兜底。
     */
    private String resolveReferenceImage(JsonNode arguments) {
        Long refAssetId = optionalLong(arguments, "ref_image_file_asset_id");
        if (refAssetId != null) {
            return MediaInputSupport.assetToDataUri(fileAssetService, refAssetId, ToolContext.getUserId());
        }
        String raw = text(arguments, "ref_image");
        if (!raw.isEmpty()) {
            return MediaInputSupport.resolveImageInput(raw);
        }
        // 兜底：本轮用户只发了 1 张图，模型没显式传 ID 时直接用它
        List<Long> turnImages = ToolContext.getTurnImageAssetIds();
        if (turnImages != null && turnImages.size() == 1) {
            return MediaInputSupport.assetToDataUri(fileAssetService, turnImages.get(0), ToolContext.getUserId());
        }
        return null;
    }

    private static String text(JsonNode args, String field) {
        if (args == null) return "";
        return args.path(field).asText("").trim();
    }

    /** 字段存在且非 null（空字符串视为未传） */
    private static boolean hasField(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return false;
        JsonNode node = args.get(field);
        return !(node.isTextual() && node.asText("").trim().isEmpty());
    }

    private static String textOrNull(JsonNode args, String field) {
        String v = text(args, field);
        return v.isEmpty() ? null : v;
    }

    private static Boolean optionalBoolean(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return null;
        return args.path(field).asBoolean(false);
    }

    private static Integer optionalInt(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return null;
        JsonNode node = args.get(field);
        if (node.isTextual()) {
            String v = node.asText("").trim();
            if (v.isEmpty()) return null;
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (node.isNumber()) return node.asInt();
        return null;
    }

    private static Long optionalLong(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return null;
        JsonNode node = args.get(field);
        if (node.isTextual()) {
            String v = node.asText("").trim();
            if (v.isEmpty()) return null;
            try {
                return Long.parseLong(v);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (node.isNumber()) return node.asLong();
        return null;
    }
}
