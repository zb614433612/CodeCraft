package com.example.agentdeepseek.tool;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 工具元数据一致性自检（main 自检，配合 scripts/run-selfchecks.cjs 运行）。
 *
 * <h3>它解决什么问题</h3>
 * <p>工具的「真源」是工具类本身（名字 / 描述 / 参数 schema），但周边有 7 处逻辑各维护一份
 * 按工具名索引的<b>第二真源</b>：必填参数表、空串白名单、动作推断、动作选项、默认动作、
 * 正确示例、需要 action 的工具集合。两边靠人同步，漏改是<b>静默失败</b>——已经有三次实例：
 * 必填表把 {@code file_path} 错登记成 {@code path}（合法调用被拦、工具从未执行）、
 * 批量编辑 4.5.0 上线但必填表没同步、工具合并改名后四张表仍指向旧名。</p>
 *
 * <h3>本自检的定位（方案 C）</h3>
 * <p><b>不重构任何生产代码</b>，只做只读扫描：把「漏改」从「运行时静默失效」提前到
 * 「自检时明确报错」。完整重构（工具自描述）成本约 1~2 周且影响全部 32 个工具，
 * 而本检查约 1 天就能覆盖八成风险。</p>
 *
 * <h3>检查项（编号对应下面输出）</h3>
 * <ol>
 *   <li><b>R1</b> {@code ACTION_REQUIRED_TOOLS} 的工具名必须真实存在（工具被删/改名后表未清）；</li>
 *   <li><b>R2</b> {@code REQUIRED_PARAMS} 的工具名必须真实存在；</li>
 *   <li><b>R3</b> 表里登记的<b>参数名</b>必须在该工具源码中出现过（专抓 file_path/path 错登）；</li>
 *   <li><b>R4</b> 表里登记的<b>动作名</b>必须在该工具源码中出现过（抓动作被改名/删除）；</li>
 *   <li><b>R5</b> 空串白名单的 {@code action:param} 必须在必填表里有对应登记（否则是无意义白名单）；</li>
 *   <li><b>R6</b> 动作推断 / 动作选项 / 默认动作 / 正确示例四个 switch 必须覆盖全部需 action 的工具
 *       （抓「合并改名后 switch 漏了新名字」——这正是 git 六合一后踩过的坑）；</li>
 *   <li><b>R7</b>（<b>WARN</b> 级）源码里出现 {@code "action"} 且实现 Tool 的工具，
 *       若不在需 action 集合里，提示人工确认（可能是不需要补齐的工具，也可能是漏登记）。</li>
 * </ol>
 *
 * <h3>新增工具时的同步清单（与上面检查项一一对应）</h3>
 * <pre>
 *   □ 工具类实现 Tool 接口，getName() 返回唯一名
 *   □ 有多动作参数（action）的 → 登记 ACTION_REQUIRED_TOOLS                    【R1/R7】
 *   □ 动作级必填参数 → 登记 REQUIRED_PARAMS，参数名必须与工具实际读取的一致        【R2/R3/R4】
 *   □ 允许空串的必填参数 → 登记 EMPTY_ALLOWED_PARAMS（键格式 action:param）       【R5】
 *   □ 动作推断 / 动作选项 / 默认动作 / 正确示例 四个 switch 补上新工具             【R6】
 *   □ mvn -q test-compile -DskipFrontend=true
 *   □ node scripts/run-selfchecks.cjs ToolMetadataConsistency
 * </pre>
 *
 * <h3>已知边界</h3>
 * <ul>
 *   <li>规则基于<b>源码文本</b>：参数名/动作名检查是「该字符串是否在工具源码中出现过」，
 *       粒度是工具级而非动作级——若同一工具不同动作各用不同参数名，可能漏报；
 *       但它能稳定抓住「完全不存在的名字」这类最高频事故。</li>
 *   <li>方法体提取靠花括号配平：若四个 switch 方法内部出现字符串形式的 {@code {} }，可能截断。</li>
 *   <li>本自检与被检代码强耦合：改写表名或方法签名时需同步更新本类（否则会明确报「解析失败」，
 *       而不是静默通过）。</li>
 * </ul>
 *
 * <p>运行：{@code node scripts/run-selfchecks.cjs ToolMetadataConsistency}</p>
 */
public class ToolMetadataConsistencyCheck {

    // ==================== 检查级别 ====================

    private enum Level { PASS, FAIL, WARN }

    /** 一条检查结论 */
    private record Finding(Level level, String rule, String message) {
    }

