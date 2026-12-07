package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.impl.office.WordDocService;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.OutsidePathNotice;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Word 文档编辑工具。
 *
 * <p><b>为什么需要独立工具</b>：.docx 是 zip + XML 的二进制格式，文本工具（file_writer）
 * 改不了；必须按文档结构操作才能保住格式。</p>
 *
 * <p><b>读写锚点一致</b>：read 返回的 [P1] / [T1] 编号，就是 set_paragraph / set_table_cell
 * 要传的 paragraph_id / table_id。编号每次读取后重新生成，编辑完要重新 read 拿最新编号。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.WRITE, affectsData = true, isPathSensitive = true,
        modifiesFiles = true, description = "Word 文档编辑")
public class WordEditTool implements Tool {

    /** 支持的最大文件体积 */
    private static final long MAX_FILE_SIZE = 50L * 1024 * 1024;

    /** 默认读取输出上限 */
    private static final int DEFAULT_MAX_CHARS = 20000;

    private final ObjectMapper objectMapper;

    public WordEditTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "word_edit";
    }

    @Override
    public String getDescription() {
        return "【适用场景】编辑 Word 文档（.docx）：读取结构、查找替换、改段落、改表格单元格。"
                + "改 .docx 必须用本工具——它是二进制格式，file_writer 的文本编辑用不了。\n"
                + "【推荐流程（必须先读后写）】\n"
                + "  1) action=read 读取结构，拿到 [P1]/[P2] 段落编号与 [T1] 表格编号；\n"
                + "  2) 用这些编号执行编辑：set_paragraph(paragraph_id=3) / set_table_cell(table_id=1, row=2, col=3)；\n"
                + "  3) 编辑后如需继续改，**重新 read 一次**——编号是每次读取时重新生成的。\n"
                + "【四个 action】\n"
                + "  read           — 读取结构（段落编号+样式、表格编号+行列），编号即编辑锚点\n"
                + "  replace_text   — 全文查找替换（正文+表格内），返回替换次数；单个 Run 内替换不动格式，跨 Run 命中会合并并取第一个 Run 的格式【最安全】\n"
                + "  set_paragraph  — 按段落编号替换整段文本（保留段落样式与首段格式，但段内混合格式会合并）\n"
                + "  set_table_cell — 按表格编号+行列号设置单元格文本\n"
                + "【格式保留的边界（重要）】\n"
                + "  · 未改动的部分完整保留：样式、图片、页眉页脚、批注都不受影响；\n"
                + "  · replace_text 在单个 Run 内替换不动格式；若命中跨 Run（Word 自动拆词），被合并的几个 Run 会统一取第一个 Run 的格式；\n"
                + "  · set_paragraph 是整段替换，段内原有的局部加粗/变色会合并成一种——"
                + "若只需改几个字，请改用 replace_text。\n"
                + "【安全】编辑前自动备份原文件为 .bak，写临时文件成功后原子替换；中途出错不会损坏原文件。\n"
                + "【路径】文件可以在项目目录外（例如桌面上的 .docx）——本产品不限制编辑范围，"
                + "跨目录编辑成功时会在结果末尾标注；但项目外文件不创建代码快照，改动无法通过回滚恢复。\n"
                + "【限制】仅支持 .docx（.doc 请先另存为 .docx）；文件体积上限 50MB。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");

        ObjectNode action = props.putObject("action");
        action.put("type", "string");
        action.put("description", "【必填】操作类型：read=读结构；replace_text=全文替换；"
                + "set_paragraph=改整段；set_table_cell=改表格单元格。");
        ArrayNode actionEnum = action.putArray("enum");
        actionEnum.add("read").add("replace_text").add("set_paragraph").add("set_table_cell");

        ObjectNode filePath = props.putObject("file_path");
        filePath.put("type", "string");
        filePath.put("description", "【必填】.docx 文件路径，相对项目根或绝对路径。示例：docs/报告.docx");

        ObjectNode paragraphId = props.putObject("paragraph_id");
        paragraphId.put("type", "integer");
        paragraphId.put("description", "【set_paragraph 必填】段落编号（从 1 开始），取自 read 结果里的 [Pn]。"
                + "注意空段落也占编号。");

        ObjectNode tableId = props.putObject("table_id");
        tableId.put("type", "integer");
        tableId.put("description", "【set_table_cell 必填】表格编号（从 1 开始），取自 read 结果里的 [Tn]。");

        ObjectNode row = props.putObject("row");
        row.put("type", "integer");
        row.put("description", "【set_table_cell 必填】行号（从 1 开始，与 read 输出的 R 编号一致）。");

        ObjectNode col = props.putObject("col");
        col.put("type", "integer");
        col.put("description", "【set_table_cell 必填】列号（从 1 开始）。");

        ObjectNode find = props.putObject("find");
        find.put("type", "string");
        find.put("description", "【replace_text 必填】要查找的原文本（区分大小写，按完全匹配）。");

        ObjectNode replace = props.putObject("replace");
        replace.put("type", "string");
        replace.put("description", "【replace_text 必填】替换成的文本；传空字符串表示删除查找到的内容。");

        ObjectNode text = props.putObject("text");
        text.put("type", "string");
        text.put("description", "【set_paragraph / set_table_cell 必填】新文本内容；传空字符串表示清空该位置。");

        ObjectNode maxChars = props.putObject("max_chars");
        maxChars.put("type", "integer");
        maxChars.put("description", "【read 可选】输出字符上限，默认 " + DEFAULT_MAX_CHARS + "。");

        ArrayNode required = root.putArray("required");
        required.add("action").add("file_path");
        return root;
    }

    @Override
    public String execute(JsonNode args) {
        String action = args.path("action").asText("").trim();
        if (action.isEmpty()) {
            return "【参数缺失】action 必填：read / replace_text / set_paragraph / set_table_cell";
        }

        Path path;
        try {
            path = resolvePath(args.path("file_path").asText("").trim());
        } catch (IllegalArgumentException e) {
            return "【参数错误】" + e.getMessage();
        }

        String basicError = validate(path);
        if (basicError != null) {
            return basicError;
        }

        try {
            String result = switch (action) {
                case "read" -> {
                    int maxChars = args.path("max_chars").asInt(DEFAULT_MAX_CHARS);
                    if (maxChars <= 0) {
                        maxChars = DEFAULT_MAX_CHARS;
                    }
                    yield WordDocService.read(path, maxChars);
                }
                case "replace_text" -> doReplace(path, args);
                case "set_paragraph" -> doSetParagraph(path, args);
                case "set_table_cell" -> doSetTableCell(path, args);
                default -> "【参数错误】未知 action「" + action + "」，仅支持 read / replace_text / set_paragraph / set_table_cell";
            };
            // 写类操作落在项目外时追加可见标注；read 不标（读无破坏性，标了只是噪声）。
            // 只标「成功」的结果：失败/未找到本身已有明确文案，再叠一行会淹没真正的原因。
            if (!"read".equals(action) && result.startsWith("✅")) {
                result = OutsidePathNotice.append(result, path);
            }
            return result;
        } catch (IllegalArgumentException e) {
            return "【参数错误】" + e.getMessage();
        } catch (Exception e) {
            log.error("Word 文档操作失败: {} action={}", path, action, e);
            return "【操作失败】" + e.getMessage() + "\n（原文件未被修改：修改只在内存中进行，写盘前出错不会损伤文件）";
        }
    }

    private String doReplace(Path path, JsonNode args) throws Exception {
        String find = args.path("find").asText("");
        if (find.isEmpty()) {
            return "【参数缺失】replace_text 需要 find 参数（要查找的原文本）。"
                    + "如需按段落整体替换，请改用 set_paragraph。";
        }
        String replace = args.path("replace").asText("");
        int count = WordDocService.replaceText(path, find, replace);
        if (count == 0) {
            return "【未找到】文档中没有找到「" + find + "」。\n"
                    + "建议：先 action=read 确认原文（注意空格、全半角、换行差异）。";
        }
        return "✅ 替换完成：" + count + " 处「" + find + "」→「" + replace + "」\n"
                + "文件：" + path.toAbsolutePath() + "\n"
                + "（原文件已备份为 " + path.getFileName() + ".bak；格式未受影响）";
    }

    private String doSetParagraph(Path path, JsonNode args) throws Exception {
        int paragraphId = args.path("paragraph_id").asInt(0);
        if (paragraphId <= 0) {
            return "【参数缺失】set_paragraph 需要 paragraph_id（段落编号，取自 read 结果的 [Pn]）。";
        }
        if (!args.has("text")) {
            return "【参数缺失】set_paragraph 需要 text 参数（新文本内容）。";
        }
        String text = args.path("text").asText("");
        WordDocService.setParagraph(path, paragraphId, text);
        return "✅ 段落 P" + paragraphId + " 已更新\n"
                + "新内容：" + (text.isEmpty() ? "（已清空）" : shorten(text)) + "\n"
                + "文件：" + path.toAbsolutePath() + "\n"
                + "注意：整段替换会合并段内原有的局部格式；如需保留混合格式，请改用 replace_text。";
    }

    private String doSetTableCell(Path path, JsonNode args) throws Exception {
        int tableId = args.path("table_id").asInt(0);
        int row = args.path("row").asInt(0);
        int col = args.path("col").asInt(0);
        if (tableId <= 0 || row <= 0 || col <= 0) {
            return "【参数缺失】set_table_cell 需要 table_id、row、col（均从 1 开始）。";
        }
        if (!args.has("text")) {
            return "【参数缺失】set_table_cell 需要 text 参数（新文本内容）。";
        }
        String text = args.path("text").asText("");
        WordDocService.setTableCell(path, tableId, row, col, text);
        return "✅ 表格 T" + tableId + " 第 " + row + " 行第 " + col + " 列已更新\n"
                + "新内容：" + (text.isEmpty() ? "（已清空）" : shorten(text)) + "\n"
                + "文件：" + path.toAbsolutePath();
    }

    // ==================== 校验与工具方法 ====================

    /**
     * 解析路径（相对路径按项目根展开）。
     *
     * <p>不限制目标必须在项目内（2026-12-06 统一）：本产品是单机通用 Agent，工作目录只是
     * 给模型的参考项目目录。用户说「改一下桌面那份报告」时，Office 编辑与文本编辑应给出一致
     * 答案——此前这里硬拦项目外，而 file_writer 允许并标注，同一个需求因工具不同而结论相反。
     * 项目外写入的可见性改由结果末尾的标注承担（见 OutsidePathNotice），不再靠拒绝。</p>
     */
    private Path resolvePath(String pathStr) {
        if (pathStr.isEmpty()) {
            throw new IllegalArgumentException("file_path 不能为空");
        }
        String root = ProjectRootContext.get();
        Path rootPath = Paths.get(root).normalize();
        Path target = Paths.get(pathStr);
        return target.isAbsolute() ? target.normalize() : rootPath.resolve(pathStr).normalize();
    }

    /** 基础校验：存在、是文件、扩展名、体积 */
    private String validate(Path path) {
        if (!Files.exists(path)) {
            return "【文件不存在】" + path.toAbsolutePath()
                    + "\n新建 Word 文档暂不支持本工具，请先用 Office 或模板创建后再编辑。";
        }
        if (!Files.isRegularFile(path)) {
            return "【不是文件】" + path.toAbsolutePath();
        }
        String name = path.getFileName().toString().toLowerCase();
        if (name.endsWith(".doc")) {
            return "【格式不支持】.doc 是老版本格式，请先用 Word 打开并「另存为 .docx」，再用本工具编辑。";
        }
        if (!name.endsWith(".docx")) {
            return "【格式不支持】本工具只处理 .docx 文件（当前：" + path.getFileName() + "）。";
        }
        try {
            long size = Files.size(path);
            if (size > MAX_FILE_SIZE) {
                return "【文件过大】" + (size / 1024 / 1024) + "MB，超过上限 "
                        + (MAX_FILE_SIZE / 1024 / 1024) + "MB。";
            }
            if (size == 0) {
                return "【空文件】" + path.getFileName() + " 是空文件，无法作为 Word 文档打开。";
            }
        } catch (Exception e) {
            return "【读取失败】无法访问文件：" + e.getMessage();
        }
        return null;
    }

    private String shorten(String text) {
        String oneLine = text.replace("\n", " ");
        return oneLine.length() <= 60 ? oneLine : oneLine.substring(0, 60) + "…";
    }
}
