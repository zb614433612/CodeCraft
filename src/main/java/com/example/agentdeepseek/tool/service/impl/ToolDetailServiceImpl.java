package com.example.agentdeepseek.tool.service.impl;

import com.example.agentdeepseek.tool.desktop.DesktopActionSummary;
import com.example.agentdeepseek.tool.permission.ToolPermissionRegistry;
import com.example.agentdeepseek.tool.service.ToolDetailService;
import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具调用展示详情实现（原 {@code util/OperationDetailGenerator}，批次 19 归位 tool 域）。
 * 从受限工具的参数中生成格式化 markdown 文本，注入到 thinking 流中展示给用户。
 * 权限判断委托给 ToolPermissionRegistry（统一来源）。
 */
@Slf4j
@Service
public class ToolDetailServiceImpl implements ToolDetailService {

    private final ToolPermissionRegistry permissionRegistry;

    public ToolDetailServiceImpl(ToolPermissionRegistry permissionRegistry) {
        this.permissionRegistry = permissionRegistry;
    }

    /**
     * 判断工具是否需要审查（委托给权限注册中心）
     */
    public boolean isRestricted(String toolName) {
        return permissionRegistry.requiresDataApproval(toolName);
    }

    /**
     * 从工具调用参数生成操作详情 markdown 文本
     *
     * @param toolName  工具名称
     * @param arguments 工具参数 JSON
     * @return 格式化的 markdown 文本，如果无需生成则返回 null
     */
    public String generate(String toolName, JsonNode arguments) {
        if (arguments == null) return null;
        return switch (toolName) {
            case "command" -> generateCommand(arguments);
            case "file_writer" -> generateFileWriter(arguments);
            case "execute_sql" -> generateExecuteSql(arguments);
            case "git_submit" -> generateGitSubmit(arguments);
            case "desktop_control" -> generateDesktopControl(arguments);
            default -> null;
        };
    }

    /**
     * 参数级展示元数据（前端工具卡片的「折叠摘要原料」）。
     *
     * <p>与 {@link #generate(String, JsonNode)} 的区别：那个产出 markdown（给授权弹窗看），
     * 这个产出结构化字段（给前端策略用）。只带参数里能知道的信息：action / target / summary；
     * 行数、退出码、增删行等结果级信息由前端从工具输出里补——工具实现换措辞时，
     * 前端最多丢一个角标，不会误判成败。</p>
     *
     * @return null 表示该工具没有专门的展示规则，由前端兜底策略处理
     */
    public Map<String, Object> generateMeta(String toolName, JsonNode arguments) {
        if (arguments == null || toolName == null) return null;
        return switch (toolName) {
            case "file_explorer" -> metaFileExplorer(arguments);
            case "file_writer" -> metaFileWriter(arguments);
            case "command" -> metaCommand(arguments);
            case "web_search" -> meta("search", str(arguments, "query"), "联网搜索");
            case "web_fetch" -> meta("fetch", str(arguments, "url"), "抓取网页");
            case "http_request" -> metaHttp(arguments);
            case "check_network" -> meta("check", str(arguments, "target_url"), "网络检测");
            case "execute_sql" -> metaSql(arguments);
            case "git" -> metaGit(arguments);
            case "agent" -> metaAgent(arguments);
            case "agent_invoke" -> metaAgentInvoke(arguments);
            case "task_manager" -> metaTaskManager(arguments);
            case "lesson" -> metaLesson(arguments);
            case "skill" -> metaSkill(arguments);
            case "mcp_server_manager" -> metaMcpServer(arguments);
            case "schedule_task" -> metaSchedule(arguments);
            case "project_info" -> metaProjectInfo(arguments);
            case "query_tool_history" -> metaToolHistory(arguments);
            case "chat_attachment" -> metaAttachment(arguments);
            case "ask_clarification" -> meta("ask", null, "向用户提问");
            case "browser" -> metaBrowser(arguments);
            case "desktop" -> metaDesktop(arguments);
            case "word_edit" -> metaWord(arguments);
            case "excel_edit" -> metaExcel(arguments);
            case "image_generate" -> meta("generate", str(arguments, "prompt"), "图像生成（Credits 计费）");
            case "video_generate" -> {
                String taskId = str(arguments, "task_id");
                yield taskId.isBlank()
                        ? meta("generate", str(arguments, "prompt"), "视频生成（Credits 计费）")
                        : meta("query", taskId, "查询视频任务");
            }
            case "render_page" -> metaRenderPage(arguments);
            default -> null;
        };
    }