    // ==================== 被检数据的抽象（便于自测） ====================

    /**
     * 一个工具类的源码事实（从源码提取，不实例化——工具依赖 Spring 上下文，不能 new）。
     *
     * @param internal 是否实现 InternalTool（内部工具不注册给模型，不参与动作补齐体系，
     *                 R7 应当排除——否则已合并的旧工具会永久噪音）
     */
    private record ToolFacts(String toolName, String className, String source, boolean internal) {
    }

    /** 从 ToolExecutor 反射读到的三张表 */
    private record Registry(Set<String> actionRequired,
                            Map<String, Map<String, String[]>> requiredParams,
                            Map<String, Set<String>> emptyAllowed) {
    }

    // ==================== 正则 ====================

    /**
     * ⚠ 不要用正则提取字符串字面量：{@code "((?:[^"\\]|\\.)*)"} 在 10 万字符级源码上
     * 会因交替分支递归过深抛 StackOverflowError（本自检第一版就踩了）。
     * 下面一律手写单遍扫描（O(n)、无回溯、无递归）。
     */
    /**
     * case 子句（可能带多个标签，且标签可能跨行）。
     *
     * <p>⚠️ 两个坑都踩过，都是误报：</p>
     * <ol>
     *   <li><b>只匹配第一个标签</b>：{@code case "file_explorer", "file_writer" ->} 里的 file_writer
     *       会被当成「缺少分支」；</li>
     *   <li><b>不跨行</b>：git 的 case 标签排了两行（第二行没有 case 关键字），
     *       单行正则会整个漏掉，于是 git 被误报为缺分支。</li>
     * </ol>
     * <p>改为「从 case 起到最近的 -> 为止（允许换行）」后两个问题一起解决。
     * 本项目 switch 表达式统一用 {@code ->} 箭头语法，匹配箭头即可，无需兼容冒号写法。</p>
     */
    private static final Pattern CASE_CLAUSE = Pattern.compile("case\\s+([\\s\\S]*?)->");

    /**
     * 方法签名（允许 public / private / protected，兼容格式化）。
     *
     * <p>{@code extractToolKey} 在 ToolLoopManager 里是 public，ToolExecutor 里的四个 switch
     * 是 private，修饰符不能写死。</p>
     */
    private static Pattern methodSignature(String name) {
        return Pattern.compile("(?:private|public|protected)\\s+String\\s+" + name + "\\s*\\([^)]*\\)");
    }

    // ==================== 主流程 ====================

