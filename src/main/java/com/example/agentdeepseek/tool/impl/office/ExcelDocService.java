package com.example.agentdeepseek.tool.impl.office;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Excel（.xlsx）读写服务。
 *
 * <p><b>锚点天然稳定</b>：Excel 的单元格坐标（A1 表示法）本身就是文档结构的一部分，
 * 不存在 Word 那种「读取编号与编辑索引对不上」的问题。因此本类的重点是另外两件事：</p>
 *
 * <ol>
 *   <li><b>公式与值必须区分显示</b>：POI 只存公式、不计算公式结果。若读取时把公式当普通值展示，
 *       模型会以为「这一格是空的」，改的时候容易覆盖掉公式；</li>
 *   <li><b>大表不能整张读</b>：一个十万行的表会把上下文撑爆。默认只读前若干行，
 *       并明确告知截断位置与查看方式。</li>
 * </ol>
 *
 * <p><b>格式保留</b>：只对目标单元格赋值，其余单元格、样式、合并区域原样保留。
 * 需要注意 POI 对复杂图表（chart）的写回支持有限，编辑带图表的文件前建议先备份。</p>
 */
@Slf4j
public final class ExcelDocService {

    private ExcelDocService() {
    }

    /** 默认最多读取的行数 */
    public static final int DEFAULT_MAX_ROWS = 100;

    /**
     * 单格文本在输出中的最大长度。
     *
     * <p>120 → 500：备注/说明类单元格经常超过 120 字，截断后模型只能改用别的方式取内容
     * （或者干脆误判内容就这么多）。500 字约 250 token，满表 100 行也就多几千 token，
     * 而多一轮调用的成本远高于此。</p>
     */
    private static final int MAX_CELL_CHARS = 500;

    /**
     * 读取工作簿结构。
     *
     * @param sheetName 指定工作表名；为空时只列出所有工作表概览
     * @param maxRows   指定工作表最多显示的行数
     * @param maxChars  输出总字符上限
     */
    public static String read(Path path, String sheetName, int maxRows, int maxChars) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (InputStream in = Files.newInputStream(path);
             Workbook workbook = new XSSFWorkbook(in)) {

            sb.append("文件: ").append(path.getFileName()).append("\n");
            sb.append("工作表数: ").append(workbook.getNumberOfSheets()).append("\n");

            // 工作表概览
            sb.append("\n【工作表列表】\n");
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                Sheet s = workbook.getSheetAt(i);
                sb.append("  ").append(i + 1).append(". ").append(s.getSheetName())
                        .append("（").append(s.getLastRowNum() + 1).append(" 行");
                int cols = estimateColumnCount(s);
                if (cols > 0) {
                    sb.append(" × ").append(cols).append(" 列");
                }
                sb.append("）\n");
            }

            // 未指定工作表：只给概览，并提示下一步
            if (sheetName == null || sheetName.isBlank()) {
                sb.append("\n【下一步】\n");
                sb.append(" · 查看具体内容：read 时传 sheet=\"工作表名\"\n");
                sb.append(" · 直接编辑：set_cell / set_formula / set_range，cell 用 A1 坐标（如 B3）\n");
                return sb.toString();
            }

