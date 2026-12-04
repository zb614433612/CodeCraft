package com.example.agentdeepseek.tool.impl.office;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Office 文档读写服务回归测试。
 *
 * <p><b>测什么</b>：核心只测一件事——<b>读到的锚点能不能准确指向编辑目标</b>。
 * 模型改错文档，绝大多数不是不会改，而是「读取时看到的编号」和「编辑时实际命中的位置」对不上。
 * 因此这里重点验证三组：</p>
 *
 * <ol>
 *   <li><b>编号稳定性</b>：空段落必须占编号，否则 Pn 全部错位；</li>
 *   <li><b>跨 Run 替换</b>：一个词被拆在多个 Run 时仍能替换，且原格式不丢；</li>
 *   <li><b>Excel 读写一致</b>：写入的值 / 公式，读回来必须能对上。</li>
 * </ol>
 *
 * <p>运行方式（main 方法，非 JUnit）：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile &amp;&amp;
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *   -Dexec.mainClass=com.example.agentdeepseek.tool.impl.office.OfficeDocServiceTest \
 *   -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class OfficeDocServiceTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        System.out.println("=== Office 文档读写 回归测试 ===\n");
        wordReadStability();
        wordReplaceAcrossRuns();
        wordSetParagraph();
        wordSetTableCell();
        excelReadWrite();
        excelLeadingZero();
        wordMultiTextNode();

        System.out.println("\n=== 结果: " + passed + " 通过 / " + failed + " 失败 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== Word ====================

    /** 编号稳定性：空段落必须占一个编号，否则后续 Pn 全部错位 */
    static void wordReadStability() {
        Path created = null;
        try {
            final Path doc = createWord();
            created = doc;

            final String text = WordDocService.read(doc, 20000);

            test("Word 读取：包含段落编号 P1/P2/P3", () ->
                    text.contains("[P1]") && text.contains("[P2]") && text.contains("[P3]"));

            test("Word 读取：空段落也占编号（P2 内容为空但仍出现）", () -> {
                for (String line : text.split("\n")) {
                    if (line.startsWith("[P2]")) {
                        return line.replace("[P2]", "").trim().isEmpty();
                    }
                }
                return false;
            });

            test("Word 读取：P3 是空段落之后的段落（编号未错位）", () ->
                    text.contains("[P3] 第三段内容"));

            test("Word 读取：包含表格编号 T1 与行列标记", () ->
                    text.contains("【表格 T1】") && text.contains("[T1:R1]") && text.contains("[T1:R2]"));

            test("Word 读取：说明文字提示编号即编辑锚点", () ->
                    text.contains("set_paragraph") && text.contains("set_table_cell"));

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Word 读取测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    /** 跨 Run 替换：目标文本被拆在两个 Run 里，替换后原文格式要保留 */
    static void wordReplaceAcrossRuns() {
        Path created = null;
        try {
            final Path doc = createWord();
            created = doc;

            final int count = WordDocService.replaceText(doc, "第三段内容", "已被替换的段落");

            test("Word 替换：跨 Run 命中并替换成功", () -> count == 1);

            final String after = WordDocService.read(doc, 20000);
            test("Word 替换：替换后的文本可读回", () -> after.contains("已被替换的段落"));
            test("Word 替换：原文本已不存在", () -> !after.contains("第三段内容"));

            // 格式保留：第一段首 Run 是加粗的，替换不能影响它
            test("Word 替换：未命中的加粗格式保持原样", () -> {
                try (var in = Files.newInputStream(doc);
                     XWPFDocument d = new XWPFDocument(in)) {
                    XWPFRun firstRun = d.getParagraphs().get(0).getRuns().get(0);
                    return Boolean.TRUE.equals(firstRun.isBold());
                } catch (Exception e) {
                    return false;
                }
            });

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Word 替换测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    /** 按编号改段落：查表用的编号与编辑命中的段落必须是同一个 */
    static void wordSetParagraph() {
        Path created = null;
        try {
            final Path doc = createWord();
            created = doc;

            WordDocService.setParagraph(doc, 3, "P3 被整体替换");

            final String after = WordDocService.read(doc, 20000);
            test("Word 改段落：P3 内容已更新", () -> after.contains("[P3] P3 被整体替换"));
            test("Word 改段落：P1、P2 未受影响", () ->
                    after.contains("[P1]") && after.contains("[P2]"));

            test("Word 改段落：编号越界时抛出可读异常", () -> {
                try {
                    WordDocService.setParagraph(doc, 999, "x");
                    return false;
                } catch (IllegalArgumentException e) {
                    return e.getMessage().contains("超出范围");
                } catch (Exception e) {
                    return false;
                }
            });

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Word 改段落测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    /** 表格单元格：Tn + 行列号要准确命中 */
    static void wordSetTableCell() {
        Path created = null;
        try {
            final Path doc = createWord();
            created = doc;

            WordDocService.setTableCell(doc, 1, 2, 2, "新值");

            final String after = WordDocService.read(doc, 20000);
            test("Word 改单元格：T1 第2行第2列已更新", () -> after.contains("新值"));
            // 改的正是 B2 单元格，改完后它变成「新值」，因此这里校验的是同一表格的其余三个单元格仍完好
            test("Word 改单元格：同表其他单元格未受影响", () ->
                    after.contains("A1") && after.contains("B1") && after.contains("A2"));

            test("Word 改单元格：表格编号越界时抛出可读异常", () -> {
                try {
                    WordDocService.setTableCell(doc, 9, 1, 1, "x");
                    return false;
                } catch (IllegalArgumentException e) {
                    return e.getMessage().contains("表格编号");
                } catch (Exception e) {
                    return false;
                }
            });

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Word 改单元格测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    // ==================== Excel ====================

    static void excelReadWrite() {
        Path created = null;
        try {
            final Path book = createExcel();
            created = book;

            // 读取：工作表列表
            final String overview = ExcelDocService.read(book, "", 100, 20000);
            test("Excel 读取：列出工作表名与行列数", () ->
                    overview.contains("测试表") && overview.contains("行"));

            // 读取：指定工作表内容
            final String content = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 读取：表头含列字母 A/B", () ->
                    content.contains("A") && content.contains("B"));
            test("Excel 读取：已有单元格值可见", () -> content.contains("标题A"));

            // 写值
            ExcelDocService.setCell(book, "测试表", "B2", "12345");
            final String afterCell = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 写值：B2 写入后能读回", () -> afterCell.contains("12345"));

            // 写公式：读回应显示公式原文并以 = 开头
            ExcelDocService.setFormula(book, "测试表", "C2", "=B2*2");
            final String afterFormula = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 写公式：读回显示公式原文（=B2*2）", () ->
                    afterFormula.contains("=B2*2"));

            // 批量写区域
            final int written = ExcelDocService.setRange(book, "测试表", "A5",
                    List.of(List.of("1月", "100"), List.of("2月", "200")));
            final String afterRange = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 批量写：写入 4 个单元格", () -> written == 4);
            test("Excel 批量写：区域内容可读回", () ->
                    afterRange.contains("1月") && afterRange.contains("2月"));

            // 坐标格式校验
            test("Excel 坐标：非法坐标抛出可读异常", () -> {
                try {
                    ExcelDocService.setCell(book, "测试表", "???", "x");
                    return false;
                } catch (IllegalArgumentException e) {
                    return e.getMessage().contains("坐标格式");
                } catch (Exception e) {
                    return false;
                }
            });

            // 工作表不存在
            test("Excel 工作表：不存在时给出现有工作表名", () -> {
                try {
                    ExcelDocService.setCell(book, "不存在的表", "A1", "x");
                    return false;
                } catch (IllegalArgumentException e) {
                    return e.getMessage().contains("测试表");
                } catch (Exception e) {
                    return false;
                }
            });

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Excel 读写测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    /** Excel 前导零：编号类内容（工号/订单号）必须原样保留，不能被转成数值 */
    static void excelLeadingZero() {
        Path created = null;
        try {
            final Path book = createExcel();
            created = book;

            ExcelDocService.setCell(book, "测试表", "A2", "00123");
            final String afterLeadingZero = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 前导零：00123 原样保留（不转成数值 123）", () ->
                    afterLeadingZero.contains("00123"));

            ExcelDocService.setCell(book, "测试表", "A3", "12345");
            final String afterNumeric = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 数字：普通数字仍按数值写入", () -> afterNumeric.contains("12345"));

            ExcelDocService.setCell(book, "测试表", "A4", "0.5");
            final String afterDecimal = ExcelDocService.read(book, "测试表", 100, 20000);
            test("Excel 小数：0.5 不被前导零规则误伤", () -> afterDecimal.contains("0.5"));

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Excel 前导零测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    /** Word 多文本节：一个 Run 含多个文本节时，第 2 个及之后的文本也要能替换 */
    static void wordMultiTextNode() {
        Path created = null;
        try {
            final Path doc = createWordWithMultiTextRun();
            created = doc;

            final int count = WordDocService.replaceText(doc, "BBB", "CCC");

            test("Word 多文本节：第二个文本节可被替换", () -> count >= 1);
            final String after = WordDocService.read(doc, 20000);
            test("Word 多文本节：替换后内容可读回", () -> after.contains("AAACCC"));
            test("Word 多文本节：原内容已不存在", () -> !after.contains("BBB"));

        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] Word 多文本节测试异常: " + e.getMessage());
        } finally {
            cleanup(created);
        }
    }

    // ==================== 测试夹具 ====================
    /**
     * 构造测试文档：
     * P1 加粗（两个 Run）、P2 空段落、P3 普通文本（被拆成两个 Run）、T1 两行两列。
     */
    static Path createWord() throws Exception {
        Path path = Files.createTempFile("office-test-", ".docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            // P1：加粗标题，两个 Run
            XWPFParagraph p1 = doc.createParagraph();
            XWPFRun r1 = p1.createRun();
            r1.setText("第一段");
            r1.setBold(true);
            XWPFRun r1b = p1.createRun();
            r1b.setText("标题");

            // P2：空段落（用来验证编号不会跳过空段）
            doc.createParagraph();

            // P3：文本拆成两个 Run，用于验证跨 Run 替换
            XWPFParagraph p3 = doc.createParagraph();
            p3.createRun().setText("第三段");
            p3.createRun().setText("内容");

            // 表格 T1：2 行 2 列
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("A1");
            table.getRow(0).getCell(1).setText("B1");
            table.getRow(1).getCell(0).setText("A2");
            table.getRow(1).getCell(1).setText("B2");

            try (OutputStream out = Files.newOutputStream(path)) {
                doc.write(out);
            }
        }
        return path;
    }

    /** 构造「单个 Run 含多个文本节」的文档，用于验证多文本节替换 */
    static Path createWordWithMultiTextRun() throws Exception {
        Path path = Files.createTempFile("office-multi-", ".docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph p = doc.createParagraph();
            XWPFRun run = p.createRun();
            run.setText("AAA", 0);                            // 第 1 个文本节
            run.getCTR().addNewT().setStringValue("BBB");     // 第 2 个文本节（真实文档中由换行等产生）
            try (OutputStream out = Files.newOutputStream(path)) {
                doc.write(out);
            }
        }
        return path;
    }

    /** 构造测试工作簿：一个名为「测试表」的工作表，A1 有值 */
    static Path createExcel() throws Exception {
        Path path = Files.createTempFile("office-test-", ".xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("测试表");
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("标题A");
            row.createCell(1).setCellValue(100);
            try (OutputStream out = Files.newOutputStream(path)) {
                wb.write(out);
            }
        }
        return path;
    }

    static void cleanup(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
            Files.deleteIfExists(path.resolveSibling(path.getFileName() + ".bak"));
            Files.deleteIfExists(path.resolveSibling(path.getFileName() + ".tmp"));
        } catch (Exception ignored) {
            // 临时文件清理失败不影响测试结论
        }
    }

    // ==================== 断言辅助 ====================

    interface Assertion {
        boolean check() throws Exception;
    }

    static void test(String name, Assertion assertion) {
        try {
            if (assertion.check()) {
                passed++;
                System.out.println("  [PASS] " + name);
            } else {
                failed++;
                System.out.println("  [FAIL] " + name);
            }
        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] " + name + " → " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
