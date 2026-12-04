package com.example.agentdeepseek.tool.impl.office;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Word（.docx）读写服务。
 *
 * <p><b>设计主线：读到的编号必须和编辑用的编号完全一致。</b>
 * 模型改文档出错，绝大多数不是「不会改」，而是「读到的结构和实际结构对不上」——
 * 比如读取时跳过了空段落，模型按读到的编号去改，就会改到隔壁段落。</p>
 *
 * <p>因此本类遵守三条约定：</p>
 * <ol>
 *   <li><b>编号即索引</b>：段落 P&lt;n&gt; 直接对应 {@code doc.getParagraphs().get(n-1)}，
 *       表格 T&lt;n&gt; 对应 {@code doc.getTables().get(n-1)}，中间不做任何过滤；</li>
 *   <li><b>空段落照常编号</b>：读取时把空段落也输出成一行（内容为空），
 *       否则模型看到的编号与实际索引错位；</li>
 *   <li><b>读写走同一套遍历</b>：正文段落与表格内段落的分界完全一致，不出现
 *       「读得到、改不到」的区域。</li>
 * </ol>
 *
 * <p><b>格式保留</b>：POI 是原地修改文档的 XML 树，未改动的部分（样式、图片、页眉页脚、
 * 批注）完整保留。文本替换只在 Run 内部完成，跨 Run 命中时做最小范围合并并沿用起始 Run 的格式。</p>
 */
@Slf4j
public final class WordDocService {

    private WordDocService() {
    }

    /** 跨 Run 匹配时最多向后拼接的 Run 数（覆盖 Word 自动拆分的绝大多数情况） */
    private static final int MAX_RUN_LOOKAHEAD = 5;

    /** 单段文本在输出中的最大长度（避免超长段落撑爆上下文） */
    private static final int MAX_PARAGRAPH_CHARS = 2000;

