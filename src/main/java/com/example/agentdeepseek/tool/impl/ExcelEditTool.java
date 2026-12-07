package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.impl.office.ExcelDocService;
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
import java.util.ArrayList;
import java.util.List;

/**
 * Excel 文档编辑工具。
 *
 * <p><b>锚点</b>：单元格坐标（A1 表示法）本身就是稳定的定位方式，read 输出的表格带列字母表头，
 * 模型可以直接推出任意单元格坐标。</p>
 *
 * <p><b>为什么要有 set_range</b>：给大表逐格调 set_cell 会产生几十上百次工具调用。
 * 批量写一个矩形区域只需一次调用，显著减少轮次。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.WRITE, affectsData = true, isPathSensitive = true,
        modifiesFiles = true, description = "Excel 文档编辑")
public class ExcelEditTool implements Tool {

    /** 支持的最大文件体积 */
    private static final long MAX_FILE_SIZE = 50L * 1024 * 1024;

    /** 默认读取行数 */
    private static final int DEFAULT_MAX_ROWS = ExcelDocService.DEFAULT_MAX_ROWS;

    /** 默认输出字符上限 */
    private static final int DEFAULT_MAX_CHARS = 20000;

    private final ObjectMapper objectMapper;

    public ExcelEditTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "excel_edit";
    }

    @Override
    public String getDescription() {
        return "【适用场景】编辑 Excel 工作簿（.xlsx）：读取表结构、写单元格、写公式、批量写区域。"
                + "改 .xlsx 必须用本工具——它是二进制格式，file_writer 用不了。\n"
                + "【推荐流程】\n"
                + "  1) action=read 列出所有工作表；\n"
                + "  2) action=read 并传 sheet=\"表名\" 查看内容（表头带 A/B/C 列字母，行号在左侧，可直接推出坐标）；\n"
                + "  3) 用 A1 坐标编辑：set_cell(cell=\"B3\") / set_formula(cell=\"C3\") / set_range(start_cell=\"A2\")。\n"
                + "【四个 action】\n"
                + "  read        — 不传 sheet：列出所有工作表；传 sheet：显示该表内容（默认前 100 行，含公式原文）\n"
                + "  set_cell    — 设置单元格值（纯数字自动写为数值，可被公式引用计算）\n"
                + "  set_formula — 设置公式（可带前导 =，如 =SUM(B2:B10)）\n"
                + "  set_range   — 从左上角开始批量写入二维区域【大表首选，一次调用写完一片】\n"
                + "【公式说明（重要）】POI 只写入公式本身，不计算公式结果——"
                + "公式的实际值需要 Excel/WPS 打开文件后才生成，因此再次 read 时看到的是公式原文而非计算结果，这是正常现象。\n"
                + "【格式保留】只改动目标单元格，其余单元格、样式、合并区域原样保留；"
                + "POI 对复杂图表（chart）的写回支持有限，含图表的文件建议先备份。\n"
                + "【安全】编辑前自动备份为 .bak，写临时文件成功后原子替换；中途出错不会损坏原文件。\n"
                + "【路径】文件可以在项目目录外（例如桌面上的 .xlsx）——本产品不限制编辑范围，"
                + "跨目录编辑成功时会在结果末尾标注；但项目外文件不创建代码快照，改动无法通过回滚恢复。\n"
                + "【限制】仅支持 .xlsx（.xls 请先另存为 .xlsx）；体积上限 50MB。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");

        ObjectNode action = props.putObject("action");
        action.put("type", "string");
        action.put("description", "【必填】操作类型：read=读结构；set_cell=写单元格；"
                + "set_formula=写公式；set_range=批量写区域。");
        ArrayNode actionEnum = action.putArray("enum");
        actionEnum.add("read").add("set_cell").add("set_formula").add("set_range");

        ObjectNode filePath = props.putObject("file_path");
        filePath.put("type", "string");
        filePath.put("description", "【必填】.xlsx 文件路径，相对项目根或绝对路径。示例：data/销售.xlsx");

        ObjectNode sheet = props.putObject("sheet");
        sheet.put("type", "string");
        sheet.put("description", "【read 可选 / 编辑可选】工作表名。read 时不传则列出所有工作表；"
                + "编辑时不传则默认第一个工作表。");

        ObjectNode cell = props.putObject("cell");
        cell.put("type", "string");
        cell.put("description", "【set_cell / set_formula 必填】单元格坐标，A1 形式，如 B3、AA10。");

        ObjectNode value = props.putObject("value");
        value.put("type", "string");
        value.put("description", "【set_cell 必填】单元格值。纯数字会自动写为数值类型；"
                + "前导零串（如 00123）会自动写入为文本；0.5 这类小数仍写为数值。");

        ObjectNode formula = props.putObject("formula");
        formula.put("type", "string");
        formula.put("description", "【set_formula 必填】公式，可带前导 =。示例：=SUM(B2:B10)、=B2*C2。");

        ObjectNode startCell = props.putObject("start_cell");
        startCell.put("type", "string");
        startCell.put("description", "【set_range 必填】区域左上角坐标，如 A2。");

        ObjectNode rows = props.putObject("rows");
        rows.put("type", "array");
        rows.put("description", "【set_range 必填】二维数组，每个内层数组是一行。"
                + "示例：[[\"1月\",\"1200\"],[\"2月\",\"1500\"]]，从 start_cell 开始按行列写入。");
        rows.putObject("items").put("type", "array").putObject("items").put("type", "string");

        ObjectNode maxRows = props.putObject("max_rows");
        maxRows.put("type", "integer");
        maxRows.put("description", "【read 可选】最多显示的行数，默认 " + DEFAULT_MAX_ROWS + "。");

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
            return "【参数缺失】action 必填：read / set_cell / set_formula / set_range";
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

        String sheetName = args.path("sheet").asText("").trim();

        try {
            String result = switch (action) {
                case "read" -> {
                    int maxRows = args.path("max_rows").asInt(DEFAULT_MAX_ROWS);
                    int maxChars = args.path("max_chars").asInt(DEFAULT_MAX_CHARS);
                    yield ExcelDocService.read(path, sheetName,
                            maxRows <= 0 ? DEFAULT_MAX_ROWS : maxRows,
                            maxChars <= 0 ? DEFAULT_MAX_CHARS : maxChars);
                }
                case "set_cell" -> doSetCell(path, sheetName, args);
                case "set_formula" -> doSetFormula(path, sheetName, args);
                case "set_range" -> doSetRange(path, sheetName, args);
                default -> "【参数错误】未知 action「" + action + "」，仅支持 read / set_cell / set_formula / set_range";
            };
            // 写类操作落在项目外时追加可见标注；read 不标（读无破坏性，标了只是噪声）。
            // 只标「成功」的结果：失败本身已有明确文案，再叠一行会淹没真正的原因。
            if (!"read".equals(action) && result.startsWith("✅")) {
                result = OutsidePathNotice.append(result, path);
            }
            return result;
        } catch (IllegalArgumentException e) {
            return "【参数错误】" + e.getMessage();
        } catch (Exception e) {
            log.error("Excel 文档操作失败: {} action={}", path, action, e);
            return "【操作失败】" + e.getMessage() + "\n（原文件未被修改：修改只在内存中进行，写盘前出错不会损伤文件）";
        }
    }

    private String doSetCell(Path path, String sheetName, JsonNode args) throws Exception {
        String cell = args.path("cell").asText("").trim();
        if (cell.isEmpty()) {
            return "【参数缺失】set_cell 需要 cell 参数（A1 坐标，如 B3）。";
        }
        if (!args.has("value")) {
            return "【参数缺失】action=set_cell 需要 value 参数（传空串表示清空该单元格）。";
        }
        String value = args.path("value").asText("");
        ExcelDocService.setCell(path, sheetName, cell, value);
        return "✅ 已写入 " + displaySheet(sheetName) + "!" + cell.toUpperCase()
                + " = " + (value.isEmpty() ? "（空）" : value) + "\n"
                + "文件：" + path.toAbsolutePath() + "\n"
                + "（原文件已备份为 " + path.getFileName() + ".bak）";
    }

    private String doSetFormula(Path path, String sheetName, JsonNode args) throws Exception {
        String cell = args.path("cell").asText("").trim();
        if (cell.isEmpty()) {
            return "【参数缺失】set_formula 需要 cell 参数（A1 坐标，如 C3）。";
        }
        String formula = args.path("formula").asText("").trim();
        if (formula.isEmpty()) {
            return "【参数缺失】set_formula 需要 formula 参数（如 =SUM(B2:B10)）。";
        }
        ExcelDocService.setFormula(path, sheetName, cell, formula);
        return "✅ 已写入公式 " + displaySheet(sheetName) + "!" + cell.toUpperCase()
                + " = " + (formula.startsWith("=") ? formula : "=" + formula) + "\n"
                + "文件：" + path.toAbsolutePath() + "\n"
                + "⚠️ 公式结果需要 Excel/WPS 打开文件后才计算，再次 read 会看到公式原文——这是正常现象。";
    }

    private String doSetRange(Path path, String sheetName, JsonNode args) throws Exception {
        String startCell = args.path("start_cell").asText("").trim();
        if (startCell.isEmpty()) {
            return "【参数缺失】set_range 需要 start_cell 参数（区域左上角，如 A2）。";
        }
        JsonNode rowsNode = args.path("rows");
        if (!rowsNode.isArray() || rowsNode.isEmpty()) {
            return "【参数缺失】set_range 需要 rows 参数（二维数组）。"
                    + "示例：[[\"1月\",\"1200\"],[\"2月\",\"1500\"]]";
        }
        List<List<String>> rows = new ArrayList<>();
        for (JsonNode rowNode : rowsNode) {
            List<String> row = new ArrayList<>();
            if (rowNode.isArray()) {
                for (JsonNode cellNode : rowNode) {
                    row.add(cellNode.asText(""));
                }
            }
            rows.add(row);
        }
        int written = ExcelDocService.setRange(path, sheetName, startCell, rows);
        return "✅ 已批量写入 " + written + " 个单元格\n"
                + "起始位置：" + displaySheet(sheetName) + "!" + startCell.toUpperCase()
                + "（" + rows.size() + " 行）\n"
                + "文件：" + path.toAbsolutePath() + "\n"
                + "（原文件已备份为 " + path.getFileName() + ".bak）";
    }

    // ==================== 校验与工具方法 ====================

    /**
     * 解析路径（相对路径按项目根展开）。
     *
     * <p>不限制目标必须在项目内（2026-12-06 统一）：本产品是单机通用 Agent，工作目录只是
     * 给模型的参考项目目录。用户说「改一下桌面那份台账」时，Office 编辑与文本编辑应给出一致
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

    private String validate(Path path) {
        if (!Files.exists(path)) {
            return "【文件不存在】" + path.toAbsolutePath()
                    + "\n新建 Excel 文件暂不支持本工具，请先创建空工作簿后再编辑。";
        }
        if (!Files.isRegularFile(path)) {
            return "【不是文件】" + path.toAbsolutePath();
        }
        String name = path.getFileName().toString().toLowerCase();
        if (name.endsWith(".xls")) {
            return "【格式不支持】.xls 是老版本格式，请先用 Excel 打开并「另存为 .xlsx」，再用本工具编辑。";
        }
        if (name.endsWith(".csv")) {
            return "【格式不支持】.csv 是纯文本，请直接用 file_writer 编辑，无需本工具。";
        }
        if (!name.endsWith(".xlsx")) {
            return "【格式不支持】本工具只处理 .xlsx 文件（当前：" + path.getFileName() + "）。";
        }
        try {
            long size = Files.size(path);
            if (size > MAX_FILE_SIZE) {
                return "【文件过大】" + (size / 1024 / 1024) + "MB，超过上限 "
                        + (MAX_FILE_SIZE / 1024 / 1024) + "MB。";
            }
            if (size == 0) {
                return "【空文件】" + path.getFileName() + " 是空文件，无法作为 Excel 工作簿打开。";
            }
        } catch (Exception e) {
            return "【读取失败】无法访问文件：" + e.getMessage();
        }
        return null;
    }

    private String displaySheet(String sheetName) {
        return sheetName == null || sheetName.isBlank() ? "(默认工作表)" : sheetName;
    }
}