    private static Map<String, Object> meta(String action, String target, String summary) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (action != null && !action.isBlank()) m.put("action", action);
        if (target != null && !target.isBlank()) m.put("target", truncate(target, 120));
        if (summary != null && !summary.isBlank()) m.put("summary", summary);
        return m.isEmpty() ? null : m;
    }

    /**
     * render_page：页面生成（标题 + 体积说明）。
     *
     * <p>页面源码不进 meta（几十 KB，前端按资产编号去取），这里只给标题与估算体积。</p>
     */
    private static Map<String, Object> metaRenderPage(JsonNode args) {
        String title = str(args, "title");
        String caption = str(args, "caption");
        String summary = caption.isBlank() ? "生成页面" : truncate("生成页面 · " + caption, 120);
        Map<String, Object> m = meta("render", title, summary);
        if (m == null) {
            m = new LinkedHashMap<>();
            m.put("action", "render");
            m.put("summary", summary);
        }
        String html = str(args, "html");
        if (!html.isBlank()) {
            m.put("size", html.length());
        }
        return m;
    }

    private static Map<String, Object> metaFileExplorer(JsonNode args) {
        String action = str(args, "action");
        return switch (action) {
            case "read" -> meta("read", str(args, "file_path"), "读取文件");
            case "glob" -> meta("glob", str(args, "pattern"), "搜索文件");
            case "grep" -> meta("grep", str(args, "pattern"), "搜索内容");
            case "tree" -> meta("tree", firstNonBlank(str(args, "path"), "项目目录"), "目录树");
            default -> meta(action, null, "文件探索");
        };
    }

    private static Map<String, Object> metaFileWriter(JsonNode args) {
        String filePath = firstNonBlank(str(args, "file_path"), str(args, "path"));
        String oldText = str(args, "old_text");
        // 批量编辑走 edits 数组、没有 old_text：不认它会误判成 write（前端标签与摘要都会偏）
        boolean batchEdit = args.path("edits").isArray() && !args.path("edits").isEmpty();
        String action = (!oldText.isEmpty() || batchEdit) ? "edit"
                : (!str(args, "file_path").isEmpty() || !str(args, "content").isEmpty()) ? "write" : "delete";
        String summary = switch (action) {
            case "edit" -> "编辑文件";
            case "write" -> "写入文件";
            default -> "删除文件";
        };
        return meta(action, filePath, summary);
    }

    private static Map<String, Object> metaCommand(JsonNode args) {
        String action = firstNonBlank(str(args, "action"), "exec");
        String target = "start".equals(action) || "exec".equals(action) ? str(args, "command") : str(args, "service_id");
        String summary = switch (action) {
            case "exec" -> "执行命令";
            case "start" -> "启动服务";
            case "logs" -> "查看服务日志";
            case "list" -> "服务列表";
            case "stop" -> "停止服务";
            case "wait" -> "等待任务";
            default -> "命令";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaHttp(JsonNode args) {
        String method = firstNonBlank(str(args, "method"), "GET");
        return meta(method.toLowerCase(), str(args, "url"), "HTTP 请求");
    }

    private static Map<String, Object> metaSql(JsonNode args) {
        String sql = str(args, "sql").trim();
        String upper = sql.toUpperCase();
        String action = upper.startsWith("SELECT") || upper.startsWith("SHOW") ? "query"
                : upper.startsWith("INSERT") ? "insert"
                : upper.startsWith("UPDATE") ? "update"
                : upper.startsWith("DELETE") ? "delete"
                : upper.startsWith("CREATE") || upper.startsWith("ALTER") || upper.startsWith("DROP") ? "ddl"
                : "sql";
        String target = firstNonBlank(str(args, "connection"), "系统库");
        return meta(action, target, "SQL " + action);
    }

    private static Map<String, Object> metaGit(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(
                str(args, "name"), str(args, "branch"), str(args, "message"),
                str(args, "path"), str(args, "remote"), str(args, "target"), str(args, "commit"));
        return meta(action, target, "Git");
    }

    private static Map<String, Object> metaAgent(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "agent_id"), str(args, "name"), arrayText(args, "agent_ids"));
        return meta(action, target, "子 Agent");
    }

    private static Map<String, Object> metaAgentInvoke(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "target_agent"), str(args, "call_id"), str(args, "session_id"));
        return meta(action, target, "智能体互调");
    }

    private static Map<String, Object> metaTaskManager(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "domain"), str(args, "task_id"), truncate(str(args, "text"), 60));
        String summary = switch (action) {
            case "create" -> "创建任务清单";
            case "complete" -> "完成任务";
            case "batch_complete" -> "批量完成任务";
            case "batch_reopen" -> "重开任务";
            case "list" -> "任务台账";
            case "ledger" -> "项目记录";
            case "note" -> "决策记录";
            default -> "任务";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaLesson(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "keyword"), str(args, "lesson_id"), str(args, "error_code"));
        String summary = switch (action) {
            case "search" -> "经验检索";
            case "record" -> "经验记录";
            case "complete" -> "经验补全";
            case "feedback" -> "经验反馈";
            case "list" -> "经验库";
            default -> "经验";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaSkill(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "skill_id"), str(args, "name"));
        String summary = switch (action) {
            case "create" -> "创建技能";
            case "update" -> "编辑技能";
            case "delete" -> "删除技能";
            case "list" -> "技能列表";
            case "load" -> "加载技能";
            case "assets" -> "技能资源";
            case "report" -> "技能反馈";
            default -> "技能";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaMcpServer(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "name"), str(args, "id"));
        String summary = switch (action) {
            case "create" -> "新建 MCP 服务器";
            case "update" -> "修改 MCP 服务器";
            case "delete" -> "删除 MCP 服务器";
            case "connect" -> "连接 MCP 服务器";
            case "disconnect" -> "断开 MCP 服务器";
            case "refresh" -> "刷新 MCP 工具";
            case "tools" -> "MCP 工具明细";
            case "list" -> "MCP 服务器列表";
            default -> "MCP";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaSchedule(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "name"), str(args, "id"), str(args, "natural_time"));
        String summary = switch (action) {
            case "create" -> "创建定时任务";
            case "list" -> "定时任务列表";
            case "update" -> "修改定时任务";
            case "delete" -> "删除定时任务";
            case "toggle" -> "启停定时任务";
            default -> "定时任务";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaProjectInfo(JsonNode args) {
        String scope = firstNonBlank(str(args, "scope"), "all");
        return meta(scope, firstNonBlank(str(args, "path"), "当前项目"), "项目信息");
    }

    private static Map<String, Object> metaToolHistory(JsonNode args) {
        return meta("query", firstNonBlank(str(args, "message_id"), str(args, "tool_name")), "历史工具调用");
    }

    private static Map<String, Object> metaAttachment(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "file_path"), str(args, "file_asset_id"), str(args, "attachment_id"));
        String summary = switch (action) {
            case "read_by_path" -> "读取本地文件";
            case "read_by_attachment" -> "读取聊天附件";
            case "read_by_file_asset" -> "读取文件资产";
            default -> "读取附件";
        };
        return meta(action, target, summary);
    }

    private static Map<String, Object> metaBrowser(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "url"), str(args, "ref"), str(args, "selector"), str(args, "text"), str(args, "key"));
        return meta(action, target, "浏览器");
    }

    private static Map<String, Object> metaDesktop(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "text"),
                !str(args, "x").isEmpty() && !str(args, "y").isEmpty() ? "(" + str(args, "x") + "," + str(args, "y") + ")" : "",
                arrayText(args, "actions"));
        return meta(action, target, "桌面自动化");
    }

    private static Map<String, Object> metaWord(JsonNode args) {
        String action = str(args, "action");
        String target = str(args, "file_path");
        if (!str(args, "paragraph_id").isEmpty()) target = firstNonBlank(target, "段落 P" + str(args, "paragraph_id"));
        return meta(action, target, "Word 文档");
    }

    private static Map<String, Object> metaExcel(JsonNode args) {
        String action = str(args, "action");
        String target = firstNonBlank(str(args, "file_path"), str(args, "cell"), str(args, "start_cell"));
        return meta(action, target, "Excel 文档");
    }

    private static String str(JsonNode args, String key) {
        JsonNode node = args.path(key);
        return node.isMissingNode() || node.isNull() ? "" : node.asText("");
    }

    private static String arrayText(JsonNode args, String key) {
        JsonNode node = args.path(key);
        if (!node.isArray() || node.isEmpty()) return "";
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) values.add(item.asText(""));
        return String.join(",", values);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    private static String truncate(String text, int max) {
        if (text == null) return "";
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }

    /**
     * desktop_control 动作摘要（授权弹窗预览）：逐条列出将要执行的键鼠动作（最多 6 条）。
     * 复用 DesktopActionSummary（与工具执行结果文案一致）。
     */
    private static String generateDesktopControl(JsonNode args) {
        String batch = DesktopActionSummary.summarizeBatch(args, 6);
        if (batch == null) return null;
        int count = DesktopActionSummary.extractActions(args).size();
        return "> **🖥️ 桌面操作**（" + count + " 个动作）\n\n" + batch + "\n"
                + "> ⚠️ 涉及真实键鼠操作；禁止用于密码/支付等敏感场景\n\n";
    }

    /**
     * command 网关：根据 action 参数分发到 exec/start/logs/stop/list 处理器
     */
    private static String generateCommand(JsonNode args) {
        String action = args.path("action").asText("");
        return switch (action) {
            case "exec" -> generateRunCommand(args, "💻 执行命令");
            case "start" -> generateRunCommand(args, "🚀 启动服务");
            case "stop", "logs", "list" -> generateServiceControl(args);
            default -> null;
        };
    }

    /**
     * file_writer 网关：根据参数特征分发到 write / edit / delete 处理器
     */
    private static String generateFileWriter(JsonNode args) {
        // 批量编辑: edits 数组（没有 old_text / content 字段）——
        // 不先判它就会掉进 write 分支，再因拿不到文件是否存在而误显示「创建文件」+ 空代码块
        if (args.path("edits").isArray() && !args.path("edits").isEmpty()) {
            return generateBatchEditFile(args);
        }
        // edit: 有 old_text 参数
        if (args.has("old_text") && !args.path("old_text").asText("").isEmpty()) {
            return generateEditFile(args);
        }
        // delete: 只有 path 参数，没有 file_path 也没有 content
        if (!args.has("file_path") && !args.has("content") && args.has("path")) {
            return generateDeleteFile(args);
        }
        // write: 默认（有 file_path + content）
        return generateWriteFile(args);
    }

    private static String generateWriteFile(JsonNode args) {
        String filePath = args.path("file_path").asText("");
        if (filePath.isEmpty()) return null;
        String content = args.path("content").asText("");
        boolean force = args.path("force").asBoolean(false);

        StringBuilder sb = new StringBuilder();
        boolean exists = false;
        String oldContent = null;

        // 尝试读取原文件内容生成 diff
        // 只有显式设置了项目根（isSet）才能信任相对路径的存在性判断：
        // 流式阶段生成摘要时上下文已清理，get() 会回退到 user.dir（启动目录），
        // 启动目录 ≠ 工作区时会把已存在文件误判成「创建文件」
        String resolvedPath = ProjectRootContext.isSet() ? resolvePath(filePath) : null;
        if (resolvedPath != null) {
            Path path = Paths.get(resolvedPath);
            if (Files.exists(path)) {
                exists = true;
                try {
                    oldContent = FileEncodingDetector.readString(path);
                } catch (Exception e) {
                    log.debug("读取原文件失败: {}", e.getMessage());
                }
            }
        }

        if (exists && oldContent != null) {
            sb.append("> **📄 修改文件:** `").append(filePath).append("`");
            if (force) sb.append(" (强制覆盖)");
            sb.append("\n\n```diff\n");
            sb.append(generateDiff(oldContent, content));
            sb.append("\n```\n\n");
        } else if (exists) {
            sb.append("> **📄 覆盖文件:** `").append(filePath).append("`\n\n");
            sb.append("```\n").append(truncateContent(content)).append("\n```\n\n");
        } else {
            // 解析不到项目根（resolvedPath == null）时无法判断文件是否已存在：
            // 不能武断写「创建文件」——那会把对已有文件的写入说成新建
            sb.append(resolvedPath == null
                    ? "> **📄 写入文件:** `" : "> **📄 创建文件:** `")
                    .append(filePath).append("`\n\n");
            sb.append("```\n").append(truncateContent(content)).append("\n```\n\n");
        }

        return sb.toString();
    }

    private static String generateEditFile(JsonNode args) {
        String filePath = args.path("file_path").asText("");
        String oldText = args.path("old_text").asText("");
        String newText = args.path("new_text").asText("");
        if (filePath.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("> **📄 编辑文件:** `").append(filePath).append("`\n\n");

        sb.append("```diff\n");
        sb.append(generateDiff(oldText, newText));
        sb.append("\n```\n\n");

        return sb.toString();
    }

    /**
     * 批量编辑（edits 数组）：每处给一段 old→new 的 diff。
     * 旧实现不认识 edits 参数，会落到 write 分支并误报「创建文件」+ 空代码块。
     */
    private static String generateBatchEditFile(JsonNode args) {
        String filePath = args.path("file_path").asText("");
        JsonNode edits = args.path("edits");
        if (filePath.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("> **📄 编辑文件:** `").append(filePath).append("`（共修改 ")
                .append(edits.size()).append(" 处）\n\n");
        for (int i = 0; i < edits.size(); i++) {
            JsonNode edit = edits.get(i);
            String oldText = edit.path("old_text").asText("");
            String newText = edit.path("new_text").asText("");
            sb.append("**第 ").append(i + 1).append(" 处**\n\n```diff\n")
                    .append(generateDiff(oldText, newText)).append("\n```\n\n");
        }
        return sb.toString();
    }

    private static String generateDeleteFile(JsonNode args) {
        String path = args.path("path").asText("");
        if (path.isEmpty()) return null;
        return "> **🗑️ 删除文件:** `" + path + "`\n\n";
    }

    private static String generateRunCommand(JsonNode args, String title) {
        String command = args.path("command").asText("");
        String cwd = args.path("cwd").asText("");
        String executable = args.path("executable").asText("");

        StringBuilder sb = new StringBuilder();
        sb.append("> **").append(title).append("**\n\n```bash\n");

        if (!command.isEmpty()) {
            sb.append(command);
        } else if (!executable.isEmpty()) {
            sb.append(executable);
            JsonNode argsNode = args.path("args");
            if (argsNode.isArray()) {
                for (JsonNode arg : argsNode) {
                    sb.append(" ").append(arg.asText());
                }
            }
        } else {
            sb.append("(空命令)");
        }
        sb.append("\n```\n\n");

        if (!cwd.isEmpty()) {
            sb.append("> 工作目录: `").append(cwd).append("`\n\n");
        }

        return sb.toString();
    }

    private static String generateExecuteSql(JsonNode args) {
        String sql = args.path("sql").asText("");
        if (sql.isEmpty()) return null;

        // 检测 SQL 类型
        String trimmed = sql.trim().toUpperCase();
        String label = "查询";
        if (trimmed.startsWith("INSERT")) label = "插入";
        else if (trimmed.startsWith("UPDATE")) label = "更新";
        else if (trimmed.startsWith("DELETE")) label = "删除";
        else if (trimmed.startsWith("ALTER") || trimmed.startsWith("CREATE")
                || trimmed.startsWith("DROP") || trimmed.startsWith("TRUNCATE")) {
            label = "DDL 变更";
        }

        return "> **🗄️ SQL " + label + "**\n\n```sql\n" + sql + "\n```\n\n";
    }

    private static String generateServiceControl(JsonNode args) {
        String action = args.path("action").asText("");
        if (action.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        switch (action) {
            case "list" -> sb.append("> **📋 列出后台服务**\n\n");
            case "logs" -> {
                int serviceId = args.path("service_id").asInt(0);
                int tail = args.path("tail").asInt(0);
                sb.append("> **📜 查看服务日志** #").append(serviceId);
                if (tail > 0) sb.append(" (最后 ").append(tail).append(" 行)");
                sb.append("\n\n");
            }
            case "stop" -> {
                int serviceId = args.path("service_id").asInt(0);
                boolean force = args.path("force").asBoolean(true);
                sb.append("> **⛔ 停止服务** #").append(serviceId);
                sb.append(force ? " (强制)" : " (优雅)");
                sb.append("\n\n");
            }
            default -> {
                return null;
            }
        }
        return sb.toString();
    }

    private static String generateGitSubmit(JsonNode args) {
        String action = args.path("action").asText("");
        return switch (action) {
            case "add" -> generateGitAdd(args);
            case "commit" -> generateGitCommit(args);
            case "push" -> generateGitPush(args);
            default -> null;
        };
    }

    private static String generateGitAdd(JsonNode args) {
        String path = args.path("path").asText("");
        if (path.isEmpty()) return null;

        boolean isAll = "all".equals(path) || ".".equals(path);
        return "> **📌 Git 暂存**" + (isAll ? " (全部变更)" : "") + "\n\n"
                + (isAll ? "" : "文件: `" + path + "`\n\n");
    }

    private static String generateGitCommit(JsonNode args) {
        String message = args.path("message").asText("");
        if (message.isEmpty()) return null;
        return "> **📦 Git 提交**\n\n提交信息: `" + message + "`\n\n";
    }

    private static String generateGitPush(JsonNode args) {
        String remote = args.path("remote").asText("origin");
        String branch = args.path("branch").asText("");
        if (branch.isEmpty()) return null;
        return "> **⬆️ Git 推送**\n\n远程: `" + remote + "` / 分支: `" + branch + "`\n\n";
    }

    /**
     * 生成简单的行级 diff（统一格式）
     */
    private static String generateDiff(String oldText, String newText) {
        String[] oldLines = oldText.split("\n", -1);
        String[] newLines = newText.split("\n", -1);
        List<String> diffLines = new ArrayList<>();

        int oi = 0, ni = 0;
        while (oi < oldLines.length || ni < newLines.length) {
            if (oi < oldLines.length && ni < newLines.length
                    && oldLines[oi].equals(newLines[ni])) {
                diffLines.add(" " + oldLines[oi]);
                oi++;
                ni++;
            } else {
                // 输出所有旧行（-）
                while (oi < oldLines.length
                        && (ni >= newLines.length || !oldLines[oi].equals(newLines[ni]))) {
                    diffLines.add("-" + oldLines[oi]);
                    oi++;
                }
                // 输出所有新行（+）
                while (ni < newLines.length
                        && (oi >= oldLines.length || !oldLines[oi].equals(newLines[ni]))) {
                    diffLines.add("+" + newLines[ni]);
                    ni++;
                }
            }
        }

        // 限制 diff 行数
        int maxLines = 100;
        if (diffLines.size() > maxLines) {
            int half = maxLines / 2;
            List<String> truncated = new ArrayList<>(diffLines.subList(0, half));
            truncated.add("... (" + (diffLines.size() - maxLines) + " 行被省略)");
            truncated.addAll(diffLines.subList(diffLines.size() - half, diffLines.size()));
            diffLines = truncated;
        }

        return String.join("\n", diffLines);
    }

    /**
     * 截断过长内容
     */
    private static String truncateContent(String content) {
        if (content == null) return "";
        if (content.length() > 2000) {
            return content.substring(0, 2000) + "\n... (共 " + content.length() + " 字符, 已截断)";
        }
        return content;
    }

    /**
     * 解析文件路径，支持相对路径
     */
    private static String resolvePath(String pathStr) {
        Path path = Paths.get(pathStr);
        if (path.isAbsolute()) {
            return path.normalize().toString();
        }
        String root = ProjectRootContext.get();
        if (root != null) {
            return Paths.get(root, pathStr).normalize().toString();
        }
        return null;
    }
}