    public static void main(String[] args) throws Exception {
        System.out.println("===== 工具元数据一致性自检（方案 C：只读扫描，不改生产代码）=====\n");

        Path root = Paths.get(System.getProperty("user.dir"));
        Path srcRoot = root.resolve("src/main/java/com/example/agentdeepseek");
        Path executorSrc = srcRoot.resolve("tool/ToolExecutor.java");
        Path implDir = srcRoot.resolve("tool/impl");

        if (!Files.isRegularFile(executorSrc) || !Files.isDirectory(implDir)) {
            System.out.println("[FAIL] 找不到源码路径，请在项目根目录运行：" + root.toAbsolutePath());
            System.exit(1);
        }

        // 1) 反射读三张表（比正则解析稳：字段改名会抛异常而不是静默通过）
        Registry registry;
        try {
            registry = readRegistry();
        } catch (ReflectiveOperationException e) {
            System.out.println("[FAIL] 反射读取 ToolExecutor 的中央表失败（字段可能已改名）：" + e);
            System.out.println("       请同步更新本自检类中的字段名常量。");
            System.exit(1);
            return;
        }
        System.out.println("已读取中央表: 需action=" + registry.actionRequired().size()
                + " 个工具, 必填表=" + registry.requiredParams().size()
                + " 个工具, 空串白名单=" + registry.emptyAllowed().size() + " 个工具\n");

        // 2) 扫描工具实现
        Map<String, ToolFacts> tools = scanTools(implDir);
        System.out.println("已扫描工具实现: " + tools.size() + " 个（" + implDir.getFileName() + "）\n");

        // 3) 从 ToolExecutor 源码提取四个 switch 的 case
        String executorSource = Files.readString(executorSrc, StandardCharsets.UTF_8);
        Map<String, Set<String>> switchCases = new LinkedHashMap<>();
        List<Finding> parseFailures = new ArrayList<>();
        for (String method : List.of("inferAction", "getActionOptions", "getDefaultAction", "buildCorrectExample")) {
            Set<String> labels = extractSwitchCases(executorSource, method);
            if (labels == null) {
                parseFailures.add(new Finding(Level.FAIL, "R6",
                        "未能从 ToolExecutor 提取方法 " + method + " 的方法体（签名或格式已变，需同步本自检）"));
            }
            switchCases.put(method, labels == null ? Set.of() : labels);
        }

        // 4) 跑检查
        List<Finding> findings = new ArrayList<>(parseFailures);
        findings.addAll(check(registry, tools, switchCases));

        /*
          4.1) R8：重复调用检测的签名表（ToolLoopManager.extractToolKey，属于「第 8 张表」）。
          它不参与动作补齐，但也按工具名索引：若新工具只走 default（仅工具名），
          模型连续调用不同动作会被判成原地打转并终止循环——
          git 六合一、桌面对工具合并时都踩过（两处注释均有记录）。
         */
        Path loopManagerSrc = srcRoot.resolve("service/impl/ToolLoopManager.java");
        if (Files.isRegularFile(loopManagerSrc)) {
            String loopSource = Files.readString(loopManagerSrc, StandardCharsets.UTF_8);
            Set<String> dedupCases = extractSwitchCases(loopSource, "extractToolKey");
            if (dedupCases == null || dedupCases.isEmpty()) {
                findings.add(new Finding(Level.FAIL, "R8",
                        "未能从 ToolLoopManager 提取 extractToolKey 的 switch 分支（签名或格式已变，需同步本自检）"));
            } else {
                boolean missing = false;
                for (String toolName : registry.actionRequired()) {
                    if (!dedupCases.contains(toolName)) {
                        missing = true;
                        findings.add(new Finding(Level.FAIL, "R8",
                                "去重签名 extractToolKey 缺少工具 \"" + toolName + "\" 的分支"
                                        + "（连续调用不同动作会被误判为死循环、直接终止循环）"));
                    }
                }
                if (!missing) {
                    findings.add(new Finding(Level.PASS, "R8",
                            "去重签名已覆盖全部需 action 工具（" + dedupCases.size() + " 个分支）"));
                }
            }
        } else {
            findings.add(new Finding(Level.WARN, "R8", "找不到 ToolLoopManager.java，跳过去重签名检查"));
        }

        // 5) 检查器自测：用假数据验证规则不是「永远 PASS 的空壳」
        findings.addAll(selfTest());
        // 5.1) 推断规则自测：六个新增推断方法的「该猜的猜对、不该猜的不猜」
        findings.addAll(inferSelfTest());

        // 6) 输出
        int pass = 0, fail = 0, warn = 0;
        List<String> lines = new ArrayList<>();
        for (Finding f : findings) {
            switch (f.level()) {
                case PASS -> pass++;
                case WARN -> warn++;
                case FAIL -> fail++;
            }
            String tag = switch (f.level()) {
                case PASS -> "PASS";
                case WARN -> "WARN";
                case FAIL -> "FAIL";
            };
            String line = "[" + tag + "] " + f.rule() + "  " + f.message();
            lines.add(line);
            System.out.println(line);
        }

        System.out.println("\n===== 结果：" + pass + " 通过 / " + fail + " 失败 / " + warn + " 警告 =====");

        /*
          报告落盘（UTF-8）：中文 Windows 控制台默认 GBK，中文会乱码成「锟斤拷」，
          直接看标准输出无法判断具体哪条不一致。落盘后按 UTF-8 打开即可。
         */
        writeReport(root, lines, pass, fail, warn);

        if (fail > 0) {
            System.out.println("提示：FAIL 表示表与工具源码已经不一致，属于「静默失效」的根因，必须修。");
            System.exit(1);
        }
    }

    /** 把完整结论写到 target/tool-metadata-report.txt（UTF-8，便于人工查看） */
    private static void writeReport(Path root, List<String> lines, int pass, int fail, int warn) {
        try {
            Path report = root.resolve("target/tool-metadata-report.txt");
            Files.createDirectories(report.getParent());
            StringBuilder sb = new StringBuilder();
            sb.append("工具元数据一致性自检报告\n");
            sb.append("生成时间: ").append(java.time.LocalDateTime.now()).append("\n");
            sb.append("结果: ").append(pass).append(" 通过 / ").append(fail).append(" 失败 / ").append(warn).append(" 警告\n");
            sb.append("------------------------------------------------------------------------\n");
            for (String line : lines) {
                sb.append(line).append('\n');
            }
            Files.writeString(report, sb.toString(), StandardCharsets.UTF_8);
            System.out.println("报告已写入: target/tool-metadata-report.txt（UTF-8）");
        } catch (Exception e) {
            System.out.println("[WARN] 报告落盘失败（不影响结论）: " + e.getMessage());
        }
    }