    /**
     * 读取文档结构。
     *
     * @param maxChars 输出总字符上限，超出后截断并提示
     * @return 带编号的结构化文本
     */
    public static String read(Path path, int maxChars) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (InputStream in = Files.newInputStream(path);
             XWPFDocument doc = new XWPFDocument(in)) {

            List<XWPFParagraph> paragraphs = doc.getParagraphs();
            List<XWPFTable> tables = doc.getTables();

            sb.append("文件: ").append(path.getFileName()).append("\n");
            sb.append("段落数: ").append(paragraphs.size())
                    .append(" | 表格数: ").append(tables.size()).append("\n");
            sb.append("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━\n");

            sb.append("【正文段落】（编号 P&lt;n&gt; 即编辑时的 paragraph_id）\n");
            for (int i = 0; i < paragraphs.size(); i++) {
                if (sb.length() > maxChars) {
                    sb.append("…（已达输出上限 ").append(maxChars)
                            .append(" 字符，其余段落未显示；如需查看/编辑请调大 max_chars）\n");
                    break;
                }
                XWPFParagraph p = paragraphs.get(i);
                sb.append("[P").append(i + 1).append("]");
                String style = shortStyleName(p.getStyle());
                if (style != null) {
                    sb.append(" (").append(style).append(")");
                }
                sb.append(" ").append(truncate(p.getText(), MAX_PARAGRAPH_CHARS)).append("\n");
            }

            for (int t = 0; t < tables.size(); t++) {
                if (sb.length() > maxChars) {
                    sb.append("…（已达输出上限 ").append(maxChars)
                            .append(" 字符，其余表格未显示；如需查看请调大 max_chars）\n");
                    break;
                }
                XWPFTable table = tables.get(t);
                List<XWPFTableRow> rows = table.getRows();
                int colCount = rows.isEmpty() ? 0 : maxColumns(rows);
                sb.append("\n【表格 T").append(t + 1).append("】")
                        .append(rows.size()).append(" 行 × ").append(colCount).append(" 列\n");
                for (int r = 0; r < rows.size(); r++) {
                    sb.append("[T").append(t + 1).append(":R").append(r + 1).append("] ");
                    List<XWPFTableCell> cells = rows.get(r).getTableCells();
                    for (int c = 0; c < cells.size(); c++) {
                        if (c > 0) {
                            sb.append(" | ");
                        }
                        sb.append(truncate(cells.get(c).getText().replace("\n", " "), 200));
                    }
                    sb.append("\n");
                }
            }

            sb.append("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━\n");
            sb.append("【编辑说明】\n");
            sb.append(" · 段落编号 P1/P2… 与表格编号 T1/T2… 可直接用于 set_paragraph / set_table_cell\n");
            sb.append(" · 编号每次读取后重新生成，编辑后请重新 read 获取最新编号\n");
            sb.append(" · 空段落也会占一个编号（显示为 [Pn] 后无内容），这是有意为之，保证编号与实际位置一致\n");
        }
        return sb.toString();
    }

    /**
     * 全文查找替换（正文段落 + 表格内段落）。
     *
     * @return 替换成功的次数
     */
    public static int replaceText(Path path, String find, String replace) throws IOException {
        int count = 0;
        try (InputStream in = Files.newInputStream(path);
             XWPFDocument doc = new XWPFDocument(in)) {

            for (XWPFParagraph p : doc.getParagraphs()) {
                count += replaceInParagraph(p, find, replace);
            }
            for (XWPFTable table : doc.getTables()) {
                for (XWPFTableRow row : table.getRows()) {
                    for (XWPFTableCell cell : row.getTableCells()) {
                        for (XWPFParagraph p : cell.getParagraphs()) {
                            count += replaceInParagraph(p, find, replace);
                        }
                    }
                }
            }
            if (count > 0) {
                saveAtomically(doc, path);
            }
        }
        return count;
    }

    /**
     * 按段落编号替换整段文本。
     *
     * <p><b>格式权衡</b>：整段替换会把新文本放进段落原有的第一个 Run，
     * 因此保留「段落样式 + 首个 Run 的字符格式」，但段内原本的混合格式（如局部加粗）会被合并为一种。
     * 这是整段替换的固有限制——需要保留混合格式时，应改用 replace_text 只替换变化的部分。</p>
     *
     * @param paragraphNo 段落编号（1 开始，与 read 输出一致）
     */
    public static void setParagraph(Path path, int paragraphNo, String text) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             XWPFDocument doc = new XWPFDocument(in)) {
            List<XWPFParagraph> paragraphs = doc.getParagraphs();
            if (paragraphNo < 1 || paragraphNo > paragraphs.size()) {
                throw new IllegalArgumentException("段落编号 P" + paragraphNo + " 超出范围（共 "
                        + paragraphs.size() + " 个段落）");
            }
            XWPFParagraph p = paragraphs.get(paragraphNo - 1);
            List<XWPFRun> runs = p.getRuns();
            if (runs == null || runs.isEmpty()) {
                XWPFRun run = p.createRun();
                run.setText(text == null ? "" : text);
            } else {
                // 保留首个 Run 的字符格式，清空其余 Run，避免残留旧文字
                runs.get(0).setText(text == null ? "" : text, 0);
                for (int i = 1; i < runs.size(); i++) {
                    runs.get(i).setText("", 0);
                }
            }
            saveAtomically(doc, path);
        }
    }

    /**
     * 按表格编号 + 行列号设置单元格文本。
     *
     * @param tableNo 表格编号（1 开始，与 read 输出一致）
     * @param row     行号（1 开始）
     * @param col     列号（1 开始）
     */
    public static void setTableCell(Path path, int tableNo, int row, int col, String text) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             XWPFDocument doc = new XWPFDocument(in)) {
            List<XWPFTable> tables = doc.getTables();
            if (tableNo < 1 || tableNo > tables.size()) {
                throw new IllegalArgumentException("表格编号 T" + tableNo + " 超出范围（共 "
                        + tables.size() + " 个表格）");
            }
            XWPFTable table = tables.get(tableNo - 1);
            List<XWPFTableRow> rows = table.getRows();
            if (row < 1 || row > rows.size()) {
                throw new IllegalArgumentException("行号 " + row + " 超出范围（表格 T" + tableNo
                        + " 共 " + rows.size() + " 行）");
            }
            XWPFTableRow tableRow = rows.get(row - 1);
            List<XWPFTableCell> cells = tableRow.getTableCells();
            if (col < 1 || col > cells.size()) {
                throw new IllegalArgumentException("列号 " + col + " 超出范围（该行共 " + cells.size() + " 列）");
            }
            XWPFTableCell cell = cells.get(col - 1);
            List<XWPFParagraph> cellParagraphs = cell.getParagraphs();
            if (cellParagraphs.isEmpty()) {
                XWPFParagraph p = cell.addParagraph();
                p.createRun().setText(text == null ? "" : text);
            } else {
                XWPFParagraph p = cellParagraphs.get(0);
                List<XWPFRun> runs = p.getRuns();
                if (runs == null || runs.isEmpty()) {
                    p.createRun().setText(text == null ? "" : text);
                } else {
                    runs.get(0).setText(text == null ? "" : text, 0);
                    for (int i = 1; i < runs.size(); i++) {
                        runs.get(i).setText("", 0);
                    }
                }
                // 单元格内多余的段落会残留旧文字，一并清空
                for (int i = 1; i < cellParagraphs.size(); i++) {
                    for (XWPFRun run : cellParagraphs.get(i).getRuns()) {
                        run.setText("", 0);
                    }
                }
            }
            saveAtomically(doc, path);
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 段落内替换：两层策略，目标是「能不动格式就不动」。
     *
     * <p><b>第一层（零损伤）</b>：只在单个 Run 内部替换。Run 是格式的最小单位，
     * 在它内部替换不会触碰任何格式属性。</p>
     *
     * <p><b>第二层（最小合并）</b>：Word 会把一个词自动拆到相邻多个 Run（例如中英文混排、
     * 拼写检查标记）。此时向后最多拼接 {@value #MAX_RUN_LOOKAHEAD} 个 Run，命中后把结果写入
     * 起始 Run（沿用它的格式），其余参与合并的 Run 清空。</p>
     *
     * <p><b>为什么不能整段拼接后统一写回</b>：那会让整段只剩第一个 Run 的格式，
     * 局部加粗/颜色全部丢失——这是 POI 替换文本最常见的翻车方式。</p>
     */
    private static int replaceInParagraph(XWPFParagraph p, String find, String replace) {
        List<XWPFRun> runs = p.getRuns();
        if (runs == null || runs.isEmpty() || find.isEmpty()) {
            return 0;
        }
        int count = 0;

        // 第一层：单 Run 内替换。
        // 注意一个 Run 可能包含多个 <w:t> 文本节（例如中间夹了换行符），必须逐节处理，
        // 否则第 2 个及之后的文本节永远替换不到——模型会以为改成功了，实际没改。
        for (XWPFRun run : runs) {
            int textNodes = run.getCTR() == null ? 0 : run.getCTR().sizeOfTArray();
            for (int t = 0; t < textNodes; t++) {
                String text = run.getText(t);
                if (text != null && text.contains(find)) {
                    run.setText(text.replace(find, replace), t);
                    count++;
                }
            }
        }

        // 第二层：跨 Run 命中（Word 会把一个词自动拆到相邻 Run）
        for (int i = 0; i < runs.size(); i++) {
            StringBuilder buffer = new StringBuilder();
            for (int j = i; j < Math.min(i + MAX_RUN_LOOKAHEAD, runs.size()); j++) {
                buffer.append(fullTextOf(runs.get(j)));
                String combined = buffer.toString();
                if (combined.contains(find)) {
                    runs.get(i).setText(combined.replace(find, replace), 0);
                    for (int k = i + 1; k <= j; k++) {
                        clearRun(runs.get(k));
                    }
                    count++;
                    i = j;              // 跳过已合并的 Run
                    break;
                }
            }
        }
        return count;
    }

    /** 读取 Run 的全部文本（一个 Run 可能含多个文本节） */
    private static String fullTextOf(XWPFRun run) {
        if (run.getCTR() == null) {
            return "";
        }
        int n = run.getCTR().sizeOfTArray();
        StringBuilder sb = new StringBuilder();
        for (int t = 0; t < n; t++) {
            String s = run.getText(t);
            if (s != null) {
                sb.append(s);
            }
        }
        return sb.toString();
    }

    /** 清空 Run 的全部文本节 */
    private static void clearRun(XWPFRun run) {
        if (run.getCTR() == null) {
            return;
        }
        int n = run.getCTR().sizeOfTArray();
        for (int t = 0; t < n; t++) {
            run.setText("", t);
        }
    }

    /**
     * 安全保存：先备份、写临时文件、最后原子替换。
     *
     * <p>POI 的所有修改都在内存中完成，{@code write} 才落盘——因此「中途异常 → 不写文件 → 原文件不变」，
     * 天然具备事务性。这里再加两层保险：备份原文件、原子替换避免写一半损坏。</p>
     */
    private static void saveAtomically(XWPFDocument doc, Path path) throws IOException {
        Path backup = path.resolveSibling(path.getFileName() + ".bak");
        Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                doc.write(out);
            }
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** 样式名精简：把 Heading1 / 标题 1 之类的长名称缩短，避免占用过多宽度 */
    private static String shortStyleName(String style) {
        if (style == null || style.isBlank()) {
            return null;
        }
        String s = style.trim();
        String lower = s.toLowerCase();
        if (lower.startsWith("heading")) {
            return "标题" + s.replaceAll("(?i)heading", "").trim();
        }
        if (lower.equals("normal") || s.equals("正文") || s.startsWith("Normal")) {
            return null;
        }
        return s.length() > 12 ? s.substring(0, 12) : s;
    }

    private static int maxColumns(List<XWPFTableRow> rows) {
        int max = 0;
        for (XWPFTableRow row : rows) {
            max = Math.max(max, row.getTableCells().size());
        }
        return max;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "…";
    }
}