            Sheet sheet = workbook.getSheet(sheetName);
            if (sheet == null) {
                sb.append("\n【未找到工作表】「").append(sheetName).append("」不存在，可选：");
                for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                    if (i > 0) {
                        sb.append("、");
                    }
                    sb.append(workbook.getSheetName(i));
                }
                return sb.toString();
            }

            appendSheetContent(sb, sheet, maxRows, maxChars);
        }
        return sb.toString();
    }

    /** 渲染指定工作表的内容（带列字母表头 + 行号，便于模型直接推出单元格坐标） */
    private static void appendSheetContent(StringBuilder sb, Sheet sheet, int maxRows, int maxChars) {
        int lastRow = sheet.getLastRowNum();
        int colCount = Math.max(1, estimateColumnCount(sheet));
        int limitRows = Math.min(lastRow + 1, Math.max(1, maxRows));

        sb.append("\n【工作表: ").append(sheet.getSheetName()).append("】")
                .append(lastRow + 1).append(" 行 × ").append(colCount).append(" 列\n");
        sb.append("行  |");
        for (int c = 0; c < colCount; c++) {
            sb.append(" ").append(columnName(c)).append(" |");
        }
        sb.append("\n");

        DataFormatter formatter = new DataFormatter();
        for (int r = 0; r < limitRows; r++) {
            if (sb.length() > maxChars) {
                sb.append("…（已达输出上限，仅显示到第 ").append(r).append(" 行）\n");
                return;
            }
            Row row = sheet.getRow(r);
            sb.append(r + 1).append("    |");
            for (int c = 0; c < colCount; c++) {
                sb.append(" ").append(renderCell(row == null ? null : row.getCell(c), formatter)).append(" |");
            }
            sb.append("\n");
        }
        if (limitRows <= lastRow) {
            sb.append("…（共 ").append(lastRow + 1).append(" 行，以上为前 ").append(limitRows)
                    .append(" 行；修改 max_rows 可查看更多）\n");
        }
        sb.append("\n【读表说明】\n");
        sb.append(" · 单元格坐标 = 列字母 + 行号，例如上表第 3 行 B 列即 B3\n");
        sb.append(" · 以 = 开头的是公式原文（POI 不计算公式值，实际值需用 Excel 打开后得出）\n");
    }

    /**
     * 设置单元格值。
     *
     * <p>按内容自动判断类型：纯数字写数值（可被公式引用计算），其余写文本。</p>
     *
     * @param cellRef A1 坐标，如 B3
     */
    public static void setCell(Path path, String sheetName, String cellRef, String value) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             Workbook workbook = new XSSFWorkbook(in)) {
            Sheet sheet = requireSheet(workbook, sheetName);
            CellReference ref = parseRef(cellRef);
            Row row = sheet.getRow(ref.getRow()) != null ? sheet.getRow(ref.getRow()) : sheet.createRow(ref.getRow());
            Cell cell = row.getCell(ref.getCol()) != null ? row.getCell(ref.getCol()) : row.createCell(ref.getCol());

            String text = value == null ? "" : value;
            if (text.isEmpty()) {
                cell.setBlank();
            } else if (isNumeric(text)) {
                cell.setCellValue(Double.parseDouble(text));
            } else {
                cell.setCellValue(text);
            }
            saveAtomically(workbook, path);
        }
    }

    /**
     * 设置公式。
     *
     * @param formula 公式，可带前导 =（会自动去掉）
     */
    public static void setFormula(Path path, String sheetName, String cellRef, String formula) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             Workbook workbook = new XSSFWorkbook(in)) {
            Sheet sheet = requireSheet(workbook, sheetName);
            CellReference ref = parseRef(cellRef);
            Row row = sheet.getRow(ref.getRow()) != null ? sheet.getRow(ref.getRow()) : sheet.createRow(ref.getRow());
            Cell cell = row.getCell(ref.getCol()) != null ? row.getCell(ref.getCol()) : row.createCell(ref.getCol());

            String f = formula == null ? "" : formula.trim();
            if (f.startsWith("=")) {
                f = f.substring(1);
            }
            if (f.isEmpty()) {
                throw new IllegalArgumentException("公式不能为空");
            }
            cell.setCellFormula(f);
            saveAtomically(workbook, path);
        }
    }

    /**
     * 批量设置一个矩形区域。
     *
     * <p>一次调用写多格，避免模型为每一格发起一次工具调用（大表场景能省几十轮）。</p>
     *
     * @param startRef 左上角坐标，如 A2
     * @param rows     二维数据（每一行是若干单元格值）
     * @return 实际写入的单元格数
     */
    public static int setRange(Path path, String sheetName, String startRef,
                               List<List<String>> rows) throws IOException {
        if (rows == null || rows.isEmpty()) {
            throw new IllegalArgumentException("rows 不能为空");
        }
        int written = 0;
        try (InputStream in = Files.newInputStream(path);
             Workbook workbook = new XSSFWorkbook(in)) {
            Sheet sheet = requireSheet(workbook, sheetName);
            CellReference start = parseRef(startRef);

            for (int r = 0; r < rows.size(); r++) {
                List<String> rowValues = rows.get(r);
                if (rowValues == null) {
                    continue;
                }
                int rowIndex = start.getRow() + r;
                Row row = sheet.getRow(rowIndex) != null ? sheet.getRow(rowIndex) : sheet.createRow(rowIndex);
                for (int c = 0; c < rowValues.size(); c++) {
                    int colIndex = start.getCol() + c;
                    Cell cell = row.getCell(colIndex) != null ? row.getCell(colIndex) : row.createCell(colIndex);
                    String text = rowValues.get(c);
                    if (text == null || text.isEmpty()) {
                        cell.setBlank();
                    } else if (isNumeric(text)) {
                        cell.setCellValue(Double.parseDouble(text));
                    } else {
                        cell.setCellValue(text);
                    }
                    written++;
                }
            }
            saveAtomically(workbook, path);
        }
        return written;
    }

    // ==================== 内部实现 ====================

    /** 单元格渲染：公式单独标注，日期格式化，其余用显示值 */
    private static String renderCell(Cell cell, DataFormatter formatter) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.FORMULA) {
            String formula = cell.getCellFormula();
            return "=" + truncate(formula, MAX_CELL_CHARS);
        }
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            return truncate(String.valueOf(cell.getLocalDateTimeCellValue()), MAX_CELL_CHARS);
        }
        return truncate(formatter.formatCellValue(cell).replace("\n", " ").replace("|", "\\|"), MAX_CELL_CHARS);
    }

    private static Sheet requireSheet(Workbook workbook, String sheetName) {
        if (sheetName == null || sheetName.isBlank()) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("工作簿里没有任何工作表");
            }
            return workbook.getSheetAt(0);
        }
        Sheet sheet = workbook.getSheet(sheetName);
        if (sheet == null) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                if (i > 0) {
                    names.append("、");
                }
                names.append(workbook.getSheetName(i));
            }
            throw new IllegalArgumentException("工作表「" + sheetName + "」不存在，可选：" + names);
        }
        return sheet;
    }

    private static CellReference parseRef(String cellRef) {
        if (cellRef == null || cellRef.isBlank()) {
            throw new IllegalArgumentException("cell 不能为空，需为 A1 形式的坐标（如 B3）");
        }
        try {
            CellReference ref = new CellReference(cellRef.trim().toUpperCase());
            if (ref.getRow() < 0 || ref.getCol() < 0) {
                throw new IllegalArgumentException("坐标格式不对：" + cellRef + "（应形如 B3）");
            }
            return ref;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("坐标格式不对：" + cellRef + "（应形如 B3）");
        }
    }

    /** 估算列数：只看前 200 行，避免大表遍历拖慢读取 */
    private static int estimateColumnCount(Sheet sheet) {
        int max = 0;
        int limit = Math.min(sheet.getLastRowNum(), 200);
        for (int r = 0; r <= limit; r++) {
            Row row = sheet.getRow(r);
            if (row != null && row.getLastCellNum() > max) {
                max = row.getLastCellNum();
            }
        }
        return max;
    }

    /** 列序号转字母：0→A、25→Z、26→AA */
    private static String columnName(int index) {
        StringBuilder sb = new StringBuilder();
        int n = index;
        while (n >= 0) {
            sb.insert(0, (char) ('A' + n % 26));
            n = n / 26 - 1;
        }
        return sb.toString();
    }

    /**
     * 判断是否应按数值写入。
     *
     * <p><b>前导零必须保留为文本</b>：工号、订单号、商品编码这类内容常写成 {@code 00123}，
     * 若按数值写入会变成 {@code 123}，前导零永久丢失——这是真实业务表里的数据事故，
     * 而不是显示问题。因此只要「以 0 开头且不是 0.x 形式」，一律按文本写入。</p>
     */
    private static boolean isNumeric(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String trimmed = text.trim();
        // 前导零：00123 / 007 / 00 —— 按文本处理；0.5 这类真正的小数不受影响
        if (trimmed.length() > 1 && trimmed.charAt(0) == '0' && !trimmed.startsWith("0.")) {
            return false;
        }
        try {
            Double.parseDouble(trimmed);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    /**
     * 安全保存：备份 + 临时文件 + 原子替换。
     * <p>POI 的修改都在内存中，写文件才落盘，因此中途异常不会损伤原文件。</p>
     */
    private static void saveAtomically(Workbook workbook, Path path) throws IOException {
        Path backup = path.resolveSibling(path.getFileName() + ".bak");
        Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                workbook.write(out);
            }
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