    // ==================== 读取中央表（反射） ====================

    /**
     * 反射读取 ToolExecutor 的三张私有静态表。
     *
     * <p>为什么用反射而不是解析源码：表的结构（嵌套 Map / Set.of / String[]）用正则解析很脆，
     * 而反射拿到的就是运行时真值。字段改名会直接抛异常——这是<b>期望行为</b>：
     * 宁可自检报「读取失败」，也不要静默跳过检查。</p>
     */
    @SuppressWarnings("unchecked")
    private static Registry readRegistry() throws ReflectiveOperationException {
        Class<?> clazz = ToolExecutor.class;

        Field actionRequiredField = clazz.getDeclaredField("ACTION_REQUIRED_TOOLS");
        actionRequiredField.setAccessible(true);
        Set<String> actionRequired = new LinkedHashSet<>((Set<String>) actionRequiredField.get(null));

        Field requiredParamsField = clazz.getDeclaredField("REQUIRED_PARAMS");
        requiredParamsField.setAccessible(true);
        Map<String, Map<String, String[]>> requiredParams =
                new LinkedHashMap<>((Map<String, Map<String, String[]>>) requiredParamsField.get(null));

        Field emptyAllowedField = clazz.getDeclaredField("EMPTY_ALLOWED_PARAMS");
        emptyAllowedField.setAccessible(true);
        Map<String, Set<String>> emptyAllowed =
                new LinkedHashMap<>((Map<String, Set<String>>) emptyAllowedField.get(null));

        return new Registry(actionRequired, requiredParams, emptyAllowed);
    }

    // ==================== 扫描工具实现 ====================

