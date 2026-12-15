package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.DeleteFileConfig;
import com.example.agentdeepseek.knowledge.service.projectcontext.ProjectContextProvider;
import com.example.agentdeepseek.workspace.support.TrashService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.DeleteBoundary;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.tool.postedit.Diagnostic;
import com.example.agentdeepseek.tool.postedit.Formatter;
import com.example.agentdeepseek.tool.postedit.PostEditPipeline;
import com.example.agentdeepseek.util.DiffUtil;
import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 文件写入工具 — 合并 write_file / edit_file / delete_file
 * 通过 action 参数区分操作，覆盖全量写入、精准编辑、文件删除三大能力。
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.WRITE, affectsData = true, isPathSensitive = true,
        modifiesFiles = true, description = "文件写入/编辑/删除")
public class FileWriterTool implements Tool {

    // ============ write 常量 ============
    private static final long MAX_CONTENT_SIZE = 50 * 1024 * 1024;

    // ============ edit 常量 ============
    private static final com.github.benmanes.caffeine.cache.Cache<Path, ReentrantLock> FILE_LOCKS =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .maximumSize(1000)
                    .expireAfterAccess(java.time.Duration.ofMinutes(30))
                    .build();
    private static final int MAX_FUZZY_RESULTS = 10;
    private static final int MAX_DIFF_LINES = 50;

    // ============ 注入依赖 ============
    private final ObjectMapper objectMapper;
    private final Formatter formatter;
    private final Diagnostic diagnostic;
    private final PostEditPipeline postEditPipeline;
    private final DeleteFileConfig deleteFileConfig;
    /** 回收站服务：项目外删除强制走系统回收站（可恢复） */
    private final TrashService trashService;
    /** 项目上下文注入层：写成功后给「项目说明书」追加一句留痕提醒（只读，不创建目录） */
    private final ProjectContextProvider projectContextProvider;

    public FileWriterTool(ObjectMapper objectMapper,
                          ObjectProvider<Formatter> formatterProvider,
                          ObjectProvider<Diagnostic> diagnosticProvider,
                          PostEditPipeline postEditPipeline,
                          DeleteFileConfig deleteFileConfig,
                          TrashService trashService,
                          ProjectContextProvider projectContextProvider) {
        this.objectMapper = objectMapper;
        this.formatter = formatterProvider.getIfAvailable();
        this.diagnostic = diagnosticProvider.getIfAvailable();
        this.postEditPipeline = postEditPipeline;
        this.deleteFileConfig = deleteFileConfig;
        this.trashService = trashService;
        this.projectContextProvider = projectContextProvider;
    }

    // ==================== Tool 接口 ====================

    @Override
    public String getName() {
        return "file_writer";
    }

    @Override
    public String getDescription() {
        return "【适用场景】文件修改一站式工具，通过 action 参数选择操作模式。\n"
                + "⚠️ 调用示例：{\"action\":\"write\",\"file_path\":\"...\",\"content\":\"...\"} | "
                + "{\"action\":\"edit\",\"file_path\":\"...\",\"old_text\":\"...\",\"new_text\":\"...\"}\n"
                + "【action 说明】\n"
                + "  write  — 创建新文件或覆盖已有文件（content 是完整内容）\n"
                + "  edit   — 对已有文件局部精准替换；支持一次改多处（edits 数组）\n"
                + "  delete — 删除文件或目录\n"
                + "【使用方式】\n"
                + "  write: 提供 file_path + content，文件不存在则新建，已存在且 force=true 则覆盖\n"
                + "  edit:  单处 file_path + old_text（new_text 可选，省略=删除）；**多处 file_path + edits=[{old_text,new_text}, ...]，此时无需 old_text/new_text**\n"
                + "         ⚠️ 同一文件要改 2 处以上必须用 edits 一次改完，不要改一处调一次"
                + "（实测一个文件被改 22 次，每次都要重发整个上下文）\n"
                + "  delete: 传入 path，删除文件或目录。项目内直接删除；项目外移入系统回收站（可恢复）；"
                + "若回收站被配置关闭或系统不支持，项目外删除会被拒绝\n"
                + "【注意事项】\n"
                + "  1) edit 的 old_text 建议先从 file_explorer(action=read) 复制（至少 3~5 行）\n"
                + "  2) 批量 edits 是原子的：任一处未匹配 / 匹配到多处 / 区间重叠，整批不写入，不会留下改了一半的文件\n"
                + "  2) write 覆盖已有文件需 force=true，否则安全拦截\n"
                + "  3) delete 拒绝删除项目根目录、受保护目录、磁盘根目录、用户主目录与系统目录\n"
                + "  4) 项目外路径也可读写，成功结果会标注「⚠️ 项目外操作」；"
                + "但项目外文件不创建代码快照，改动无法通过回滚恢复\n"
                + "  5) action 必填不可省略！";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");

        // === action（公共必填） ===
        ObjectNode action = props.putObject("action");
        action.put("type", "string");
        action.put("description", "【必填】操作类型。write=全量创建/覆盖；edit=精准局部替换；delete=删除文件/目录。");
        ArrayNode actionEnum = action.putArray("enum");
        actionEnum.add("write");
        actionEnum.add("edit");
        actionEnum.add("delete");

        // === write/edit 共用 ===
        ObjectNode filePath = props.putObject("file_path");
        filePath.put("type", "string");
        filePath.put("description", "【write/edit 时必填】文件路径。示例：'src/main/java/com/example/Demo.java'。");

        // === write 专属 ===
        ObjectNode content = props.putObject("content");
        content.put("type", "string");
        content.put("description", "【write 时必填】文件的完整内容（非增量补丁）。新建文件时写完整代码；覆盖已有文件时提供替换后的全部内容。上限 52428800 字符（按字符计数，中文同样占 1 个字符）。");

        ObjectNode force = props.putObject("force");
        force.put("type", "boolean");
        force.put("description", "【write 可选，默认 false】是否强制覆盖已存在的文件。保护机制防止误覆盖，确认覆盖请设 true。");

        ObjectNode format = props.putObject("format");
        format.put("type", "boolean");
        format.put("description", "【write 可选，默认 true】写入后是否自动格式化代码。非代码文件（.txt/.json/.xml）建议设 false。");

        ObjectNode skipLsp = props.putObject("skip_lsp");
        skipLsp.put("type", "boolean");
        skipLsp.put("description", "【write 可选，默认 false】是否跳过写入后的代码诊断。非代码文件建议设 true。");

        // === edit 专属 ===
        ObjectNode editsProp = props.putObject("edits");
        editsProp.put("type", "array");
        editsProp.put("description", "【edit 可选，强烈推荐】一次替换多处：对象数组，每项 {old_text, new_text}。"
                + "要改同一个文件的多个位置时**务必用它**——一次调用改完全部，不要改一处调一次。"
                + "任一处匹配失败或匹配到多个位置时整批不写入（不会留下改了一半的文件）。"
                + "示例：edits=[{\"old_text\":\"旧A\",\"new_text\":\"新A\"},{\"old_text\":\"旧B\",\"new_text\":\"新B\"}]");
        ObjectNode editItem = editsProp.putObject("items");
        editItem.put("type", "object");
        ObjectNode editItemProps = editItem.putObject("properties");
        editItemProps.putObject("old_text").put("type", "string").put("description", "要替换的原文（需在文件中唯一）");
        editItemProps.putObject("new_text").put("type", "string").put("description", "替换后的文本，空串表示删除");
        ArrayNode editItemRequired = editItem.putArray("required");
        editItemRequired.add("old_text");

        ObjectNode oldText = props.putObject("old_text");
        oldText.put("type", "string");
        oldText.put("description", "【edit 时必填】文件中要替换的原始文本。建议从 file_explorer(action=read) 返回内容中直接复制，至少 3~5 行。");

        ObjectNode newText = props.putObject("new_text");
        newText.put("type", "string");
        newText.put("description", "【edit 可选，默认为空】替换后的新文本。为空表示删除 old_text 匹配到的内容。");

        // === delete 专属 ===
        ObjectNode delPath = props.putObject("path");
        delPath.put("type", "string");
        delPath.put("description", "【delete 时必填】要删除的文件或目录路径。示例：'src/main/java/com/example/OldFile.java'。"
                + "也接受项目外绝对路径（如桌面文件），此时会移入系统回收站而不是永久删除。");

        ObjectNode delConfirm = props.putObject("confirm");
        delConfirm.put("type", "boolean");
        delConfirm.put("description", "【delete 可选】目录条目数超过安全阈值时，先向用户确认，再传 true 重试以继续删除。");

        ArrayNode required = root.putArray("required");
        required.add("action");
        return root;
    }

