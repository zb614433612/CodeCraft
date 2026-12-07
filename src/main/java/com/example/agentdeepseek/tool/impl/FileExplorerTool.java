package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.impl.readfile.CodeOutline;
import com.example.agentdeepseek.tool.impl.readfile.FileNotFoundHandler;
import com.example.agentdeepseek.tool.impl.readfile.FileReadEngine;
import com.example.agentdeepseek.tool.impl.readfile.FileReadResult;
import com.example.agentdeepseek.tool.impl.readfile.FileOutputFormatter;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 文件探索工具 — 合并 read_file / glob_files / grep_search / read_project_tree
 * 通过 action 参数区分操作，覆盖文件读取、文件名搜索、内容搜索、目录树展示四大能力。
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.READ, isPathSensitive = true, description = "文件探索（读/搜/树）")
public class FileExplorerTool implements Tool {

    // ============ 通用常量 ============
    /*
      遍历时整目录跳过的名称集合（精确匹配目录名，任意层级生效）。

      snapshots 于 2026-12-07 补入：快照备份就建在应用工作目录下，内容是源码副本，
      不排除的话 grep/glob 会把同一段代码搜出两份（一份现役、一份历史备份），
      AI 可能引用过期内容。项目根与子目录里叫 snapshots 的一并跳过。
     */
    private static final Set<String> EXCLUDED_DIRS = Set.of(
            ".git", "node_modules", "target", ".mvn", "dist",
            "build", ".idea", ".vscode", ".settings", ".classpath",
            ".project", "__pycache__", "venv", ".env", "coverage",
            ".gitlab", ".svn", "nbproject", "snapshots"
    );
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
            ".png", ".jpg", ".jpeg", ".gif", ".bmp", ".ico", ".svg",
            ".woff", ".woff2", ".ttf", ".eot",
            ".jar", ".zip", ".tar", ".gz", ".7z", ".rar",
            ".exe", ".dll", ".so", ".dylib",
            ".class", ".o", ".a", ".lib"
    );
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".java", ".kt", ".groovy", ".scala",
            ".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs", ".vue", ".css", ".scss", ".less", ".html",
            ".json", ".xml", ".yml", ".yaml",
            ".py", ".rb", ".go", ".rs", ".php", ".pl", ".pm", ".sh", ".bat", ".cmd",
            ".md", ".txt", ".properties", ".cfg", ".conf", ".ini", ".toml",
            ".sql", ".gradle", ".mvn", ".dockerfile",
            ".c", ".cpp", ".h", ".hpp", ".cs", ".swift", ".m", ".mm",
            // 日志/数据/补丁类文本 — 2026-09-22 增补（修复 .log 等文件被 grep 静默跳过的缺陷）
            ".log", ".csv", ".tsv", ".diff", ".patch", ".rst", ".adoc", ".jsonl", ".ndjson", ".lock"
    );

    private static final int GLOB_MAX_RESULTS = 200;
    /*
      grep 默认条数从 50 提到 100（单文件上限 100 → 200）：
      多返回 50 行约 2K token（≈0.004 元），而模型因为「只看到前 50 条」再搜一次是一整轮循环（≈0.58 元）。
      截断的判据永远是「会不会逼出下一次调用」，不是「数字小一点看着省」。
    */
    private static final int GREP_DEFAULT_MAX_RESULTS = 100;
    private static final long GREP_MAX_FILE_SIZE = 10 * 1024 * 1024; // 10MB
    private static final int GREP_MAX_MATCHES_PER_FILE = 200;
    private static final int TREE_DEFAULT_DEPTH = 3;
    private static final int TREE_MAX_DEPTH = 5;

    private final ObjectMapper mapper = new ObjectMapper();

    // ==================== Tool 接口 ====================

    @Override
    public String getName() {
        return "file_explorer";
    }

    @Override
    public String getDescription() {
        return "【适用场景】文件探索一站式工具，通过 action 参数选择操作模式。\n"
                + "⚠️ 调用示例：{\"action\":\"read\",\"file_path\":\"src/main/App.java\"} | "
                + "{\"action\":\"read\",\"file_path\":\"src/main/App.java\",\"symbol\":\"execute\"} | "
                + "{\"action\":\"read\",\"file_path\":\"src/main/App.java\",\"symbol\":\"doExec,doWait\"}（多符号一次读完） | "
                + "{\"action\":\"glob\",\"pattern\":\"**/*.java\"} | "
                + "{\"action\":\"tree\"}\n"
                + "【action 说明】\n"
                + "  read — 读取文件内容或列出目录（支持多符号 / 多区段 / 行范围 / 分页）\n"
                + "  glob — 按文件名模式搜索文件（如 **/*.java），最多返回 200 个文件（超出截断）\n"
                + "  grep — 按文件内容搜索文本或正则表达式\n"
                + "  tree — 查看项目目录树结构及文件类型统计\n"
                + "【read 的四种读法，按轮次成本从低到高】\n"
                + "  ① symbol=\"a,b,c\" 或 ranges=\"120-260,580-680\" —— 要多个定义 / 多段代码时一次读完"
                + "【最省轮次，改多处必用】\n"
                + "  ② symbol=\"方法名\" —— 只看单个定义的完整代码\n"
                + "  ③ start_line/end_line —— 已知行号时精确取一段（单次输出上限 96KB）\n"
                + "  ④ 不带范围 —— 小文件一次读完；代码文件超过 96KB 时返回【带签名的结构骨架】"
                + "（每个方法带参数列表 + 行号），据此一次定位。\n"
                + "【典型工作流】\n"
                + "  1) 用 tree 了解项目结构\n"
                + "  2) 用 glob/grep 找到目标文件\n"
                + "  3) 用 read 读取具体内容（优先 ① 批量读，其次 ② 单符号）\n"
                + "【注意事项】\n"
                + "  · read 必填 file_path；glob/grep 必填 pattern；action 必填不可省略。\n"
                + "  · **同一文件不要反复读**：要改多处时，先把要看的定义列出来，用 ① 一次拿全；"
                + "确实缺一段再单独补读。\n"
                + "  · 读到的内容够用就动手：输出里的「剩余 N 行」只是告知还有多少，不要求读完。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode root = mapper.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");

        // === action（公共必填） ===
        ObjectNode action = props.putObject("action");
        action.put("type", "string");
        action.put("description", "【必填】操作类型。read=读取文件/目录；glob=按文件名搜索；grep=按内容搜索；tree=目录树。");
        ArrayNode actionEnum = action.putArray("enum");
        actionEnum.add("read");
        actionEnum.add("glob");
        actionEnum.add("grep");
        actionEnum.add("tree");

        // === read 参数 ===
        ObjectNode filePath = props.putObject("file_path");
        filePath.put("type", "string");
        filePath.put("description", "【read 时必填】文件或目录路径。支持相对路径如 'src/main/App.java'。传入目录时列出目录内容。");

        ObjectNode symbolProp = props.putObject("symbol");
        symbolProp.put("type", "string");
        symbolProp.put("description", "【read 可选，强烈推荐】按符号名读取定义（类名 / 方法名）。"
                + "支持逗号分隔多个：symbol='doExec,formatCompletedResult' 一次读完多个定义"
                + "（命中区间自动合并去重）。要改一个文件的多个方法时务必一次传全，不要一个方法调一次。"
                + "支持 Java/Kotlin/JS/TS/Go/Rust/C 系/Python；找不到时会把文件里的可用符号列出来。");

        ObjectNode rangesProp = props.putObject("ranges");
        rangesProp.put("type", "string");
        rangesProp.put("description", "【read 可选】一次读取多个不连续行段，格式「起始行-结束行」、逗号分隔。"
                + "示例：ranges='120-260,580-680'。已知要改哪几段时用它代替多次 start_line/end_line，一轮拿全。");

        ObjectNode startLine = props.putObject("start_line");
        startLine.put("type", "integer");
        startLine.put("description", "【read 可选】起始行号（从1开始），与 end_line 配合。"
                + "单次输出上限 96KB；被截断时返回里会直接给出下一段的 start_line，按它续读即可，不要从头重读。");

        ObjectNode endLine = props.putObject("end_line");
        endLine.put("type", "integer");
        endLine.put("description", "【read 可选】结束行号（含该行），与 start_line 配合。与 page/page_size 互斥，同时指定时行范围优先。");

        ObjectNode page = props.putObject("page");
        page.put("type", "integer");
        page.put("description", "【read 可选】页码（从1开始），与 page_size 配合使用。"
                + "⚠️ 分页模式每页只返回 page_size 行，逐页读大文件很费轮次；"
                + "读大文件请优先用 symbol 或 start_line/end_line。");

        ObjectNode pageSize = props.putObject("page_size");
        pageSize.put("type", "integer");
        pageSize.put("description", "【read 可选】每页行数，默认 50，仅在使用了 page 时生效。");

        // === glob 参数 ===
        ObjectNode globPattern = props.putObject("pattern");
        globPattern.put("type", "string");
        globPattern.put("description", "【glob/grep 时必填】glob 模式或搜索文本。glob 示例：'**/*.java'、'**/pom.xml'。grep 示例：'userService'、'class\\\\s+\\\\w+'。");

        ObjectNode globRoot = props.putObject("root");
        globRoot.put("type", "string");
        globRoot.put("description", "【glob 可选】限制搜索范围到指定子目录。示例：'src/main'。留空=全项目搜索。");

        ObjectNode excludePattern = props.putObject("exclude_pattern");
        excludePattern.put("type", "string");
        excludePattern.put("description", "【glob 可选】排除文件/目录。系统已自动排除 .git/node_modules/target 等。示例：'**/test/**'。");

        // === grep 参数 ===
        ObjectNode include = props.putObject("include");
        include.put("type", "string");
        include.put("description", "【grep 可选】限定文件类型。示例：'*.java'（仅搜 Java）、'*.{ts,tsx}'（仅搜 TS）。");

        ObjectNode searchPath = props.putObject("path");
        searchPath.put("type", "string");
        searchPath.put("description", "【grep/tree 可选】限定目录范围。grep 时强烈建议指定！示例：'src/main/java'。tree 时指定子目录。");

        ObjectNode maxResults = props.putObject("max_results");
        maxResults.put("type", "integer");
        maxResults.put("description", "【grep 可选】最大返回匹配行数，默认 100，上限 500。超过限制时结果截断。");

        ObjectNode ignoreCase = props.putObject("ignore_case");
        ignoreCase.put("type", "boolean");
        ignoreCase.put("description", "【grep 可选】是否忽略大小写，默认 false。Java 代码建议 false，配置文件可设 true。");

        ObjectNode regex = props.putObject("regex");
        regex.put("type", "boolean");
        regex.put("description", "【grep 可选】是否正则模式，默认 true。搜普通变量名/方法名建议设 false 做精确文本匹配。");

        ObjectNode contextLines = props.putObject("context_lines");
        contextLines.put("type", "integer");
        contextLines.put("description", "【grep 可选】匹配行上下各显示 N 行，默认0。建议 2~3 理解代码语境，5+ 查看完整函数。");

        // === tree 参数 ===
        ObjectNode depth = props.putObject("depth");
        depth.put("type", "integer");
        depth.put("description", "【tree 可选】展开深度，默认3，最大5。初览用2-3层，深入分析用4-5层。");

        ObjectNode showFileCount = props.putObject("show_file_count");
        showFileCount.put("type", "boolean");
        showFileCount.put("description", "【tree 可选】是否显示文件类型分布统计图，默认 true。");

        ArrayNode required = root.putArray("required");
        required.add("action");
        return root;
    }

    // ==================== 执行入口 ====================

    @Override
    public String execute(JsonNode args) {
        String action = args.has("action") ? args.get("action").asText() : "";
        if (action.isEmpty()) {
            return "【参数缺失】'action' 参数缺失或为空。file_explorer 的 action 必须设为 'read' / 'glob' / 'grep' / 'tree' 之一。\n"
                    + "正确示例：{ \"action\": \"read\", \"file_path\": \"src/main/App.java\" }\n"
                    + "错误示例：{ \"file_path\": \"src/main/App.java\" } ← 缺少 action！";
        }
        return switch (action) {
            case "read" -> doRead(args);
            case "glob" -> doGlob(args);
            case "grep" -> doGrep(args);
            case "tree"  -> doTree(args);
            default -> "❌ 错误：未知的 action '" + action + "'，仅支持 read / glob / grep / tree 四种取值，请改为其中之一。";
        };
    }

    // ==================== action=read ====================

    private String doRead(JsonNode args) {
        String filePathStr = args.path("file_path").asText();
        if (filePathStr.isEmpty()) {
            return "【缺少参数】action=read 需要 file_path 参数。\n示例：file_path='src/main/App.java' 或 file_path='pom.xml'";
        }

        Path filePath = resolvePath(filePathStr);
        if (!Files.exists(filePath)) {
            Path searchDir = filePath.getParent();
            if (searchDir == null) searchDir = Paths.get(ProjectRootContext.get());
            String suggestion = FileNotFoundHandler.suggest(filePath, searchDir);
            if (suggestion != null) return suggestion;
            return "【文件不存在】" + filePath.toAbsolutePath() + "\n"
                    + "建议：先用 file_explorer action=glob 搜索文件名，或用 action=tree 了解项目结构";
        }
        if (!Files.isReadable(filePath)) {
            return "错误：路径不可读 - " + filePath.toAbsolutePath();
        }

        try {
            if (Files.isDirectory(filePath)) {
                var dirResult = FileReadEngine.readDirectory(filePath);
                return FileOutputFormatter.format(dirResult);
            }

            long fileSize = Files.size(filePath);
            if (fileSize > 100 * 1024 * 1024) {
                return "错误：文件太大（" + fileSize + " 字节），超过最大限制 100MB";
            }
            if (FileReadEngine.isBinaryFile(filePath)) {
                return "错误：文件包含大量二进制数据，不是文本文件 - " + filePath.toAbsolutePath();
            }

            Charset charset = FileEncodingDetector.detectCharset(filePath);

            // ① 多区段一次读完：改多处时最省轮次（一次调用拿全，不用分多次 start_line）
            String ranges = args.path("ranges").asText("").trim();
            if (!ranges.isEmpty()) {
                return doReadRanges(filePath, charset, ranges);
            }

            // ② 按符号读取：优先级最高——模型通常只想看某个方法，不必先读全文再回头定位。
            //    支持逗号分隔多个（symbol="a,b,c"）：一个文件要改多个方法时一次拿全。
            String symbol = args.path("symbol").asText("").trim();
            if (!symbol.isEmpty()) {
                return doReadSymbol(filePath, charset, fileSize, symbol);
            }

            boolean hasStartLine = args.has("start_line") && !args.path("start_line").isNull();
            boolean hasEndLine = args.has("end_line") && !args.path("end_line").isNull();
            boolean hasPage = args.has("page") && !args.path("page").isNull();

            // ③ 大文件且未指定范围：先返回结构骨架。
            // 与其返回「前 96KB 代码」（模型往往用不到这一段，还得继续往后翻），
            // 不如直接给出「有哪些类和方法、各在第几行」，让它一次定位到需要的部分。
            //
            // ⚠️ 仅对「能解析出结构」的代码文件启用：日志、JSON、Markdown 等类型
            // 骨架必然为空，若也走这个分支，模型既拿不到内容也没有导航线索，
            // 反而比直接读前 96KB 更差（凭空多一轮调用）。
            if (!hasStartLine && !hasEndLine && !hasPage
                    && fileSize > FileReadEngine.MAX_OUTPUT_BYTES
                    && CodeOutline.supports(filePath.getFileName().toString())) {
                return buildOutlineResponse(filePath, charset, fileSize);
            }

            if ((hasStartLine || hasEndLine) && hasPage) {
                log.warn("同时指定行范围和分页参数，优先使用行范围模式");
            }

            Integer start = hasStartLine ? safeInteger(args, "start_line") : null;
            Integer end = hasEndLine ? safeInteger(args, "end_line") : null;
            Integer pg = hasPage ? safeInteger(args, "page") : null;
            Integer ps = (args.has("page_size") && !args.path("page_size").isNull())
                    ? safeInteger(args, "page_size") : null;

            var result = FileReadEngine.read(filePath, charset, start, end, pg, ps);

            if (result.getLines().isEmpty() && result.getTotalLines() == 0) {
                return "提示：文件为空";
            }
            if (result.getLines().isEmpty() && start != null && start > 1) {
                return "提示：起始行 " + start + " 超出文件范围，文件共 " + result.getTotalLines() + " 行";
            }

            return FileOutputFormatter.format(result);
        } catch (IOException e) {
            log.error("读取文件失败: {}", filePath, e);
            return "错误：读取文件失败 - " + e.getMessage();
        } catch (Exception e) {
            log.error("读取文件异常: {}", filePath, e);
            return "错误：读取文件异常 - " + e.getMessage();
        }
    }

    // ==================== 按符号读取 ====================

    /** 骨架解析的体积上限：超过此大小不解析（避免把超大文件整个读进内存） */
    private static final long OUTLINE_MAX_FILE_SIZE = 5 * 1024 * 1024;

    /**
     * 按符号（类名 / 方法名）读取定义。
     *
     * <p>这是减少重复读取最直接的手段：模型想看某个方法时，
     * 不用「读全文 → 找到位置 → 再读一次」，一次调用即可拿到完整定义。</p>
     */
    private String doReadSymbol(Path filePath, Charset charset, long fileSize, String symbol) {
        String fileName = filePath.getFileName().toString();
        if (!CodeOutline.supports(fileName)) {
            return "【不支持按符号读取】" + fileName + " 的文件类型暂不支持符号解析。\n"
                    + "请改用 start_line/end_line 按行段读取：先用 action=\"grep\" 定位行号，再读该段。";
        }
        if (fileSize > OUTLINE_MAX_FILE_SIZE) {
            return "【文件过大】" + fileName + " 超过 " + (OUTLINE_MAX_FILE_SIZE / 1024 / 1024)
                    + "MB，不做符号解析。\n请改用 action=\"grep\" 定位行号后按行段读取。";
        }

        // 逗号分隔多个符号 → 一次读完。这是「同一文件读四五次」的主要来源：
        // 改多处时逐个 symbol 调用，每个定义一轮，轮次成本是批量读取的数倍。
        String[] names = symbol.split("[,，]");
        if (names.length > 1) {
            return doReadMultipleSymbols(filePath, charset, names);
        }

        List<String> allLines;
        try (Stream<String> stream = Files.lines(filePath, charset)) {
            allLines = stream.collect(Collectors.toList());
        } catch (IOException e) {
            return "错误：读取文件失败 - " + e.getMessage();
        }

        CodeOutline.Outline outline = CodeOutline.build(allLines, fileName);
        List<CodeOutline.Entry> matches = CodeOutline.find(outline, symbol);

        if (matches.isEmpty()) {
            return buildSymbolNotFoundMessage(fileName, symbol, outline);
        }

        CodeOutline.Entry target = matches.get(0);
        int start = Math.max(0, target.startLine() - 1);
        int end = Math.min(allLines.size() - 1, target.endLine() - 1);

        // 单个定义也可能超预算（超长方法），按字节上限截断
        List<String> slice = new ArrayList<>();
        long bytes = 0;
        boolean truncated = false;
        for (int i = start; i <= end; i++) {
            String line = allLines.get(i);
            bytes += line.getBytes(charset).length + 1L;
            if (bytes > FileReadEngine.MAX_OUTPUT_BYTES && slice.size() >= 10) {
                truncated = true;
                break;
            }
            slice.add(line);
        }

        int actualEndLine = start + slice.size();   // 1-based：最后一行行号
        boolean hasMore = truncated || actualEndLine < target.endLine();

        FileReadResult result = new FileReadResult(filePath, charset, slice,
                target.startLine(), actualEndLine, allLines.size(), allLines.size(),
                hasMore, false, truncated);

        StringBuilder sb = new StringBuilder();
        sb.append(FileOutputFormatter.format(result));
        if (matches.size() > 1) {
            sb.append("\n【同名定义】共找到 ").append(matches.size()).append(" 处，以上是第 1 处：\n");
            for (int i = 1; i < matches.size() && i < 10; i++) {
                CodeOutline.Entry other = matches.get(i);
                sb.append("  - ").append(other.kind()).append(" ").append(other.name())
                        .append("（第 ").append(other.startLine()).append(" - ")
                        .append(other.endLine()).append(" 行）\n");
            }
            sb.append("如需其余定义，可用 start_line/end_line 按上面给出的行号读取。\n");
        }
        return sb.toString();
    }

    /**
     * 一次读取多个符号定义（{@code symbol="a,b,c"}）。
     *
     * <p><b>为什么必须有</b>：改一个文件里的多处代码时，逐个 symbol 调用意味着
     * 「每个定义一轮工具调用」。实测改 4 个方法读了 5 次同一个文件，轮次成本是本方法的数倍。
     * 这里一次解析骨架、一次读文件、把所有命中定义按区间合并输出。</p>
     */
    private String doReadMultipleSymbols(Path filePath, Charset charset, String[] names) {
        String fileName = filePath.getFileName().toString();
        List<String> allLines;
        try (Stream<String> stream = Files.lines(filePath, charset)) {
            allLines = stream.collect(Collectors.toList());
        } catch (IOException e) {
            return "错误：读取文件失败 - " + e.getMessage();
        }

        CodeOutline.Outline outline = CodeOutline.build(allLines, fileName);
        List<CodeOutline.Entry> hits = new ArrayList<>();
        List<String> missed = new ArrayList<>();
        for (String raw : names) {
            String name = raw.trim();
            if (name.isEmpty()) {
                continue;
            }
            List<CodeOutline.Entry> found = CodeOutline.find(outline, name);
            if (found.isEmpty()) {
                missed.add(name);
            } else {
                hits.addAll(found);
            }
        }
        if (hits.isEmpty()) {
            return buildSymbolNotFoundMessage(fileName, String.join(",", names), outline);
        }

        // 按起始行排序并合并重叠/相邻区间：重载方法可能互相包含，重复输出纯属浪费
        hits.sort(Comparator.comparingInt(CodeOutline.Entry::startLine));
        List<int[]> merged = new ArrayList<>();
        for (CodeOutline.Entry entry : hits) {
            if (!merged.isEmpty()) {
                int[] last = merged.get(merged.size() - 1);
                if (entry.startLine() <= last[1] + 1) {
                    last[1] = Math.max(last[1], entry.endLine());
                    continue;
                }
            }
            merged.add(new int[]{entry.startLine(), entry.endLine()});
        }

        StringBuilder sb = new StringBuilder();
        sb.append("路径: ").append(filePath.toAbsolutePath()).append("\n");
        sb.append("总行数: ").append(allLines.size()).append(" 行\n");
        sb.append("本次读取: ").append(hits.size()).append(" 个定义，合并为 ")
                .append(merged.size()).append(" 段\n");

        long bytes = 0;
        boolean truncated = false;
        for (int[] r : merged) {
            int s = Math.max(0, r[0] - 1);
            int t = Math.min(allLines.size() - 1, r[1] - 1);
            sb.append("\n== 第 ").append(r[0]).append('-').append(r[1]).append(" 行 ==\n");
            for (int i = s; i <= t; i++) {
                String line = allLines.get(i);
                bytes += line.getBytes(charset).length + 1L;
                if (bytes > FileReadEngine.MAX_OUTPUT_BYTES) {
                    truncated = true;
                    break;
                }
                sb.append(String.format("%5d │ ", i + 1)).append(line).append('\n');
            }
            if (truncated) {
                break;
            }
        }
        if (truncated) {
            sb.append("\n（输出已达 ").append(FileReadEngine.MAX_OUTPUT_BYTES / 1024)
                    .append(" KB 上限，剩余定义未显示；减少符号数量或改用 ranges 精确取段）\n");
        }
        if (!missed.isEmpty()) {
            sb.append("\n【未找到】").append(String.join("、", missed))
                    .append("——可用骨架里的名字重试，或改用 grep 定位\n");
        }
        return sb.toString();
    }

    /**
     * 一次读取多个不连续行段（{@code ranges="120-260,580-680"}）。
     *
     * <p>适用于「已经知道要改哪几段」的场景：比多次 start_line/end_line 调用少一半以上轮次。</p>
     */
    private String doReadRanges(Path filePath, Charset charset, String rangesSpec) {
        // ranges 需要按行号定位，必须整文件读入行列表：超大文件先拦下，避免把几百 MB 拉进内存
        long fileSize;
        try {
            fileSize = Files.size(filePath);
        } catch (IOException e) {
            return "错误：读取文件失败 - " + e.getMessage();
        }
        if (fileSize > OUTLINE_MAX_FILE_SIZE) {
            return "【文件过大】" + filePath.getFileName() + " 超过 "
                    + (OUTLINE_MAX_FILE_SIZE / 1024 / 1024)
                    + "MB，不支持按行段读取（需要先整文件定位行号）。\n"
                    + "请改用 action=\"grep\" 定位行号后按 start_line/end_line 小段读取。";
        }

        List<int[]> ranges = new ArrayList<>();
        for (String part : rangesSpec.split("[,，]")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            int dash = p.indexOf('-');
            if (dash <= 0) {
                continue;
            }
            try {
                int s = Integer.parseInt(p.substring(0, dash).trim());
                int t = Integer.parseInt(p.substring(dash + 1).trim());
                if (s > 0 && t >= s) {
                    ranges.add(new int[]{s, t});
                }
            } catch (NumberFormatException ignored) {
                // 单段格式错误跳过，其余段照常读
            }
        }
        if (ranges.isEmpty()) {
            return "【参数格式错误】ranges 应为「起始行-结束行」，多个段用逗号分隔。\n"
                    + "示例：ranges=\"120-260,580-680\"";
        }

        List<String> allLines;
        try (Stream<String> stream = Files.lines(filePath, charset)) {
            allLines = stream.collect(Collectors.toList());
        } catch (IOException e) {
            return "错误：读取文件失败 - " + e.getMessage();
        }
        if (allLines.isEmpty()) {
            return "提示：文件为空";
        }
        int total = allLines.size();
        ranges.sort(Comparator.comparingInt(a -> a[0]));

        StringBuilder sb = new StringBuilder();
        sb.append("路径: ").append(filePath.toAbsolutePath()).append("\n");
        sb.append("总行数: ").append(total).append(" 行\n");
        sb.append("本次读取: ").append(ranges.size()).append(" 段\n");

        long bytes = 0;
        boolean truncated = false;
        for (int[] r : ranges) {
            if (r[0] > total) {
                sb.append("\n== 第 ").append(r[0]).append('-').append(r[1])
                        .append(" 行 ==（超出文件范围，已跳过）\n");
                continue;
            }
            int s = Math.max(1, r[0]);
            int t = Math.min(total, r[1]);
            sb.append("\n== 第 ").append(s).append('-').append(t).append(" 行 ==\n");
            for (int i = s - 1; i < t; i++) {
                String line = allLines.get(i);
                bytes += line.getBytes(charset).length + 1L;
                if (bytes > FileReadEngine.MAX_OUTPUT_BYTES) {
                    truncated = true;
                    break;
                }
                sb.append(String.format("%5d │ ", i + 1)).append(line).append('\n');
            }
            if (truncated) {
                break;
            }
        }
        if (truncated) {
            sb.append("\n（输出已达 ").append(FileReadEngine.MAX_OUTPUT_BYTES / 1024)
                    .append(" KB 上限，后续段未显示；减少段数或缩小范围后重试）\n");
        }
        return sb.toString();
    }

    /** 符号未命中：列出文件里实际有哪些结构，帮模型改用正确的名字 */
    private String buildSymbolNotFoundMessage(String fileName, String symbol, CodeOutline.Outline outline) {
        StringBuilder sb = new StringBuilder();
        sb.append("【未找到符号】在 ").append(fileName).append(" 中没有找到名为「")
                .append(symbol).append("」的类或方法。\n");
        if (outline == null || outline.isEmpty()) {
            sb.append("该文件未识别出结构（可能是非代码文件或不支持的语法）。\n")
                    .append("建议：用 action=\"grep\" 搜索关键字定位行号，再用 start_line/end_line 读取。\n");
            return sb.toString();
        }
        sb.append("\n该文件包含以下结构（可直接用 symbol 读取）：\n");
        int limit = Math.min(30, outline.entries().size());
        for (int i = 0; i < limit; i++) {
            CodeOutline.Entry entry = outline.entries().get(i);
            sb.append("  - ").append(entry.kind()).append(" ").append(entry.name())
                    .append("（第 ").append(entry.startLine()).append(" 行）\n");
        }
        if (outline.entries().size() > limit) {
            sb.append("  ...（共 ").append(outline.entries().size()).append(" 个结构）\n");
        }
        return sb.toString();
    }

    /** 大文件骨架响应：只给结构与行号，不给大段代码 */
    private String buildOutlineResponse(Path filePath, Charset charset, long fileSize) {
        String fileName = filePath.getFileName().toString();
        if (fileSize > OUTLINE_MAX_FILE_SIZE) {
            return "【文件过大】" + fileName + " 超过 " + (OUTLINE_MAX_FILE_SIZE / 1024 / 1024)
                    + "MB，无法生成结构骨架。\n请改用 action=\"grep\" 定位行号后按行段读取。";
        }
        List<String> allLines;
        try (Stream<String> stream = Files.lines(filePath, charset)) {
            allLines = stream.collect(Collectors.toList());
        } catch (IOException e) {
            return "错误：读取文件失败 - " + e.getMessage();
        }
        CodeOutline.Outline outline = CodeOutline.build(allLines, fileName);
        return FileOutputFormatter.formatOutline(filePath, fileSize, outline, allLines.size());
    }

    // ==================== action=glob ====================

    private String doGlob(JsonNode args) {
        String patternStr = args.path("pattern").asText();
        String rootStr = args.path("root").asText();
        String excludeStr = args.path("exclude_pattern").asText();

        if (patternStr.isEmpty()) {
            return "【缺少参数】action=glob 需要 pattern 参数。\n示例：pattern='**/*.java' 搜索所有 Java 文件\n"
                    + "如果不知道搜什么，先用 action=tree 查看项目结构";
        }

        Path projectRoot = Paths.get(ProjectRootContext.get()).normalize().toAbsolutePath();
        /*
          不限制搜索根必须在项目内（2026-12-06 统一）。

          <p>此前只有 glob 这一个动作会拦项目外路径，而同一工具的 read / grep / tree 都放行 ——
          同一个工具四种动作三种态度，模型无法归纳出稳定规则，实际表现是「能读能搜却列不出来」，
          然后据此误判「这个工具只能在项目内」，放弃本来能做的事。</p>

          <p>本产品定位是单机通用 Agent：工作目录是给模型的参考项目目录，不是操作边界。
          读类操作没有破坏性，因此统一为「不限制、不标注」——与 read / grep / tree 保持一致。</p>
         */
        Path rootPath;
        if (!rootStr.isEmpty()) {
            rootPath = resolvePath(rootStr);
        } else {
            rootPath = projectRoot;
        }

        if (!Files.exists(rootPath)) {
            return "【目录不存在】" + rootPath.toAbsolutePath() + "\n"
                    + "建议：先用 action=tree 查看项目有哪些目录，确认路径拼写正确";
        }
        if (!Files.isDirectory(rootPath)) {
            return "【不是目录】" + rootPath.toAbsolutePath() + " 是一个文件，不是目录。\n"
                    + "建议：root 参数应指向目录而非文件，如 'src/main/java'";
        }

        String globPattern = patternStr.startsWith("glob:") ? patternStr : "glob:" + patternStr;
        final PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher(globPattern);
        } catch (Exception e) {
            return "【glob 语法错误】\n输入模式：" + patternStr + "\n错误原因：" + e.getMessage()
                    + "\n修正建议：检查通配符，** 匹配任意层目录，* 匹配文件名。"
                    + "\n常见模式：**/*.java / **/*.{js,ts} / **/pom.xml";
        }

        final PathMatcher excludeMatcher;
        if (!excludeStr.isEmpty()) {
            try {
                String exGlob = excludeStr.startsWith("glob:") ? excludeStr : "glob:" + excludeStr;
                excludeMatcher = FileSystems.getDefault().getPathMatcher(exGlob);
            } catch (Exception e) {
                return "【排除模式语法错误】\n输入：" + excludeStr + "\n错误原因：" + e.getMessage()
                        + "\n示例：'**/test/**' 排除测试目录，'**/*.min.js' 排除压缩文件";
            }
        } else {
            excludeMatcher = null;
        }

        List<FileEntry> results;
        try {
            results = walkGlob(rootPath, matcher, excludeMatcher);
        } catch (IOException e) {
            return "【搜索异常】读取文件系统时出错：" + e.getMessage()
                    + "\n建议：检查磁盘空间、文件权限，或缩小搜索范围重试";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("搜索模式：").append(patternStr).append("\n");
        if (!rootStr.isEmpty()) sb.append("搜索目录：").append(rootPath.toAbsolutePath()).append("\n");
        if (!excludeStr.isEmpty()) sb.append("排除模式：").append(excludeStr).append("\n");
        sb.append("匹配结果：共 ").append(results.size()).append(" 个文件");
        if (results.size() >= GLOB_MAX_RESULTS) {
            sb.append("（仅显示前 ").append(GLOB_MAX_RESULTS).append(" 个，请细化搜索模式）");
        }
        sb.append("\n────────────────────────────────────────\n");

        for (FileEntry r : results) {
            sb.append(String.format("  %-6s %s\n", formatSize(r.size), r.path));
        }
        if (results.isEmpty()) {
            sb.append("  （无匹配结果）\n\n提示：glob 模式示例\n");
            sb.append("  **/*.java        → 所有 Java 文件\n");
            sb.append("  src/**/*.ts       → src 下所有 TypeScript 文件\n");
            sb.append("  **/pom.xml        → 所有 pom.xml 文件\n");
            sb.append("  **/*.{js,ts}      → 所有 JS 和 TS 文件\n");
        }
        return sb.toString();
    }

    private List<FileEntry> walkGlob(Path rootPath, PathMatcher matcher, PathMatcher excludeMatcher) throws IOException {
        List<FileEntry> results = new ArrayList<>();
        Files.walkFileTree(rootPath, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String dirName = dir.getFileName().toString();
                if (EXCLUDED_DIRS.contains(dirName)) return FileVisitResult.SKIP_SUBTREE;
                if (excludeMatcher != null) {
                    Path relDir = rootPath.relativize(dir);
                    if (excludeMatcher.matches(relDir)) return FileVisitResult.SKIP_SUBTREE;
                    if (excludeMatcher.matches(relDir.resolve("_"))) return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (results.size() >= GLOB_MAX_RESULTS) return FileVisitResult.TERMINATE;
                Path relPath = rootPath.relativize(file);
                if (matcher.matches(relPath)) {
                    if (excludeMatcher == null || !excludeMatcher.matches(relPath)) {
                        results.add(new FileEntry(relPath.toString().replace('\\', '/'), attrs.size()));
                    }
                }
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                log.warn("访问文件失败，已跳过: {} - {}", file,
                        exc.getMessage() != null ? exc.getMessage() : exc.getClass().getSimpleName());
                return FileVisitResult.CONTINUE;
            }
        });
        results.sort(Comparator.comparing(r -> r.path));
        return results;
    }

    // ==================== action=grep ====================

    private String doGrep(JsonNode args) {
        String patternStr = args.path("pattern").asText();
        String includeGlob = args.path("include").asText();
        String searchPathStr = args.path("path").asText();
        int maxResults = safeInt(args, "max_results", GREP_DEFAULT_MAX_RESULTS, 1, 500);
        boolean ignoreCaseFlag = args.has("ignore_case") && args.get("ignore_case").asBoolean();
        boolean isRegex = !args.has("regex") || args.get("regex").asBoolean(); // 默认 true
        int ctxLines = safeInt(args, "context_lines", 0, 0, 20);

        if (patternStr.isEmpty()) {
            return "【缺少参数】action=grep 需要 pattern 参数。\n"
                    + "示例：pattern='userService'（搜索变量）、pattern='class\\\\s+\\\\w+'（搜索类定义，需 regex=true）";
        }

        Pattern searchPattern;
        try {
            int flags = ignoreCaseFlag ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
            searchPattern = isRegex ? Pattern.compile(patternStr, flags)
                                    : Pattern.compile(Pattern.quote(patternStr), flags);
        } catch (PatternSyntaxException e) {
            return "【正则表达式语法错误】\n输入：" + patternStr + "\n错误原因：" + e.getMessage()
                    + "\n方案A（推荐）：设 regex=false 进行纯文本搜索\n"
                    + "方案B：修正正则语法，注意特殊字符需要转义";
        }

        Path searchRoot;
        if (!searchPathStr.isEmpty()) {
            searchRoot = resolvePath(searchPathStr);
        } else {
            searchRoot = Paths.get(ProjectRootContext.get());
        }
        if (!Files.exists(searchRoot)) {
            return "【目录不存在】" + searchRoot.toAbsolutePath() + "\n"
                    + "建议：先用 action=tree 查看项目有哪些目录，确认 path 参数拼写正确";
        }
        if (!Files.isDirectory(searchRoot)) {
            return "【不是目录】" + searchRoot.toAbsolutePath() + " 是一个文件。\n"
                    + "建议：path 参数应指向目录而非文件，如 'src/main/java'";
        }

        final PathMatcher includeMatcher;
        if (!includeGlob.isEmpty()) {
            try {
                String g = includeGlob.startsWith("glob:") ? includeGlob : "glob:" + includeGlob;
                includeMatcher = FileSystems.getDefault().getPathMatcher(g);
            } catch (Exception e) {
                return "【include 语法错误】\n输入：" + includeGlob + "\n错误原因：" + e.getMessage()
                        + "\ninclude 使用 glob 语法：'*.java' 匹配所有 Java 文件";
            }
        } else {
            includeMatcher = null;
        }

        List<GrepHit> hits = searchGrep(searchRoot, searchPattern, includeMatcher, maxResults, ctxLines);

        StringBuilder sb = new StringBuilder();
        sb.append("搜索模式：").append(patternStr);
        if (!isRegex) sb.append("（纯文本）");
        if (ignoreCaseFlag) sb.append("（忽略大小写）");
        sb.append("\n");
        if (!includeGlob.isEmpty()) sb.append("文件过滤：").append(includeGlob).append("\n");
        sb.append("搜索目录：").append(searchRoot.toAbsolutePath()).append("\n");
        sb.append("匹配结果：共 ").append(hits.size()).append(" 个");
        if (hits.size() >= maxResults) {
            sb.append("（仅显示前 ").append(maxResults).append(" 个，请细化搜索条件）");
        }
        sb.append("\n────────────────────────────────────────\n");

        if (hits.isEmpty()) {
            sb.append("  （无匹配结果）\n\n【搜索建议】\n");
            sb.append("  1. 检查关键词拼写是否正确\n");
            sb.append("  2. 尝试 ignore_case=true 忽略大小写\n");
            sb.append("  3. 去掉 path 或 include 限制扩大搜索范围\n");
            sb.append("  4. 尝试更短或更通用的关键词\n");
            sb.append("  5. 如果是正则搜索，尝试 regex=false 做纯文本搜索\n");
            sb.append("  6. 目标文件为特殊后缀（非常见文本类型）时，用 include 参数显式指定该类型（如 '*.log'）即可搜索\n");
        } else {
            sb.append(renderGrepHits(hits));
        }
        return sb.toString();
    }

    /**
     * 渲染 grep 命中结果：按文件分组 + <b>合并重叠的上下文窗口</b>
     *
     * <h3>为什么必须合并（不合并会白烧一半 token）</h3>
     * <p>
     * 每个命中都带 {@code context_lines} 行上下文。当命中在文件里密集出现时
     * （例如在 500 行文件里搜 {@code token|usage} 命中 20 处、context_lines=5），
     * 相邻命中的上下文窗口会大量重叠，同一行被重复输出 2~5 次。
     * 实测一条 grep 结果 2 万字符里，超过一半是这种重复。
     * </p>
     * <p>
     * 合并后：同一行只出现一次；跨越不连续区间时插入 {@code ...} 表示省略，
     * 且不影响「哪一行是匹配行」（用 {@code >} 标记）的语义。
     * </p>
     *
     * <h3>历史 Bug 修复</h3>
     * <p>
     * 旧实现对 {@code contextBefore} / {@code contextAfter} 的<b>每一行都写同一个行号</b>
     * （{@code r.lineNum - r.contextBefore.size()} / {@code r.lineNum + 1}），
     * 导致输出里出现「5 - 内容A / 5 - 内容B / 5 - 内容C」这种错误行号，
     * 模型按行号去读会读到错的位置。此处改为逐行递增的真实行号。
     * </p>
     *
     * <p>包级可见 + 静态：便于单测直接构造 {@link GrepHit} 验证行号与合并行为。</p>
     */
    static String renderGrepHits(List<GrepHit> hits) {
        if (hits == null || hits.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        String currentFile = null;
        int fileMatchCount = 0;
        // 行号 → 行内容（TreeMap 保证按行号升序输出）
        TreeMap<Integer, GrepLine> lineMap = new TreeMap<>();

        for (GrepHit r : hits) {
            if (!r.filePath.equals(currentFile)) {
                if (currentFile != null) {
                    appendGrepFileBlock(sb, lineMap);
                    sb.append("    ... ").append(fileMatchCount).append(" 处匹配\n");
                }
                sb.append(r.filePath).append("\n");
                currentFile = r.filePath;
                fileMatchCount = 0;
                lineMap.clear();
            }
            fileMatchCount++;

            // 上下文首行的真实行号 = 匹配行号 - 上文行数（处理文件开头不足 ctxLines 的情况）
            int beforeStart = r.lineNum - r.contextBefore.size();
            for (int k = 0; k < r.contextBefore.size(); k++) {
                lineMap.putIfAbsent(beforeStart + k, new GrepLine(r.contextBefore.get(k), false));
            }
            // 匹配行优先级最高：覆盖同号上下文行
            lineMap.put(r.lineNum, new GrepLine(r.lineContent, true));
            for (int k = 0; k < r.contextAfter.size(); k++) {
                lineMap.putIfAbsent(r.lineNum + 1 + k, new GrepLine(r.contextAfter.get(k), false));
            }
        }
        if (currentFile != null && fileMatchCount > 0) {
            appendGrepFileBlock(sb, lineMap);
            sb.append("    ... ").append(fileMatchCount).append(" 处匹配\n");
        }
        return sb.toString();
    }

    /** 输出单个文件的行块；行号不连续处插 {@code ...} 表示中间被省略 */
    private static void appendGrepFileBlock(StringBuilder sb, TreeMap<Integer, GrepLine> lineMap) {
        Integer prev = null;
        for (Map.Entry<Integer, GrepLine> entry : lineMap.entrySet()) {
            if (prev != null && entry.getKey() > prev + 1) {
                sb.append("    ...\n");
            }
            GrepLine line = entry.getValue();
            sb.append("  ").append(String.format("%5d", entry.getKey()))
                    .append(line.match ? " > " : " - ")
                    .append(escapeLine(line.text))
                    .append("\n");
            prev = entry.getKey();
        }
    }

    private List<GrepHit> searchGrep(Path searchRoot, Pattern pattern, PathMatcher includeMatcher,
                                     int maxResults, int ctxLines) {
        List<GrepHit> results = new ArrayList<>();
        try {
            Files.walkFileTree(searchRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String dn = dir.getFileName().toString();
                    if (EXCLUDED_DIRS.contains(dn) || (dn.startsWith(".") && !dn.equals(".")))
                        return FileVisitResult.SKIP_SUBTREE;
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (results.size() >= maxResults) return FileVisitResult.TERMINATE;
                    try {
                        if (attrs.size() > GREP_MAX_FILE_SIZE || attrs.size() == 0) return FileVisitResult.CONTINUE;
                        String ext = getExtension(file.getFileName().toString()).toLowerCase();
                        if (BINARY_EXTENSIONS.contains(ext)) return FileVisitResult.CONTINUE;
                        if (includeMatcher != null) {
                            boolean m = includeMatcher.matches(file.getFileName())
                                    || includeMatcher.matches(searchRoot.relativize(file));
                            if (!m) return FileVisitResult.CONTINUE;
                        }
                        // 只跳过有已知扩展名但不在文本扩展名列表中的文件（如 .jar/.png），
                        // 无扩展名文件（Dockerfile/Makefile/.gitignore 等）保留，可能是文本文件。
                        // 【2026-09-22 修复】显式传入 include 时不再套用默认白名单（逃生通道）：
                        // 此前即使 include='*.log' 显式指定，非白名单扩展名仍被静默跳过，
                        // 导致日志文件等内容永远搜不到（且无任何提示）。
                        if (includeMatcher == null && !ext.isEmpty() && !TEXT_EXTENSIONS.contains(ext)) {
                            return FileVisitResult.CONTINUE;
                        }
                        searchInFile(file, searchRoot, pattern, ctxLines, maxResults, results);
                    } catch (Exception e) { log.debug("跳过文件: {} - {}", file, e.getMessage()); }
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) { log.error("搜索文件失败", e); }
        return results;
    }

    private void searchInFile(Path file, Path root, Pattern pattern, int ctxLines,
                              int maxResults, List<GrepHit> results) {
        String relPath = root.relativize(file).toString().replace('\\', '/');
        Charset charset = FileEncodingDetector.detectCharset(file);
        int matchCount = 0;
        try (BufferedReader reader = Files.newBufferedReader(file, charset)) {
            List<String> allLines = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) allLines.add(line);
            for (int i = 0; i < allLines.size(); i++) {
                if (results.size() >= maxResults) return;
                if (matchCount >= GREP_MAX_MATCHES_PER_FILE) break;
                if (pattern.matcher(allLines.get(i)).find()) {
                    matchCount++;
                    List<String> before = new ArrayList<>(), after = new ArrayList<>();
                    for (int j = Math.max(0, i - ctxLines); j < i; j++) before.add(allLines.get(j));
                    for (int j = i + 1; j <= Math.min(allLines.size() - 1, i + ctxLines); j++) after.add(allLines.get(j));
                    results.add(new GrepHit(relPath, i + 1, allLines.get(i), before, after));
                }
            }
        } catch (Exception e) { log.debug("搜索文件内容失败: {} - {}", file, e.getMessage()); }
    }

    // ==================== action=tree ====================

    private String doTree(JsonNode args) {
        String pathStr = args.path("path").asText();
        int depth = safeInt(args, "depth", TREE_DEFAULT_DEPTH, 1, TREE_MAX_DEPTH);
        boolean showStats = !args.has("show_file_count") || args.get("show_file_count").asBoolean();

        Path rootPath;
        if (!pathStr.isEmpty()) {
            rootPath = resolvePath(pathStr);
        } else {
            rootPath = Paths.get(ProjectRootContext.get());
        }

        if (!Files.exists(rootPath)) {
            return "【路径不存在】目录 " + rootPath.toAbsolutePath() + " 不存在。"
                    + "建议：1) 检查路径拼写 2) 不传 path 查看根目录确认目录名 3) 确认目录是否已被删除或重命名";
        }
        if (!Files.isDirectory(rootPath)) {
            return "【类型错误】路径 " + rootPath.toAbsolutePath() + " 是文件而非目录，无法展开。"
                    + "如需查看文件内容，请使用 action=read。";
        }

        TreeNode root = buildTree(rootPath, depth);
        if (root.children == null || root.children.isEmpty()) return "（空目录）";

        StringBuilder sb = new StringBuilder();
        sb.append("项目目录：").append(rootPath.toAbsolutePath()).append("\n");
        sb.append("────────────────────────────────────────\n");

        int overviewDepth = Math.min(2, depth);
        sb.append("【概览树】\n");
        renderTreeLevels(root.children, 0, overviewDepth - 1, "", sb);
        if (depth > 2) sb.append("  ...（完整 ").append(depth).append(" 层目录树见下方）\n");

        sb.append("\n【完整目录树（共 ").append(depth).append(" 层）】\n");
        if (depth <= 2) {
            renderTreeLevels(root.children, 0, depth - 1, "", sb);
        } else {
            sb.append("（第1-2层见上方概览树，以下为第3层及更深层展开）\n\n");
            renderDeepSubtrees(root, 0, new ArrayList<>(), depth, sb);
        }

        if (showStats) {
            AtomicInteger dirCount = new AtomicInteger(1), fileCount = new AtomicInteger(0);  // dirCount 含根节点
            Map<String, Integer> extCount = new TreeMap<>();
            collectStats(root, extCount, dirCount, fileCount);
            sb.append("\n【统计信息】\n");
            sb.append("  目录数：").append(dirCount.get()).append("\n");
            sb.append("  文件数：").append(fileCount.get()).append("\n");
            sb.append("  总条目：").append(dirCount.get() + fileCount.get()).append("\n");
            if (!extCount.isEmpty()) {
                sb.append("\n【文件类型分布】\n");
                int maxCount = extCount.values().stream().max(Integer::compare).orElse(1);
                extCount.entrySet().stream()
                        .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                        .forEach(e -> {
                            int barLen = Math.max(1, e.getValue() * 20 / maxCount);
                            sb.append(String.format("  %-12s %4d  %s%n", e.getKey(), e.getValue(), "█".repeat(barLen)));
                        });
            }
        }
        return sb.toString();
    }

    // ==================== tree 内部实现 ====================

    private static class TreeNode {
        final String name;
        final boolean isDirectory;
        List<TreeNode> children;
        TreeNode(String name, boolean isDirectory) { this.name = name; this.isDirectory = isDirectory; }
    }

    private record DirEntry(Path path, boolean isDirectory) {}

    private TreeNode buildTree(Path dir, int remainingDepth) {
        TreeNode node = new TreeNode(dir.getFileName().toString(), true);
        List<DirEntry> entries = listDir(dir);
        if (entries.isEmpty()) return node;
        List<TreeNode> children = new ArrayList<>();
        for (DirEntry entry : entries) {
            TreeNode child = new TreeNode(entry.path.getFileName().toString(), entry.isDirectory);
            if (entry.isDirectory && remainingDepth > 0) {
                TreeNode subNode = buildTree(entry.path, remainingDepth - 1);
                if (subNode.children != null && !subNode.children.isEmpty()) child.children = subNode.children;
            }
            children.add(child);
        }
        node.children = children;
        return node;
    }

    private List<DirEntry> listDir(Path dir) {
        List<DirEntry> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (EXCLUDED_DIRS.contains(name) || name.startsWith(".")) continue;
                if (Files.isSymbolicLink(entry)) { log.debug("跳过符号链接: {}", entry); continue; }
                result.add(new DirEntry(entry, Files.isDirectory(entry)));
            }
        } catch (IOException e) { log.warn("读取目录失败: {}", dir, e); }
        result.sort((a, b) -> {
            if (a.isDirectory != b.isDirectory) return a.isDirectory ? -1 : 1;
            return a.path.getFileName().toString().compareToIgnoreCase(b.path.getFileName().toString());
        });
        return result;
    }

    private void renderTreeLevels(List<TreeNode> siblings, int curLevel, int maxLevel, String prefix, StringBuilder sb) {
        for (int i = 0; i < siblings.size(); i++) {
            TreeNode node = siblings.get(i);
            boolean isLast = i == siblings.size() - 1;
            String connector = isLast ? "└── " : "├── ";
            sb.append(prefix).append(connector).append(node.name);
            if (node.isDirectory) {
                sb.append("/\n");
                if (curLevel < maxLevel && node.children != null) {
                    renderTreeLevels(node.children, curLevel + 1, maxLevel, prefix + (isLast ? "    " : "│   "), sb);
                }
            } else {
                sb.append("\n");
            }
        }
    }

    private void renderDeepSubtrees(TreeNode node, int curDepth, List<String> ancestors, int maxDepth, StringBuilder sb) {
        if (node.children == null) return;
        for (TreeNode child : node.children) {
            if (!child.isDirectory) continue;
            List<String> childAncestors = new ArrayList<>(ancestors);
            childAncestors.add(child.name);
            if (curDepth == 1) {
                sb.append(String.join("/", childAncestors)).append("/\n");
                if (child.children != null) renderChildrenRecursive(child.children, "", sb);
                sb.append("\n");
            } else {
                renderDeepSubtrees(child, curDepth + 1, childAncestors, maxDepth, sb);
            }
        }
    }

    private void renderChildrenRecursive(List<TreeNode> siblings, String prefix, StringBuilder sb) {
        for (int i = 0; i < siblings.size(); i++) {
            TreeNode node = siblings.get(i);
            boolean isLast = i == siblings.size() - 1;
            sb.append(prefix).append(isLast ? "└── " : "├── ").append(node.name)
                    .append(node.isDirectory ? "/\n" : "\n");
            if (node.isDirectory && node.children != null) {
                renderChildrenRecursive(node.children, prefix + (isLast ? "    " : "│   "), sb);
            }
        }
    }

    private void collectStats(TreeNode node, Map<String, Integer> extCount, AtomicInteger dirCount, AtomicInteger fileCount) {
        if (node.children == null) { if (node.isDirectory) dirCount.incrementAndGet(); return; }
        for (TreeNode child : node.children) {
            if (child.isDirectory) { dirCount.incrementAndGet(); collectStats(child, extCount, dirCount, fileCount); }
            else { fileCount.incrementAndGet(); String ext = getExtension(child.name);
                   extCount.merge(ext.isEmpty() ? "(无扩展名)" : ext, 1, Integer::sum); }
        }
    }

    // ==================== 工具方法 ====================

    private Path resolvePath(String pathStr) {
        Path path = Paths.get(pathStr);
        if (path.isAbsolute()) return path.normalize();
        return Paths.get(ProjectRootContext.get(), pathStr).normalize();
    }

    private String getExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) return "";
        return fileName.substring(dot).toLowerCase();
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1fK", bytes / 1024.0);
        return String.format("%.1fM", bytes / (1024.0 * 1024));
    }

    /** 行内空白归一：制表符转两空格、去掉 CR/LF（grep 输出与格式解析共用） */
    static String escapeLine(String line) {
        return line.replace("\t", "  ").replace("\r", "").replace("\n", "");
    }

    private int safeInt(JsonNode args, String key, int defaultVal, int min, int max) {
        if (!args.has(key) || args.get(key).isNull()) return defaultVal;
        try {
            int v = args.get(key).asInt();
            if (v < min) return defaultVal;
            if (v > max) return max;
            return v;
        } catch (Exception e) {
            log.warn("file_explorer {}: 解析失败，使用默认值 {}", key, defaultVal);
            return defaultVal;
        }
    }

    /** safeInt 的可空版本，解析失败时返回 null 而非默认值 */
    private Integer safeInteger(JsonNode args, String key) {
        if (!args.has(key) || args.get(key).isNull()) return null;
        try {
            return args.get(key).asInt();
        } catch (Exception e) {
            log.warn("file_explorer {}: 解析失败，返回 null。原始值: {}", key, args.get(key));
            return null;
        }
    }

    // ==================== 内部数据类 ====================

    private record FileEntry(String path, long size) {}

    /**
     * 单条 grep 命中。
     * <p>包级可见（非 private）是为了让单测能直接构造它来验证
     * {@link #renderGrepHits(List)} 的行号与窗口合并行为。</p>
     */
    record GrepHit(String filePath, int lineNum, String lineContent,
                   List<String> contextBefore, List<String> contextAfter) {}

    /** grep 渲染用的单行：内容 + 是否匹配行（合并窗口后同一行只保留一份） */
    private record GrepLine(String text, boolean match) {}
}