    /** 递归扫描工具实现目录，提取「工具名 → 源码事实」 */
    private static Map<String, ToolFacts> scanTools(Path implDir) throws Exception {
        Map<String, ToolFacts> result = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(implDir)) {
            for (Path p : paths.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList()) {
                String source = Files.readString(p, StandardCharsets.UTF_8);
                // 只认实现了 Tool / InternalTool 的类
                if (!source.contains("implements Tool") && !source.contains("implements InternalTool")) {
                    continue;
                }
                String className = p.getFileName().toString().replace(".java", "");
                boolean internal = source.contains("implements InternalTool");
                String toolName = extractToolName(source);
                if (toolName == null) {
                    // 解析不到的记录一条空名事实，由 R7 提示人工确认（不静默跳过）
                    result.put("?未解析:" + className, new ToolFacts(null, className, source, internal));
                    continue;
                }
                result.put(toolName, new ToolFacts(toolName, className, source, internal));
            }
        }
        return result;
    }

    /**
     * 从工具源码提取 getName() 返回的工具名。
     *
     * <p>取「方法声明之后 400 字符内的第一个字符串字面量」：工具名实现几乎都是
     * {@code return "xxx";}，容错比严格匹配单行写法更好。</p>
     */
    private static String extractToolName(String source) {
        Matcher m = Pattern.compile("String\\s+getName\\s*\\(\\s*\\)").matcher(source);
        if (!m.find()) {
            return null;
        }
        String tail = source.substring(m.end(), Math.min(source.length(), m.end() + 400));
        return findFirstLiteral(tail);
    }

    /**
     * 找出文本中第一个合法的字符串字面量。
     *
     * <p><b>“遇到换行就放弃”只适用于字面量内部</b>（Java 字符串不能跨行）；
     * 扫描阶段（寻找开引号时）遇到换行是正常的——方法声明后往往先换行再写 return。
     * 本方法第一版把两者混为一谈，导致「getName 后紧跟换行」的工具全部解析失败（全线误报）。</p>
     *
     * @return null 表示没找到
     */
    private static String findFirstLiteral(String text) {
        int i = 0;
        int n = text.length();
        while (i < n) {
            if (text.charAt(i) != '"') {
                i++;          // 字符串外的换行无所谓，继续找开引号
                continue;
            }
            StringBuilder sb = new StringBuilder();
            i++;
            while (i < n) {
                char ch = text.charAt(i);
                if (ch == '\n') {
                    return null;   // 字面量内部跨行 → 不合法，放弃
                }
                if (ch == '\\' && i + 1 < n) {
                    sb.append(text.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (ch == '"') {
                    return sb.toString();
                }
                sb.append(ch);
                i++;
            }
            return null;
        }
        return null;
    }

    /**
     * 从 ToolExecutor 源码提取指定方法的 switch case 标签集合。
     *
     * @return null 表示方法体没找到（视为解析失败，由调用方报 FAIL）
     */
    private static Set<String> extractSwitchCases(String source, String methodName) {
        Matcher sig = methodSignature(methodName).matcher(source);
        if (!sig.find()) {
            return null;
        }
        int braceStart = source.indexOf('{', sig.end());
        if (braceStart < 0) {
            return null;
        }
        // 花括号配平（注释里出现 {} 会干扰，但四个 switch 方法的注释里没有裸花括号）
        int depth = 0;
        int end = -1;
        for (int i = braceStart; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        if (end < 0) {
            return null;
        }
        String body = source.substring(braceStart, end + 1);
        Set<String> labels = new LinkedHashSet<>();
        Matcher clause = CASE_CLAUSE.matcher(body);
        while (clause.find()) {
            // 一个 case 子句可能带多个标签（case "a", "b" ->），逐个提取
            Matcher lit = Pattern.compile("\"([^\"]*)\"").matcher(clause.group(1));
            while (lit.find()) {
                labels.add(lit.group(1));
            }
        }
        return labels;
    }

    // ==================== 检查规则 ====================

    private static List<Finding> check(Registry registry,
                                       Map<String, ToolFacts> tools,
                                       Map<String, Set<String>> switchCases) {
        List<Finding> out = new ArrayList<>();

        // ---------- R1：需 action 的工具名必须真实存在 ----------
        for (String toolName : registry.actionRequired()) {
            if (tools.containsKey(toolName)) {
                out.add(new Finding(Level.PASS, "R1", "需 action 工具存在: " + toolName));
            } else {
                out.add(new Finding(Level.FAIL, "R1",
                        "ACTION_REQUIRED_TOOLS 中的 \"" + toolName + "\" 找不到对应工具实现"
                                + "（工具被删除/改名后表未清理 → 动作补齐与校验对该工具永久失效）"));
            }
        }

        // ---------- R2 / R3 / R4：必填表 ----------
        for (Map.Entry<String, Map<String, String[]>> entry : registry.requiredParams().entrySet()) {
            String toolName = entry.getKey();
            ToolFacts facts = tools.get(toolName);
            if (facts == null) {
                out.add(new Finding(Level.FAIL, "R2",
                        "REQUIRED_PARAMS 中的 \"" + toolName + "\" 找不到对应工具实现（表未清理）"));
                continue;
            }
            Set<String> literals = collectLiterals(facts.source());
            for (Map.Entry<String, String[]> actionEntry : entry.getValue().entrySet()) {
                String action = actionEntry.getKey();
                // 动作名存在性（空键表示「无 action 的工具」，跳过）
                if (!action.isEmpty() && !literals.contains(action)) {
                    out.add(new Finding(Level.FAIL, "R4",
                            toolName + " 的必填表登记了动作 \"" + action + "\"，但该工具源码中从未出现此动作名"
                                    + "（动作被改名/删除 → 该校验永不命中或误拦）"));
                }
                for (String param : actionEntry.getValue()) {
                    if (literals.contains(param)) {
                        continue;
                    }
                    out.add(new Finding(Level.FAIL, "R3",
                            toolName + " 的必填表登记了参数 \"" + param + "\"（动作 " + (action.isEmpty() ? "无" : action)
                                    + "），但该工具源码中从未出现此参数名"
                                    + "（参数名错登会让合法调用被永久拦截，模型以为工具坏了）"));
                }
            }
        }
        if (!registry.requiredParams().isEmpty()) {
            out.add(new Finding(Level.PASS, "R2", "必填表覆盖 " + registry.requiredParams().size() + " 个工具，工具名均存在"));
        }

        // ---------- R5：空串白名单必须对应真实登记 ----------
        for (Map.Entry<String, Set<String>> entry : registry.emptyAllowed().entrySet()) {
            String toolName = entry.getKey();
            Map<String, String[]> rules = registry.requiredParams().get(toolName);
            for (String key : entry.getValue()) {
                int sep = key.indexOf(':');
                String action = sep >= 0 ? key.substring(0, sep) : "";
                String param = sep >= 0 ? key.substring(sep + 1) : key;
                boolean registered = rules != null && rules.containsKey(action)
                        && List.of(rules.get(action)).contains(param);
                if (registered) {
                    out.add(new Finding(Level.PASS, "R5", "空串白名单有效: " + toolName + " " + key));
                } else {
                    out.add(new Finding(Level.FAIL, "R5",
                            "空串白名单 " + toolName + " 的 \"" + key + "\" 在必填表中没有对应登记"
                                    + "（无意义白名单：要么必填表漏登记，要么白名单过期）"));
                }
            }
        }

        // ---------- R6：四个 switch 必须覆盖全部需 action 的工具 ----------
        for (Map.Entry<String, Set<String>> entry : switchCases.entrySet()) {
            String method = entry.getKey();
            Set<String> labels = entry.getValue();
            if (labels.isEmpty()) {
                continue; // 解析失败已单独记 FAIL
            }
            for (String toolName : registry.actionRequired()) {
                if (labels.contains(toolName)) {
                    continue;
                }
                out.add(new Finding(Level.FAIL, "R6",
                        method + " 缺少工具 \"" + toolName + "\" 的分支"
                                + "（漏 action 时该工具无法补齐/提示不可读 —— 工具合并改名后最常踩的坑）"));
            }
            out.add(new Finding(Level.PASS, "R6", method + " 已覆盖全部需 action 工具（" + labels.size() + " 个分支）"));
        }

        // ---------- R7：源码有 action 但未登记的提示（WARN，不阻断） ----------
        Set<String> notRegistered = new LinkedHashSet<>();
        for (ToolFacts facts : tools.values()) {
            if (facts.toolName() == null) {
                out.add(new Finding(Level.WARN, "R7",
                        "无法从 " + facts.className() + " 解析出 getName() 返回值，请人工确认工具名"));
                continue;
            }
            /*
              内部工具（implements InternalTool）不注册给模型，本来就不需要动作补齐，
              排除它们才能让警告只剩「模型可见但未纳入补齐体系」的真实缺口。
             */
            if (facts.internal()) {
                continue;
            }
            boolean hasActionParam = facts.source().contains("\"action\"");
            if (hasActionParam && !registry.actionRequired().contains(facts.toolName())) {
                notRegistered.add(facts.toolName());
            }
        }
        if (notRegistered.isEmpty()) {
            out.add(new Finding(Level.PASS, "R7", "未发现「有 action 参数但未登记需 action」的模型可见工具"));
        } else {
            out.add(new Finding(Level.WARN, "R7",
                    "以下模型可见工具源码出现 \"action\" 但不在 ACTION_REQUIRED_TOOLS：" + notRegistered
                            + "——若确实是多动作工具，缺 action 时不会前置拦截（多烧一轮）；"
                            + "若有意不纳入（如工具内部自带校验），可保持现状"));
        }

        return out;
    }

    /**
     * 收集工具源码里的全部字符串字面量（用于「名字是否出现过」的存在性判断）。
     *
     * <p>手写单遍扫描：遇到换行丢弃当前片段（Java 字面量不能跨行，跨行的引号只可能是
     * 注释或文本块）。不用正则的原因见 {@link #CASE_LABEL} 上方的说明。</p>
     */
    private static Set<String> collectLiterals(String source) {
        Set<String> out = new LinkedHashSet<>();
        int n = source.length();
        int i = 0;
        while (i < n) {
            if (source.charAt(i) != '"') {
                i++;
                continue;
            }
            StringBuilder sb = new StringBuilder();
            boolean terminated = false;
            i++;
            while (i < n) {
                char ch = source.charAt(i);
                if (ch == '\n') {
                    break;   // 跨行：不是合法字面量，丢弃
                }
                if (ch == '\\' && i + 1 < n) {
                    sb.append(source.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (ch == '"') {
                    terminated = true;
                    i++;
                    break;
                }
                sb.append(ch);
                i++;
            }
            if (terminated) {
                out.add(sb.toString());
            }
        }
        return out;
    }

    // ==================== 检查器自测 ====================

    /**
     * 用假数据验证检查规则真的能抓到问题。
     *
     * <p><b>为什么需要</b>：一个永远返回 PASS 的检查器比没有检查器更糟——它会给人虚假的安全感。
     * 这里构造三类「已知错误」，断言规则能分别报 FAIL；任一类没报出来，说明规则被改坏了。</p>
     */
    private static List<Finding> selfTest() {
        List<Finding> out = new ArrayList<>();

        // 假工具：file_demo 源码里只有 file_path，没有 path
        ToolFacts fakeTool = new ToolFacts("file_demo", "FileDemoTool",
                "implements Tool { public String getName() { return \"file_demo\"; } "
                        + "args.path(\"file_path\"); args.path(\"write\"); }",
                false);
        Map<String, ToolFacts> tools = Map.of("file_demo", fakeTool);

        // 假表：故意犯三个错
        Map<String, Map<String, String[]>> required = new LinkedHashMap<>();
        Map<String, String[]> rules = new LinkedHashMap<>();
        rules.put("write", new String[]{"path"});       // 错1：参数名写错（源码只有 file_path）
        required.put("file_demo", rules);
        required.put("ghost_tool", Map.of("", new String[]{"x"})); // 错2：不存在的工具

        Registry badRegistry = new Registry(
                Set.of("file_demo", "ghost_tool"),          // 错2 连带：ghost_tool 不存在
                required,
                Map.of("file_demo", Set.of("write:not_registered_param")) // 错3：白名单指向未登记参数
        );

        /*
          四个 switch 故意只覆盖别的工具（不含 file_demo）→ 应报「缺分支」。

          ⚠️ 不能传空集合：check() 把空集合当成「方法体解析失败」而跳过
          （那种情况已单独记 FAIL）。空集合只能测到跳过逻辑，测不到缺分支规则——
          本自测第一版就踩了这个坑，被自己报了出来。
         */
        Map<String, Set<String>> partialSwitches = new LinkedHashMap<>();
        for (String method : List.of("inferAction", "getActionOptions", "getDefaultAction", "buildCorrectExample")) {
            partialSwitches.put(method, Set.of("other_tool"));
        }

        List<Finding> findings = check(badRegistry, tools, partialSwitches);

        boolean caughtWrongParam = findings.stream().anyMatch(f -> f.level() == Level.FAIL && f.rule().equals("R3"));
        boolean caughtGhostTool = findings.stream().anyMatch(f -> f.level() == Level.FAIL && f.rule().equals("R2"));
        boolean caughtGhostActionRequired = findings.stream().anyMatch(f -> f.level() == Level.FAIL && f.rule().equals("R1"));
        boolean caughtBadWhitelist = findings.stream().anyMatch(f -> f.level() == Level.FAIL && f.rule().equals("R5"));
        boolean caughtMissingBranch = findings.stream().anyMatch(f -> f.level() == Level.FAIL && f.rule().equals("R6"));

        if (caughtWrongParam) {
            out.add(new Finding(Level.PASS, "SELF-TEST", "规则 R3 能抓到「参数名错登」（file_path 写成 path）"));
        } else {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "规则 R3 失效：构造的参数名错误没有被报出来"));
        }
        if (caughtGhostTool) {
            out.add(new Finding(Level.PASS, "SELF-TEST", "规则 R2 能抓到「表里登记了不存在的工具」"));
        } else {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "规则 R2 失效：幽灵工具没有被报出来"));
        }
        if (caughtGhostActionRequired) {
            out.add(new Finding(Level.PASS, "SELF-TEST", "规则 R1 能抓到「需 action 集合含幽灵工具」"));
        } else {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "规则 R1 失效：需 action 集合里的幽灵工具没有被报出来"));
        }
        if (caughtBadWhitelist) {
            out.add(new Finding(Level.PASS, "SELF-TEST", "规则 R5 能抓到「无意义的空串白名单」"));
        } else {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "规则 R5 失效：过期白名单没有被报出来"));
        }
        if (caughtMissingBranch) {
            out.add(new Finding(Level.PASS, "SELF-TEST", "规则 R6 能抓到「switch 缺工具分支」"));
        } else {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "规则 R6 失效：缺失分支没有被报出来"));
        }

        /*
          工具名提取自测（防止同类回归）：
          真实 getName() 写法是「方法声明 → 换行 → 缩进 → return "xxx"」——
          本检查器第一版把「遇到换行就放弃」误用到扫描阶段，导致全部工具解析失败、全线误报。
         */
        String sample = "public String getName() {\n        return \"demo_tool\";\n    }";
        String extracted = extractToolName(sample);
        if ("demo_tool".equals(extracted)) {
            out.add(new Finding(Level.PASS, "SELF-TEST", "工具名提取能跨行解析 getName()"));
        } else {
            out.add(new Finding(Level.FAIL, "SELF-TEST",
                    "工具名提取失效：getName() 跨行写法解析得到 " + extracted + "（期望 demo_tool）"));
        }

        return out;
    }

    // ==================== 推断规则自测 ====================

    /**
     * 验证六个新增推断方法的「该猜的猜对、不该猜的不猜」。
     *
     * <p><b>为什么必须测</b>：推断猜错会让一个<b>不该执行的动作真的执行</b>——
     * 比如把「只带 id 的 MCP 调用」猜成 delete，那是真删配置；
     * 把「只带 ref 的 browser 调用」猜成 click，那是真点在页面上。
     * 所以这六个方法的不确定分支必须返回 null（交给修复提示），不能「猜一个最像的」。</p>
     *
     * <p>实现方式：用真实 ToolExecutor 实例反射调用私有方法；依赖全部传 null——
     * 推断方法只用参数判断，不碰任何注入字段。构造器签名变化时本自检会编译失败（明确报错）。</p>
     */
    private static List<Finding> inferSelfTest() {
        List<Finding> out = new ArrayList<>();
        try {
            ObjectMapper mapper = new ObjectMapper();
            ToolExecutor executor = new ToolExecutor(
                    null, mapper, null, null, null, null, null, null, null, null, null, null);

            // excel_edit：只剩 file_path → read（安全）
            expectInfer(out, executor, mapper, "inferExcelEditAction",
                    "{\"file_path\":\"a.xlsx\"}", "read");
            // excel_edit：有 cell + value → set_cell
            expectInfer(out, executor, mapper, "inferExcelEditAction",
                    "{\"file_path\":\"a.xlsx\",\"cell\":\"A1\",\"value\":\"x\"}", "set_cell");
            // word_edit：有 find → replace_text
            expectInfer(out, executor, mapper, "inferWordEditAction",
                    "{\"file_path\":\"a.docx\",\"find\":\"x\"}", "replace_text");
            // browser：无参 → snapshot（纯读）
            expectInfer(out, executor, mapper, "inferBrowserAction", "{}", "snapshot");
            // browser：只有 ref → 必须不猜（click/hover/select 无法区分，猜错会真点在页面上）
            expectInfer(out, executor, mapper, "inferBrowserAction", "{\"ref\":\"e1\"}", null);
            // mcp_server_manager：只带 id → 必须不猜（猜成 delete 会真删配置）
            expectInfer(out, executor, mapper, "inferMcpServerManagerAction", "{\"id\":\"3\"}", null);
            // mcp_server_manager：无参 → list（安全）
            expectInfer(out, executor, mapper, "inferMcpServerManagerAction", "{}", "list");
            // lesson：无参 → list
            expectInfer(out, executor, mapper, "inferLessonAction", "{}", "list");
            // agent_invoke：只有 call_id → poll（读操作）
            expectInfer(out, executor, mapper, "inferAgentInvokeAction",
                    "{\"call_id\":\"c1\"}", "poll");
            // agent_invoke：带 call_ids → wait
            expectInfer(out, executor, mapper, "inferAgentInvokeAction",
                    "{\"call_ids\":[\"a\",\"b\"]}", "wait");
        } catch (Exception e) {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "推断规则自测无法执行（构造器签名或依赖可能已变）：" + e));
        }
        return out;
    }

    /** 执行一次推断断言：结果必须等于期望（null 表示「不得推断」） */
    private static void expectInfer(List<Finding> out, ToolExecutor executor, ObjectMapper mapper,
                                    String methodName, String argsJson, String expected) {
        try {
            Method m = ToolExecutor.class.getDeclaredMethod(methodName, JsonNode.class);
            m.setAccessible(true);
            Object actual = m.invoke(executor, mapper.readTree(argsJson));
            String label = methodName + "(" + argsJson + ")";
            if (expected == null ? actual == null : expected.equals(actual)) {
                out.add(new Finding(Level.PASS, "SELF-TEST",
                        "推断正确: " + label + " → " + (actual == null ? "不猜（交给修复提示）" : actual)));
            } else {
                out.add(new Finding(Level.FAIL, "SELF-TEST",
                        "推断错误: " + label + " 期望 " + (expected == null ? "不猜" : expected) + "，实际 " + actual));
            }
        } catch (Exception e) {
            out.add(new Finding(Level.FAIL, "SELF-TEST", "推断方法调用失败: " + methodName + " -> " + e));
        }
    }
}