    // ==================== 执行入口 ====================

    @Override
    public String execute(JsonNode arguments) {
        String action = arguments.path("action").asText("");
        if (action.isEmpty()) {
            return "【参数缺失】'action' 参数缺失或为空。file_writer 的 action 必须设为 'write' / 'edit' / 'delete' 之一。\n"
                    + "正确示例：{ \"action\": \"write\", \"file_path\": \"Demo.java\", \"content\": \"...\" }\n"
                    + "错误示例：{ \"file_path\": \"Demo.java\", \"content\": \"...\" } ← 缺少 action！";
        }
        return switch (action) {
            case "write"  -> doWrite(arguments);
            case "edit"   -> doEdit(arguments);
            case "delete" -> doDelete(arguments);
            default -> "❌ 错误：未知的 action '" + action + "'，仅支持 write / edit / delete 三种取值，请改为其中之一。";
        };
    }

    // ================================================================
    //                      action=write
    // ================================================================

    private String doWrite(JsonNode args) {
        String filePathStr = args.path("file_path").asText();
        String contentStr = args.path("content").asText();
        boolean forceFlag = args.path("force").asBoolean(false);
        boolean autoFormat = args.path("format").asBoolean(true);
        boolean skipLspFlag = args.path("skip_lsp").asBoolean(false);

        if (filePathStr.isEmpty()) {
            return "【参数缺失】action=write 需要 file_path 参数。示例：file_path='src/main/java/com/example/Demo.java'";
        }
        if (!args.has("content") || args.path("content").isNull()) {
            return "【参数缺失】action=write 需要 content 参数。请提供要写入的完整文件内容。";
        }
        if (contentStr.length() > MAX_CONTENT_SIZE) {
            return "【内容超限】content 大小 " + contentStr.length() + " 字符，超过上限 " + MAX_CONTENT_SIZE + " 字符。建议拆分为多个小文件。";
        }

        Path filePath = resolvePath(filePathStr);
        boolean exists = Files.exists(filePath);

        if (exists) {
            if (!Files.isWritable(filePath)) {
                return "【权限不足】文件不可写 - " + filePath.toAbsolutePath()
                        + "\n建议：检查文件是否被其他进程占用，或修改文件权限后重试。";
            }
            if (!forceFlag) {
                long fileSize = 0, lineCount = 0;
                try { fileSize = Files.size(filePath); lineCount = Files.readAllLines(filePath).size(); } catch (IOException ignored) {}
                return "【安全拦截】文件已存在且 force 未设为 true。\n"
                        + "文件路径：" + filePath.toAbsolutePath() + "\n"
                        + "文件信息：" + fileSize + " 字节，" + lineCount + " 行\n"
                        + "方案一：设置 force=true 强制覆盖\n"
                        + "方案二：如果只改几行代码，改用 action=edit 精准替换（更安全）";
            }
        }

        Path parent = filePath.getParent();
        if (parent != null && Files.exists(parent) && !Files.isWritable(parent)) {
            return "【权限不足】父目录不可写 - " + parent.toAbsolutePath();
        }

        String oldContent = "";
        if (exists) {
            try { oldContent = FileEncodingDetector.readString(filePath); } catch (IOException e) { log.warn("读取原文件失败: {}", e.getMessage()); }
        }
        String normalizedOld = normalizeLineEndings(oldContent);
        String normalizedNew = normalizeLineEndings(contentStr);

        try {
            if (parent != null && !Files.exists(parent)) Files.createDirectories(parent);

            boolean hasBom = false;
            boolean contentHasBom = !contentStr.isEmpty() && contentStr.charAt(0) == '\uFEFF';
            if (exists && !contentHasBom) {
                byte[] header = new byte[3];
                try (InputStream is = Files.newInputStream(filePath)) {
                    if (is.read(header) >= 3
                            && (header[0] & 0xFF) == 0xEF && (header[1] & 0xFF) == 0xBB && (header[2] & 0xFF) == 0xBF)
                        hasBom = true;
                }
            }
            if (hasBom) {
                byte[] bom = {(byte)0xEF, (byte)0xBB, (byte)0xBF};
                byte[] contentBytes = contentStr.getBytes(StandardCharsets.UTF_8);
                byte[] full = new byte[bom.length + contentBytes.length];
                System.arraycopy(bom, 0, full, 0, bom.length);
                System.arraycopy(contentBytes, 0, full, bom.length, contentBytes.length);
                Files.write(filePath, full, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } else {
                // 保持原文件编码写回（GBK 等非 UTF-8 文件不被强制转码），新文件默认 UTF-8
                writeFilePreservingEncoding(filePath, contentStr);
            }

            long fileSize = Files.size(filePath);
            String absPath = filePath.toAbsolutePath().toString();
            log.info("写入文件成功: {} ({} bytes)", absPath, fileSize);

            DiffUtil.DiffResult diffResult = DiffUtil.diff(normalizedOld, normalizedNew);

            String formatMsg = "";
            if (autoFormat && formatter != null) {
                formatMsg = formatter.format(filePath).toDisplay();
            }
            String diagMsg = "";
            if (!skipLspFlag && diagnostic != null) {
                diagMsg = diagnostic.diagnose(filePath).toDisplay();
            }

            StringBuilder sb = new StringBuilder();
            sb.append("✅ 写入成功：").append(absPath).append("\n");
            sb.append("大小：").append(formatSize(fileSize)).append("\n");
            sb.append("内容长度：").append(contentStr.length()).append(" 字符\n");
            if (exists && diffResult.hasChanges()) {
                sb.append(diffResult.toSummary()).append("\n");
                if (!diffResult.diffPreview().isEmpty()) sb.append("\n变更预览：\n").append(diffResult.diffPreview()).append("\n");
            } else if (!exists) {
                sb.append("操作：新建文件\n");
            }
            if (!formatMsg.isEmpty()) sb.append("\n").append(formatMsg);
            if (!diagMsg.isEmpty()) sb.append("\n").append(diagMsg);
            // 项目说明书留痕：允许用户要求改，但要在结果里看得见（详见 ProjectContextProvider#agentsDocWriteNotice）
            String agentsNotice = projectContextProvider.agentsDocWriteNotice(absPath);
            if (agentsNotice != null) sb.append(agentsNotice);
            sb.append("\n").append(DiffUtil.toJsonSnippet(diffResult, absPath, fileSize));
            return appendOutsideNotice(sb.toString(), filePath);

        } catch (IOException e) {
            log.error("写入文件失败: {}", filePath, e);
            return "【写入失败】" + e.getMessage() + "\n建议：检查磁盘空间、文件权限、路径合法性。";
        }
    }

    // ================================================================
    //                      action=edit
    // ================================================================

    private String doEdit(JsonNode args) {
        String filePathStr = args.path("file_path").asText();
        String oldTextStr = args.path("old_text").asText();
        String newTextStr = args.path("new_text").asText();
        JsonNode editsNode = args.path("edits");

        if (filePathStr.isEmpty()) {
            return "【参数缺失】action=edit 需要 file_path 参数。示例：file_path='src/main/java/com/example/Demo.java'";
        }

        // 批量模式：一次改多处。改同一文件的多个位置时必须走这里——
        // 实测「改一处调一次」在一个文件上累计了 22 次调用，每次都要重发整个上下文。
        if (editsNode.isArray() && editsNode.size() > 0) {
            return doEditBatch(filePathStr, editsNode);
        }

        if (oldTextStr.isEmpty()) {
            return "【参数缺失】action=edit 需要 old_text 参数。请先用 file_explorer(action=read) 读取文件，然后从返回内容中直接复制要替换的代码段。";
        }

        Path filePath = resolvePath(filePathStr);
        if (!Files.exists(filePath)) {
            return "【文件不存在】" + filePath.toAbsolutePath() + "\nedit 只能修改已有文件——如需创建新文件，请使用 action=write。";
        }
        if (!Files.isRegularFile(filePath)) {
            return "【路径类型错误】" + filePath.toAbsolutePath() + " 不是普通文件。";
        }
        if (!Files.isWritable(filePath)) {
            return "【权限不足】文件不可写 - " + filePath.toAbsolutePath();
        }

        Path normalizedPath = filePath.normalize();
        ReentrantLock fileLock = FILE_LOCKS.get(normalizedPath, k -> new ReentrantLock());
        fileLock.lock();
        try {
            return executeReplace(filePath, oldTextStr, newTextStr);
        } finally {
            fileLock.unlock();
        }
    }

    /**
     * 批量替换：一次调用改同一文件的多个位置。
     *
     * <p><b>为什么必须有（会话实测）</b>：CommandTool.java 在一次改造里被编辑了 22 次——每改一处一次调用。
     * 每次调用都要重发整个上下文（约 0.1 元），22 次约 2.2 元；而一次批量替换的输入总量几乎相同。
     * 这是「按轮次算钱」最典型的浪费。</p>
     *
     * <p><b>原子性</b>：任何一处未匹配 / 匹配到多个位置 / 区间重叠，整批不写入。
     * 只改一半的文件比不改更危险——模型会以为已经改完了。</p>
     *
     * <p><b>定位与替换</b>：全部在原文快照上定位，按起始位置从后往前替换，
     * 前面一处变长变短不会影响后面一处的位置。</p>
     */
    private String doEditBatch(String filePathStr, JsonNode editsNode) {
        Path filePath = resolvePath(filePathStr);
        if (!Files.exists(filePath)) {
            return "【文件不存在】" + filePath.toAbsolutePath()
                    + "\nedit 只能修改已有文件——如需创建新文件，请使用 action=write。";
        }
        if (!Files.isRegularFile(filePath) || !Files.isWritable(filePath)) {
            return "【权限不足】不是可写的普通文件 - " + filePath.toAbsolutePath();
        }

        record EditPair(String oldText, String newText) { }
        List<EditPair> pairs = new ArrayList<>();
        for (JsonNode node : editsNode) {
            pairs.add(new EditPair(node.path("old_text").asText(""), node.path("new_text").asText("")));
        }

        Path normalizedPath = filePath.normalize();
        ReentrantLock fileLock = FILE_LOCKS.get(normalizedPath, k -> new ReentrantLock());
        fileLock.lock();
        try {
            String originalContent = FileEncodingDetector.readString(filePath);
            String content = normalizeLineEndings(originalContent);

            List<int[]> spans = new ArrayList<>();   // {start, end, pairIndex}
            for (int i = 0; i < pairs.size(); i++) {
                String oldT = normalizeLineEndings(pairs.get(i).oldText());
                if (oldT.isEmpty()) {
                    return "【批量编辑失败】第 " + (i + 1) + " 处 old_text 为空（共 " + pairs.size()
                            + " 处，本次未写入任何改动）。";
                }
                int idx = content.indexOf(oldT);
                if (idx < 0) {
                    return "【批量编辑失败】第 " + (i + 1) + " 处未匹配到（共 " + pairs.size()
                            + " 处，本次未写入任何改动）。\n失败片段：" + previewText(oldT) + "\n"
                            + tryFuzzyMatch(content, oldT);
                }
                if (content.indexOf(oldT, idx + 1) >= 0) {
                    return "【批量编辑失败】第 " + (i + 1) + " 处匹配到多个位置（需唯一）。\n"
                            + "请给该处多加几行上下文以区分。片段：" + previewText(oldT);
                }
                spans.add(new int[]{idx, idx + oldT.length(), i});
            }

            // 按原文位置排序并检查重叠（重叠会导致替换区间互相破坏）
            spans.sort(Comparator.comparingInt(a -> a[0]));
            for (int i = 1; i < spans.size(); i++) {
                if (spans.get(i)[0] < spans.get(i - 1)[1]) {
                    return "【批量编辑失败】清单第 " + (spans.get(i - 1)[2] + 1) + " 处与第 "
                            + (spans.get(i)[2] + 1) + " 处原文区间重叠，请拆成两次调用。";
                }
            }

            // 从后往前替换：前面一处变长变短不影响后面一处的位置
            StringBuilder result = new StringBuilder(content);
            for (int i = spans.size() - 1; i >= 0; i--) {
                int[] s = spans.get(i);
                result.replace(s[0], s[1], normalizeLineEndings(pairs.get(s[2]).newText()));
            }
            String resultContent = result.toString();

            writeFilePreservingEncoding(filePath, convertLineEndings(resultContent, originalContent));
            PostEditPipeline.PostEditResult postResult = postEditPipeline.execute(filePath);

            StringBuilder sb = new StringBuilder();
            sb.append("✅ 批量编辑成功：").append(filePath.toAbsolutePath()).append("\n");
            sb.append("共修改 ").append(spans.size()).append(" 处：");
            for (int[] s : spans) {
                int line = countLines(content.substring(0, s[0])) + 1;
                sb.append("\n  · 第 ").append(line).append(" 行（清单第 ").append(s[2] + 1).append(" 处）");
            }
            sb.append("\n文件现总行数：").append(countLines(resultContent)).append(" 行\n");
            if (postResult.hasInfo()) {
                sb.append("\n").append(postResult.toReport());
            }
            String agentsNotice = projectContextProvider.agentsDocWriteNotice(filePath.toAbsolutePath().toString());
            if (agentsNotice != null) {
                sb.append(agentsNotice);
            }
            // 结构化增删行数：前端卡片徽章与「改动统计」都依赖它（edit 路径此前缺失 → 恒显示 +0 -0）。
            // ★ 只对替换片段做 diff：整文件 LCS 是 O(n*m)，大文件（万行级）会吃几百 MB 内存甚至 OOM。
            int addedLines = 0;
            int deletedLines = 0;
            for (EditPair pair : pairs) {
                DiffUtil.DiffResult part = DiffUtil.diff(
                        normalizeLineEndings(pair.oldText()), normalizeLineEndings(pair.newText()));
                addedLines += part.additions();
                deletedLines += part.deletions();
            }
            sb.append("\n").append(DiffUtil.toJsonSnippet(
                    new DiffUtil.DiffResult(addedLines, deletedLines, ""),
                    filePath.toAbsolutePath().toString(), Files.size(filePath)));
            log.info("批量编辑成功: {} 共 {} 处", filePath.toAbsolutePath(), spans.size());
            return appendOutsideNotice(sb.toString(), filePath);
        } catch (IOException e) {
            log.error("批量编辑失败: {}", filePath, e);
            return "【批量编辑失败】" + e.getMessage();
        } finally {
            fileLock.unlock();
        }
    }

    /** 失败提示里展示片段：压成一行并截断，避免把整段原文刷进结果 */
    private String previewText(String text) {
        String oneLine = text.replace("\n", "\\n");
        return oneLine.length() <= 120 ? oneLine : oneLine.substring(0, 117) + "...";
    }

    private String executeReplace(Path filePath, String oldText, String newText) {
        try {
            String originalContent = FileEncodingDetector.readString(filePath);
            String normalizedContent = normalizeLineEndings(originalContent);
            String normalizedOld = normalizeLineEndings(oldText);
            String normalizedNew = normalizeLineEndings(newText);

            // 第一步：精确匹配
            int index = normalizedContent.indexOf(normalizedOld);
            if (index >= 0) {
                int secondIndex = normalizedContent.indexOf(normalizedOld, index + 1);
                if (secondIndex >= 0) return formatMultipleMatches(normalizedContent, normalizedOld);
                return doReplace(filePath, originalContent, normalizedContent, normalizedOld, normalizedNew, index);
            }

            // 第二步：宽松匹配
            String relaxedResult = tryRelaxedReplace(filePath, originalContent, normalizedContent, normalizedOld, normalizedNew);
            if (relaxedResult != null) return relaxedResult;

            // 第三步：模糊诊断
            String suggestion = tryFuzzyMatch(normalizedContent, normalizedOld);
            return "【匹配失败】在文件中未找到 old_text 的精确匹配。\n"
                    + "建议：1) 先用 file_explorer(action=read) 读取文件最新内容\n"
                    + "       2) 从返回内容中直接复制要替换的代码段（不要手打）\n"
                    + "       3) 确保 old_text 缩进、空格与文件中完全一致\n"
                    + suggestion;

        } catch (IOException e) {
            log.error("编辑文件失败: {}", filePath, e);
            return "【编辑失败】" + e.getMessage();
        }
    }

    /**
     * 写入文件并尽量保持原文件编码（仅覆盖已存在的文件时生效）
     * <p>
     * 读取时 FileEncodingDetector 支持 GBK 等编码检测，但原实现写入固定 UTF-8，
     * 导致中文 Windows 上的 GBK 遗留文件被编辑后整体转码、出现乱码风险。
     * 此方法先检测原文件编码再写回：GBK 写 GBK、UTF-8 写 UTF-8、UTF-8 带 BOM 保持 BOM；
     * 新文件（不存在）默认 UTF-8。
     */
    private void writeFilePreservingEncoding(Path filePath, String content) throws IOException {
        Charset charset = StandardCharsets.UTF_8;
        boolean keepBom = false;
        if (Files.exists(filePath)) {
            charset = FileEncodingDetector.detectCharset(filePath);
            // BOM 检测（仅 UTF-8 BOM 需要保持，其他编码无 BOM 概念）
            try (InputStream is = Files.newInputStream(filePath)) {
                byte[] header = new byte[3];
                int read = is.read(header);
                keepBom = read >= 3
                        && (header[0] & 0xFF) == 0xEF && (header[1] & 0xFF) == 0xBB && (header[2] & 0xFF) == 0xBF;
            }
        }
        if (keepBom) {
            byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
            byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
            byte[] full = new byte[bom.length + contentBytes.length];
            System.arraycopy(bom, 0, full, 0, bom.length);
            System.arraycopy(contentBytes, 0, full, bom.length, contentBytes.length);
            Files.write(filePath, full, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } else {
            Files.writeString(filePath, content, charset, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        }
    }

    private String doReplace(Path filePath, String originalContent, String normalizedContent,
                             String normalizedOld, String normalizedNew, int matchIndex) throws IOException {
        String beforeMatch = normalizedContent.substring(0, matchIndex);
        int startLine = countLines(beforeMatch) + 1;
        int endLine = startLine + countLines(normalizedOld) - 1;
        if (endLine < startLine) endLine = startLine;

        String resultContent = normalizedContent.substring(0, matchIndex)
                + normalizedNew
                + normalizedContent.substring(matchIndex + normalizedOld.length());

        String writeContent = convertLineEndings(resultContent, originalContent);
        // 保持原文件编码写回，避免 GBK 等非 UTF-8 文件被强制转码
        writeFilePreservingEncoding(filePath, writeContent);

        PostEditPipeline.PostEditResult postResult = postEditPipeline.execute(filePath);

        int oldLineCount = Math.max(1, countLines(normalizedOld));
        int newLineCount = Math.max(1, countLines(normalizedNew));
        int delta = newLineCount - oldLineCount;
        int totalLines = countLines(resultContent);
        String diff = generateDiff(normalizedOld, normalizedNew, MAX_DIFF_LINES);

        StringBuilder sb = new StringBuilder();
        sb.append("✅ 编辑成功：").append(filePath.toAbsolutePath()).append("\n");
        sb.append("匹配位置：第 ").append(startLine).append("~").append(endLine).append(" 行\n");
        sb.append("行数变化：").append(oldLineCount).append(" 行 → ").append(newLineCount).append(" 行");
        if (delta > 0) sb.append(" (+").append(delta).append(" 行)");
        else if (delta < 0) sb.append(" (").append(delta).append(" 行)");
        sb.append("\n文件现总行数：").append(totalLines).append(" 行\n");
        if (!diff.isEmpty()) sb.append("\n变更预览：\n").append(diff);
        if (postResult.hasInfo()) sb.append("\n").append(postResult.toReport());
        // 项目说明书留痕：允许用户要求改，但要在结果里看得见
        String agentsNotice = projectContextProvider.agentsDocWriteNotice(filePath.toAbsolutePath().toString());
        if (agentsNotice != null) sb.append(agentsNotice);
        // 结构化增删行数：前端卡片徽章与「改动统计」都依赖它（edit 路径此前缺失 → 恒显示 +0 -0）。
        // ★ 只 diff 替换片段：整文件 LCS 是 O(n*m)，大文件会 OOM。
        sb.append("\n").append(DiffUtil.toJsonSnippet(
                DiffUtil.diff(normalizedOld, normalizedNew),
                filePath.toAbsolutePath().toString(), Files.size(filePath)));
        log.info("编辑文件成功: {} (第{}~{}行, {}行→{}行)", filePath.toAbsolutePath(), startLine, endLine, oldLineCount, newLineCount);
        return appendOutsideNotice(sb.toString(), filePath);
    }

    // ---- 多匹配 ----
    private String formatMultipleMatches(String content, String oldText) {
        String[] oldLines = oldText.split("\n", -1);
        List<Integer> positions = new ArrayList<>();
        int searchFrom = 0;
        while (true) {
            int idx = content.indexOf(oldText, searchFrom);
            if (idx < 0) break;
            positions.add(idx);
            searchFrom = idx + 1;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("【匹配冲突】old_text 在文件中匹配到 ").append(positions.size()).append(" 处，需要唯一匹配。\n");
        sb.append("建议：增加 old_text 行数（多复制几行上下文）以区分不同位置。\n\n");
        for (int i = 0; i < positions.size(); i++) {
            int pos = positions.get(i);
            int lineNum = 1;
            for (int j = 0; j < pos; j++) if (content.charAt(j) == '\n') lineNum++;
            int endLineNum = lineNum + oldLines.length - 1;
            sb.append("  #").append(i + 1).append("：第 ").append(lineNum).append("~").append(endLineNum).append(" 行\n");
            int ctxStart = Math.max(0, pos - 30), ctxEnd = Math.min(content.length(), pos + oldText.length() + 30);
            String ctx = content.substring(ctxStart, ctxEnd).replace("\n", "\\n");
            if (ctxStart > 0) ctx = "..." + ctx;
            if (ctxEnd < content.length()) ctx += "...";
            sb.append("    预览：").append(ctx).append("\n");
        }
        return sb.toString();
    }

    // ---- 模糊匹配诊断 ----
    private String tryFuzzyMatch(String content, String oldText) {
        String trimmedContent = content.replaceAll("[ \t]+\n", "\n");
        String trimmedOld = oldText.replaceAll("[ \t]+\n", "\n");
        if (trimmedContent.contains(trimmedOld)) {
            return "\n【诊断】移除行尾空白后可匹配——old_text 可能含多余行尾空格。请用 file_explorer(action=read) 重新读取后直接复制。";
        }
        String tabContent = content.replace("\t", "    ");
        String tabOld = oldText.replace("\t", "    ");
        if (tabContent.contains(tabOld)) {
            return "\n【诊断】Tab/空格不一致——old_text 使用制表符但文件中是空格。请用 file_explorer(action=read) 重新读取后直接复制。";
        }
        String wsContent = content.replaceAll("[ \t]+", " ");
        String wsOld = oldText.replaceAll("[ \t]+", " ");
        if (wsContent.contains(wsOld)) {
            return "\n【诊断】缩进宽度不一致——old_text 缩进与文件不符。请用 file_explorer(action=read) 重新读取后直接复制。";
        }
        return findSimilarBlocks(content, oldText);
    }

    private String findSimilarBlocks(String content, String oldText) {
        String[] contentLines = content.split("\n", -1);
        String[] oldLines = oldText.split("\n", -1);
        if (oldLines.length == 0) return "";
        if (oldLines.length > contentLines.length) {
            return "\n【诊断】old_text 行数（" + oldLines.length + "）超过文件行数（" + contentLines.length + "）——old_text 比整个文件还长。";
        }
        List<BlockMatch> matches = new ArrayList<>();
        for (int i = 0; i <= contentLines.length - oldLines.length; i++) {
            int matchCount = 0;
            for (int j = 0; j < oldLines.length; j++) {
                if (contentLines[i + j].trim().equals(oldLines[j].trim())) matchCount++;
            }
            matches.add(new BlockMatch(i + 1, oldLines.length - matchCount, matchCount));
        }
        matches.sort(Comparator.comparingInt((BlockMatch m) -> m.score)
                .thenComparingInt(m -> Math.abs(m.lineNum - contentLines.length / 2)));
        int resultCount = Math.min(MAX_FUZZY_RESULTS, matches.size());
        StringBuilder sb = new StringBuilder();
        if (matches.get(0).score == 0) {
            sb.append("\n【诊断】去除空白后完全匹配——old_text 缩进/空格与文件不一致。请从以下位置直接复制：\n");
        } else {
            sb.append("\n【诊断】文件中与 old_text 最相似的 ").append(resultCount).append(" 处：\n");
        }
        for (int i = 0; i < resultCount; i++) {
            BlockMatch m = matches.get(i);
            int endLine = m.lineNum + oldLines.length - 1;
            String rate = m.score == 0 ? "完全匹配" : m.matchingLines + "/" + oldLines.length + " 行匹配";
            sb.append("  #").append(i + 1).append("：第 ").append(m.lineNum).append("~").append(endLine).append(" 行（").append(rate).append("）\n");
        }
        return sb.toString();
    }

    // ---- 宽松匹配+替换 ----
    private String tryRelaxedReplace(Path filePath, String originalContent, String normalizedContent,
                                     String normalizedOld, String normalizedNew) {
        String result = tryRelaxedLevel(filePath, originalContent, normalizedContent, normalizedOld, normalizedNew,
                s -> s.replaceAll("[ \\t]+\\n", "\n").replaceAll("[ \\t]+$", ""), "行尾空白已自动修正");
        if (result != null) return result;
        result = tryRelaxedLevel(filePath, originalContent, normalizedContent, normalizedOld, normalizedNew,
                s -> s.replace("\t", "    "), "缩进字符已自动修正（Tab→空格）");
        if (result != null) return result;
        result = tryRelaxedLevel(filePath, originalContent, normalizedContent, normalizedOld, normalizedNew,
                s -> s.replaceAll("[ \\t]+", " "), "多余空白已自动压缩");
        return result;
    }

    private String tryRelaxedLevel(Path filePath, String originalContent, String normalizedContent,
                                   String normalizedOld, String normalizedNew,
                                   java.util.function.UnaryOperator<String> transform, String relaxNote) {
        String tc = transform.apply(normalizedContent);
        String to = transform.apply(normalizedOld);
        int idx = tc.indexOf(to);
        if (idx < 0 || tc.indexOf(to, idx + 1) >= 0) return null;

        int startLine = countLinesUpTo(tc, idx);
        int endLine = startLine + Math.max(1, countLines(normalizedOld)) - 1;
        int origStart = getLineStartPos(normalizedContent, startLine);
        int origEnd = getLineEndPos(normalizedContent, endLine);
        String actualOld = normalizedContent.substring(origStart, origEnd);
        if (!normalizedOld.endsWith("\n") && actualOld.endsWith("\n")) {
            actualOld = actualOld.substring(0, actualOld.length() - 1);
            origEnd--;
        }
        try {
            String resultContent = normalizedContent.substring(0, origStart) + normalizedNew + normalizedContent.substring(origEnd);
            String writeContent = convertLineEndings(resultContent, originalContent);
            // 保持原文件编码写回，避免 GBK 等非 UTF-8 文件被强制转码
            writeFilePreservingEncoding(filePath, writeContent);
            PostEditPipeline.PostEditResult postResult = postEditPipeline.execute(filePath);

            int oldLineCount = Math.max(1, countLines(actualOld));
            int newLineCount = Math.max(1, countLines(normalizedNew));
            int delta = newLineCount - oldLineCount;
            String diff = generateDiff(actualOld, normalizedNew, MAX_DIFF_LINES);
            StringBuilder sb = new StringBuilder();
            sb.append("✅ 编辑成功（宽松匹配）：").append(filePath.toAbsolutePath()).append("\n");
            sb.append("匹配方式：").append(relaxNote).append("\n");
            sb.append("匹配位置：第 ").append(startLine).append("~").append(endLine).append(" 行\n");
            sb.append("行数变化：").append(oldLineCount).append(" 行 → ").append(newLineCount).append(" 行");
            if (delta > 0) sb.append(" (+").append(delta).append(" 行)");
            else if (delta < 0) sb.append(" (").append(delta).append(" 行)");
            sb.append("\n");
            if (!diff.isEmpty()) sb.append("\n变更预览：\n").append(diff);
            if (postResult.hasInfo()) sb.append("\n").append(postResult.toReport());
            // 项目说明书留痕：允许用户要求改，但要在结果里看得见
            String agentsNotice = projectContextProvider.agentsDocWriteNotice(filePath.toAbsolutePath().toString());
            if (agentsNotice != null) sb.append(agentsNotice);
            // 结构化增删行数：前端卡片徽章与「改动统计」都依赖它（edit 路径此前缺失 → 恒显示 +0 -0）。
            // ★ 只 diff 替换片段：整文件 LCS 是 O(n*m)，大文件会 OOM。
            sb.append("\n").append(DiffUtil.toJsonSnippet(
                    DiffUtil.diff(actualOld, normalizedNew),
                    filePath.toAbsolutePath().toString(), Files.size(filePath)));
            log.info("编辑文件成功(宽松匹配): {} ({}行→{}行, {})", filePath.toAbsolutePath(), oldLineCount, newLineCount, relaxNote);
            return appendOutsideNotice(sb.toString(), filePath);
        } catch (IOException e) {
            log.error("宽松匹配替换失败: {}", filePath, e);
            return null;
        }
    }

    // ---- edit 辅助 ----
    private String generateDiff(String oldText, String newText, int maxLines) {
        if (oldText.equals(newText)) return "";
        String[] oldLines = oldText.split("\n", -1);
        String[] newLines = newText.split("\n", -1);
        List<String> diff = new ArrayList<>();
        int oi = 0, ni = 0;
        while (oi < oldLines.length || ni < newLines.length) {
            if (oi < oldLines.length && ni < newLines.length && oldLines[oi].equals(newLines[ni])) {
                diff.add(" " + oldLines[oi]); oi++; ni++;
            } else {
                while (oi < oldLines.length && (ni >= newLines.length || !oldLines[oi].equals(newLines[ni]))) {
                    diff.add("-" + oldLines[oi++]);
                }
                while (ni < newLines.length && (oi >= oldLines.length || !oldLines[oi].equals(newLines[ni]))) {
                    diff.add("+" + newLines[ni++]);
                }
            }
        }
        if (diff.size() > maxLines) {
            int half = maxLines / 2;
            List<String> truncated = new ArrayList<>(diff.subList(0, half));
            truncated.add("... (" + (diff.size() - maxLines) + " 行被省略)");
            truncated.addAll(diff.subList(diff.size() - half, diff.size()));
            diff = truncated;
        }
        return String.join("\n", diff);
    }

    private int countLinesUpTo(String text, int pos) {
        int lines = 1;
        for (int i = 0; i < pos && i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
        return lines;
    }

    private int getLineStartPos(String text, int targetLine) {
        if (targetLine <= 1) return 0;
        int cur = 1;
        for (int i = 0; i < text.length(); i++) { if (text.charAt(i) == '\n') { cur++; if (cur == targetLine) return i + 1; } }
        return text.length();
    }

    private int getLineEndPos(String text, int targetLine) {
        int cur = 1;
        for (int i = 0; i < text.length(); i++) { if (text.charAt(i) == '\n') { if (cur == targetLine) return i + 1; cur++; } }
        return text.length();
    }

    private record BlockMatch(int lineNum, int score, int matchingLines) {}

    /**
     * 项目外操作标注：写 / 编辑成功时，目标不在项目根内则在结果末尾追加可见提醒。
     *
     * <p>为什么只标注、不拦截：跨目录读写是产品明确定位（用户会说「改一下桌面的 xxx」）。
     * 但工具结果会进入对话历史与模型上下文——标注让用户和模型都能意识到「这次改动发生在
     * 项目外」，模型路径误判时也更容易被发现。删除不走这里：项目外删除已强制进回收站。</p>
     */
    private String appendOutsideNotice(String result, Path target) {
        try {
            String rootStr = ProjectRootContext.get();
            Path root = (rootStr == null || rootStr.isBlank()) ? null : Paths.get(rootStr);
            return appendOutsideNotice(result, target, root);
        } catch (Exception e) {
            // 路径解析异常不影响主结果
            return result;
        }
    }

    /** 纯逻辑版本（供自检程序注入固定项目根） */
    static String appendOutsideNotice(String result, Path target, Path root) {
        if (root == null) return result;
        Path absTarget = target.normalize().toAbsolutePath();
        if (absTarget.startsWith(root.normalize().toAbsolutePath())) {
            return result;
        }
        return result + "\n\n⚠️ 项目外操作：" + absTarget
                + "\n（该文件不在当前项目根目录内；若非用户明确要求，请确认路径是否正确）";
    }

    // ================================================================
    //                      action=delete
    // ================================================================

    private String doDelete(JsonNode args) {
        String targetPath = args.path("path").asText();
        if (targetPath.isEmpty()) {
            return "【参数缺失】action=delete 需要 path 参数。示例：path='src/main/java/com/example/OldFile.java'";
        }

        String projectRoot = ProjectRootContext.get();
        Path root = Paths.get(projectRoot).normalize().toAbsolutePath();
        Path target = Paths.get(targetPath);
        if (!target.isAbsolute()) target = root.resolve(targetPath).normalize();
        else target = target.normalize().toAbsolutePath();

        // 安全检查（灾难级禁区 + 项目根 + 受保护目录）
        String checkErr = safetyCheck(target, root);
        if (checkErr != null) return checkErr;

        if (!Files.exists(target)) {
            return "【文件不存在】" + toRelativePath(target, root) + " 不存在，无法删除。";
        }

        // 项目外：只走系统回收站，永不永久删除（项目外文件不在代码快照范围内）
        if (!target.startsWith(root)) {
            return deleteOutsideToTrash(target);
        }

        try {
            if (Files.isDirectory(target)) {
                String warn = checkLargeDirectory(target, root, args);
                if (warn != null) return warn;
                return deleteDirectory(target, root);
            } else {
                return deleteSingleFile(target, root);
            }
        } catch (IOException e) {
            log.error("删除失败: {}", toRelativePath(target, root), e);
            return "【删除失败】" + toRelativePath(target, root) + "：" + e.getMessage();
        }
    }

    /**
     * 项目外删除：强制走系统回收站。
     *
     * <p>三种结果都不做永久删除：成功则移入回收站可还原；不支持/失败则明确拒绝，
     * 让用户手动处理。项目外目标不在代码快照范围内，降级为「永久删除」等于替用户
     * 做了不可逆的决定。</p>
     */
    private String deleteOutsideToTrash(Path target) {
        if (!deleteFileConfig.isUseTrash()) {
            return "【安全限制】'" + target + "' 在项目外。当前配置已关闭回收站（delete-file.use-trash=false），"
                    + "项目外删除被禁止。请在文件管理器中手动处理。";
        }
        boolean directory = Files.isDirectory(target);
        String kind = directory ? "目录" : "文件";
        TrashService.Result result = trashService.moveToTrash(target);
        return switch (result) {
            case MOVED -> "✅ 已移入系统回收站：" + target
                    + "（⚠️ 项目外" + kind + "，可在回收站中还原）";
            case UNSUPPORTED -> "【无法删除】当前系统不支持回收站，为避免不可恢复的删除，已拒绝操作：" + target
                    + "。请在文件管理器中手动删除该" + kind + "。";
            case FAILED -> "【删除失败】移入回收站失败（文件可能被占用或权限不足）：" + target
                    + "。未执行永久删除，请手动处理。";
        };
    }

    private String safetyCheck(Path target, Path root) {
        /*
          灾难级禁区：磁盘根 / 用户主目录本身 / 系统目录。
          与项目内外无关，任何模式一律硬拦——这三类目标「删掉就装不回来」，
          走回收站也无法保证安全（系统目录移到回收站本身可能损坏系统）。
         */
        DeleteBoundary.Zone zone = DeleteBoundary.classify(target, root);
        if (zone.isBlocked()) {
            return "【安全限制】'" + target + "' 属于" + zone.getLabel()
                    + "，不允许删除。该操作可能损坏系统，且无法通过回收站安全恢复。";
        }
        if (target.equals(root)) return "【安全限制】不允许删除项目根目录。";
        for (String dir : deleteFileConfig.getProtectedDirectories()) {
            Path protectedDir = root.resolve(dir).normalize();
            if (target.equals(protectedDir) || target.startsWith(protectedDir)) {
                return "【安全限制】'" + dir + "' 是受保护目录，不允许删除。当前目标 '" + toRelativePath(target, root) + "' 命中此限制。";
            }
        }
        return null;
    }

    private String checkLargeDirectory(Path dir, Path root, JsonNode args) {
        int threshold = deleteFileConfig.getDeleteWarningThreshold();
        if (threshold <= 0) return null;
        // 向用户确认后可在重试时传 confirm=true 继续，避免「确认后仍被拦」的死路
        if (args.path("confirm").asBoolean(false)) return null;
        try {
            AtomicInteger count = new AtomicInteger(0);
            try (var walk = Files.walk(dir)) { walk.forEach(p -> count.incrementAndGet()); }
            int total = count.get() - 1;
            if (total > threshold) {
                return "【删除确认】目录 " + toRelativePath(dir, root) + " 包含 " + total + " 个文件/子目录，超过安全阈值 " + threshold
                        + "。如需继续删除，请先向用户确认，然后传 confirm=true 重试。";
            }
        } catch (IOException e) { log.warn("统计目录文件数失败: {}", toRelativePath(dir, root), e); }
        return null;
    }

    private String deleteSingleFile(Path file, Path root) throws IOException {
        long size = Files.size(file);
        Files.delete(file);
        String rel = toRelativePath(file, root);
        log.info("删除文件: {} ({})", rel, formatSize(size));
        return "✅ 文件已删除：" + rel + "（" + formatSize(size) + "）";
    }

    /** 目录删除不生成快照（快照只处理普通文件），删后无法回滚——必须随结果告知用户 */
    private static final String DELETE_DIR_NO_ROLLBACK = "\n⚠️ 目录删除不生成快照，无法通过「回滚」恢复。";

    private String deleteDirectory(Path dir, Path root) throws IOException {
        AtomicInteger totalCount = new AtomicInteger(0), fileCount = new AtomicInteger(0);
        List<String> failures = new ArrayList<>();
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                totalCount.incrementAndGet();
                if (!Files.isDirectory(p)) fileCount.incrementAndGet();
                try { Files.deleteIfExists(p); } catch (IOException e) {
                    log.warn("删除失败: {}", p, e);
                    failures.add(p.toAbsolutePath().toString());
                }
            });
        }
        String rel = toRelativePath(dir, root);
        if (Files.exists(dir)) {
            return "【部分失败】目录 " + rel + " 删除未完全成功。" + DELETE_DIR_NO_ROLLBACK;
        }
        if (!failures.isEmpty()) {
            return "目录已删除（部分文件失败）：" + rel + "（" + fileCount.get() + " 个文件，" + totalCount.get() + " 个条目，失败：" + failures.size() + " 个）"
                    + DELETE_DIR_NO_ROLLBACK;
        }
        log.info("删除目录: {} ({} 个文件，{} 个条目)", rel, fileCount.get(), totalCount.get());
        return "✅ 目录已删除：" + rel + "（" + fileCount.get() + " 个文件，" + totalCount.get() + " 个条目）"
                + DELETE_DIR_NO_ROLLBACK;
    }

    // ================================================================
    //                      共用工具方法
    // ================================================================

    private Path resolvePath(String pathStr) {
        Path path = Paths.get(pathStr);
        return path.isAbsolute() ? path.normalize() : Paths.get(ProjectRootContext.get(), pathStr).normalize();
    }

    private String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }

    private String convertLineEndings(String text, String original) {
        if (original.contains("\r\n")) return text.replace("\n", "\r\n");
        if (original.contains("\r")) return text.replace("\n", "\r");
        return text;
    }

    private int countLines(String text) {
        if (text.isEmpty()) return 0;
        int count = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') count++;
        return count;
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private String toRelativePath(Path target, Path root) {
        try { return "./" + root.relativize(target).toString().replace("\\", "/"); }
        catch (Exception e) { return target.toAbsolutePath().toString(); }
    }
}
