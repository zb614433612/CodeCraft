package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.mcp.client.McpClientManager;
import com.example.agentdeepseek.ops.service.DataTransferService;
import com.example.agentdeepseek.knowledge.service.skill.SkillAssetService;
import com.example.agentdeepseek.util.TokenStore;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 系统管理接口
 * <p>
 * 提供"重置所有数据"与"备份导出 / 导入"能力：重置清空所有用户业务数据（会话、消息、技能、
 * 定时任务、用户、LLM Provider 配置等）并恢复出厂基础数据，同时删除文件类数据
 * （快照、日志、P2P 接收文件、附件暂存）；导出/导入用于重装或跨设备迁移后快速恢复配置数据
 * （LLM 配置、智能体、技能、聊天记录、踩坑经验、MCP 服务器、数据库连接）。
 * <p>
 * 替代原先 electron 主进程基于 exe mtime 的"覆盖安装自动清理"方案：
 * 破坏性操作改为用户在设置页显式触发，杜绝误删。
 */
@Slf4j
@RestController
@RequestMapping("/api/system")
@Tag(name = "系统管理", description = "系统数据管理（重置 / 导出 / 导入）")
public class SystemController {

    private final JdbcTemplate jdbcTemplate;

    /** 显式事务模板：resetData 分多段执行，只有「清表 + 重建出厂数据」这一段是事务的（见该方法注释） */
    private final TransactionTemplate resetTransactionTemplate;

    /** 重置后需失效全部会话（旧 token 仍在进程内缓存里 → 过滤器会继续放行） */
    private final TokenStore tokenStore;
    private final LLMClientManager llmClientManager;
    private final McpClientManager mcpClientManager;
    private final SkillAssetService skillAssetService;
    private final DataTransferService dataTransferService;
    private final ObjectMapper objectMapper;

    public SystemController(JdbcTemplate jdbcTemplate,
                            PlatformTransactionManager transactionManager,
                            LLMClientManager llmClientManager,
                            McpClientManager mcpClientManager,
                            SkillAssetService skillAssetService,
                            DataTransferService dataTransferService,
                            ObjectMapper objectMapper,
                            TokenStore tokenStore) {
        this.jdbcTemplate = jdbcTemplate;
        this.resetTransactionTemplate = new TransactionTemplate(transactionManager);
        this.llmClientManager = llmClientManager;
        this.mcpClientManager = mcpClientManager;
        this.skillAssetService = skillAssetService;
        this.dataTransferService = dataTransferService;
        this.objectMapper = objectMapper;
        this.tokenStore = tokenStore;
    }

    /** 应用名（取自 spring.application.name，与前端品牌一致） */
    @Value("${spring.application.name:CodeCraft}")
    private String appName;

    /**
     * 版本号（application.yml 的 app.version，由 Maven 资源过滤注入 @project.version@）。
     * <p>
     * IDE 直接运行 / 资源未过滤时会拿到字面量 `@project.version@`，由 {@link #resolveAppVersion()} 兜底。
     * </p>
     */
    @Value("${app.version:}")
    private String appVersion;

    /** 构建时间（application.yml 的 app.build-time，Maven 资源过滤注入） */
    @Value("${app.build-time:}")
    private String appBuildTime;

    /*
      三个上传文件的存储目录（可配置，与各自的 Store 保持同一个 key 与默认值）。
      重置时要把目录里的文件清掉：数据库记录没了、磁盘副本还在，就是一批无主文件；
      反过来若只删文件不清表，界面上会出现一堆点不开的缩略图。
     */
    @Value("${avatar.store.dir:data/avatars}")
    private String avatarStoreDir;

    @Value("${background.store.dir:data/backgrounds}")
    private String backgroundStoreDir;

    @Value("${file-asset.store.dir:data/file-assets}")
    private String fileAssetStoreDir;

    /** 版本号兜底值：资源过滤未生效时使用（与 pom.xml 的 &lt;version&gt; 保持一致） */
    private static final String FALLBACK_VERSION = "3.0.0";

    /**
     * 需要清空的业务表（按依赖顺序：先子表后父表）。
     *
     * <p><b>范围（2026-12-06 补齐）</b>：除菜单权限体系（sys_menu / sys_role / sys_role_menu，
     * 由 schema.sql 维护、清了会登不进去）外，所有用户可产生的数据都在这里。
     * 上一版漏了四组：踩坑经验（3 张）、文件资产（2 张）、MCP 服务器配置、数据库连接 ——
     * 而「数据导出」清单里是包含它们的，导致导出带得上、重置清不掉，语义不一致；
     * 且 file_asset 不清会留下一批指向已删文件的悬空记录。</p>
     */
    private static final String[] BUSINESS_TABLES = {
            // 消息与会话
            "conversation_message",
            "conversation_compaction",
            "sub_agent_log",
            /* 成本用量：与会话/消息同生命周期，重置后成本看板不应继续显示已删除会话的旧账 */
            "llm_token_usage",
            "conversation",
            "agent_task",
            /* 文件资产：先删引用记录再删资产本体 */
            "file_reference",
            "file_asset",
            // 定时任务与技能
            "schedule_task",
            "skill",
            /* 踩坑经验（成长体系）：归一化缓存 → 自学习规则 → 经验本体 */
            "lesson_norm_cache",
            "lesson_rule",
            "lesson",
            // 模型与智能体配置
            "llm_provider",
            "agent_config",
            "mcp_server",
            // 2026-12-17（第 2 轮补齐）：ACP 方向 A 的会话记录（reset-data 一并清；
            // 开关 / 白名单 / 校验档位都在 sys_config 里，随本表清空自动回到默认关闭）
            "acp_session_record",
            "db_connection",
            "sys_config",
            "sys_user",
            // P2P
            "p2p_chat_message",
            "p2p_agent_authorization",
            "p2p_agent_conversation"
    };

    /**
     * 主键不是自增 id 的表（重置自增起点时跳过）。
     *
     * <p>lesson_norm_cache 的主键是 cache_key（字符串），对它执行
     * {@code ALTER TABLE ... ALTER COLUMN id RESTART WITH 1} 会报「列不存在」，
     * 被 catch 后变成一条误导性的警告日志。</p>
     */
    private static final List<String> TABLES_WITHOUT_AUTO_ID = List.of("lesson_norm_cache");

    /**
     * 重置所有用户数据（仅管理员）
     * <p>
     * 保留系统基础表 sys_role / sys_menu / sys_role_menu（菜单权限体系，由 schema.sql 维护）。
     * <p>
     * <b>原子性边界（2026-12-06 修正）</b>：整个流程分三段，只有第一段在事务里。
     * <ol>
     *   <li><b>事务内</b>：清空业务表 + 重建出厂基础数据（内置 AI 助手；2026-12-17 起不再重建默认管理员）。
     *       这一段必须原子——任何一步失败就整体回滚，杜绝「表已清空但出厂数据没重建」这种半成品状态。</li>
     *   <li><b>事务外</b>：重置各表自增起点。{@code ALTER TABLE} 是 DDL，H2/MySQL 都会隐式提交，
     *       塞进事务会把上一段的原子性一起破坏（原实现正是如此：每张表清完立即提交，
     *       注释却承诺「整体回滚」）。失败只告警：自增没重置不影响可用性，只是新数据 ID 不从 1 开始。</li>
     *   <li><b>事务外</b>：刷新模型客户端缓存 + 删除文件类数据。前者是内存操作、后者是文件系统操作，
     *       都不可回滚，按「尽力而为」处理，失败不中断。</li>
     * </ol>
     */
    @PostMapping("/reset-data")
    @Operation(summary = "重置所有用户数据", description = "清空会话、消息、技能、定时任务、用户、LLM Provider 等全部业务数据并恢复出厂基础数据；同时删除快照、日志、P2P 接收文件、附件暂存目录。危险操作，需管理员权限。")
    public ApiResponse<Void> resetData(HttpServletRequest request) {
        checkAdmin(request);
        log.warn("收到重置所有数据的请求，由用户 {} 触发", request.getAttribute("username"));

        // ===== 第 1 段（事务内）：清空业务表 + 重建出厂基础数据 =====
        resetTransactionTemplate.executeWithoutResult(status -> {
            for (String table : BUSINESS_TABLES) {
                jdbcTemplate.execute("DELETE FROM " + table);
            }

            // 重建出厂基础数据（与 schema.sql 的 INSERT IGNORE 初始化保持一致）
            // 2026-12-17：不再重建默认管理员（admin/123456）——重置后回引导页由用户重建初始账号
            // 内置默认 AI 助手（schema.sql 同款：id=1 内置不可删改，provider_id=1 由用户创建 Provider 后绑定）
            jdbcTemplate.execute("INSERT INTO agent_config (id, name, description, avatar, system_prompt, tool_names, model_name, thinking_mode, execution_mode, temperature, work_dir, sort_order, enabled, is_default, is_builtin, provider_id, provider_code, character_profile, created_at, updated_at) "
                    + "VALUES (1, 'AI 助手', '默认的AI编程助手，拥有全部工具', '🤖', NULL, NULL, 'deepseek-v4-flash', 'non-thinking', 'manual', 0.3, NULL, 1, 1, 1, 1, 1, NULL, NULL, NOW(), NOW())");
            // 出厂配置项（sys_config 被清空后补回 schema.sql 里的那条，保持出厂状态完整）
            jdbcTemplate.execute("INSERT INTO sys_config (config_key, config_value) VALUES ('deepseek_api_key', '')");
        });

        // ===== 第 2 段（事务外）：重置自增起点（DDL 隐式提交，必须与清表分开做）=====
        for (String table : BUSINESS_TABLES) {
            if (TABLES_WITHOUT_AUTO_ID.contains(table)) {
                continue;   // 主键不是自增 id，没有自增起点可重置
            }
            try {
                jdbcTemplate.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH 1");
            } catch (Exception e) {
                log.warn("重置自增起点失败（不影响数据清空与可用性）: table={}, err={}", table, e.getMessage());
            }
        }

        // ===== 第 3 段（事务外）：刷新缓存 + 删除文件（不可回滚，失败仅告警）=====
        // 清空已删除的 Provider 客户端，防止残留 API Key
        try {
            llmClientManager.refreshClients();
        } catch (Exception e) {
            log.warn("重置后刷新 LLM Provider 缓存失败: {}", e.getMessage());
        }

        // 会话缓存：sys_user 已清空 → 旧 token 必须全部失效（否则旧 token 仍可调管理员接口）
        try { tokenStore.invalidateAll(); } catch (Exception e) { log.warn("重置后失效全部 token 失败: {}", e.getMessage()); }

        // MCP 外部连接：表清了但内存里的客户端与已注册工具还在，必须一起断，
        // 否则模型仍然能调用那些「已被删除」的 MCP 工具
        try {
            mcpClientManager.disconnectAll();
        } catch (Exception e) {
            log.warn("重置后断开 MCP 连接失败: {}", e.getMessage());
        }

        deleteDirContentsQuietly(Paths.get("snapshots"));
        deleteDirContentsQuietly(Paths.get("data/p2p/received"));
        deleteDirContentsQuietly(Paths.get(System.getProperty("java.io.tmpdir"), "codecraft-attachments"));
        // 三个上传文件目录：表已清空，磁盘副本一起清（只清内容，保留目录本身 —— 目录在 Store 启动时创建）
        deleteDirContentsQuietly(Paths.get(avatarStoreDir));
        deleteDirContentsQuietly(Paths.get(backgroundStoreDir));
        deleteDirContentsQuietly(Paths.get(fileAssetStoreDir));
        // 技能附件（scripts / references / assets）在用户数据区，随技能表一起清；
        // skillsRoot() 与 SkillAssetService 同一解析口径（app.userdata 或 user.dir/runtime）
        deleteDirContentsQuietly(skillAssetService.skillsRoot());
        // 注意：data/p2p/certs（TLS 自签密钥库）属于「设备身份」而不是用户数据，
        // 清了会让本机身份变掉、已配对设备全部需要重新确认，故意保留。
        deleteLogFiles();

        log.warn("所有数据已重置完成");
        return ApiResponse.success(null, "所有数据已重置，系统已恢复出厂默认状态");
    }

    // ==================== 版本信息 ====================

    /**
     * 解析后端版本号。
     * <p>
     * 三种来源按优先级：Maven 资源过滤注入的 {@code app.version} → 兜底常量。
     * 未替换的占位符（以 {@code @} 开头或含 {@code ${}}）视为无效，避免把 {@code @project.version@}
     * 原样显示到界面上。
     * </p>
     */
    private String resolveAppVersion() {
        String value = appVersion == null ? "" : appVersion.trim();
        if (value.isEmpty() || value.startsWith("@") || value.contains("${")) {
            return FALLBACK_VERSION;
        }
        return value;
    }

    /** 解析构建时间；未替换的占位符返回 null（前端不展示该行） */
    private String resolveBuildTime() {
        String value = appBuildTime == null ? "" : appBuildTime.trim();
        if (value.isEmpty() || value.startsWith("@") || value.contains("${")) {
            return null;
        }
        return value;
    }

    /**
     * 应用版本与运行环境信息（供「版本与更新」页展示）。
     * <p>
     * 与其它系统接口不同，本接口<b>不做管理员校验</b>：只返回版本号、构建时间与 JVM 运行环境，
     * 不含任何凭证或业务数据，普通用户也需要看到自己用的是什么版本。
     * </p>
     */
    @GetMapping("/version")
    @Operation(summary = "应用版本信息", description = "返回应用名、后端版本、构建时间与运行环境（Java / OS / PID）。任何登录用户可读，不含敏感数据。")
    public ApiResponse<Map<String, Object>> version() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", appName);
        info.put("version", resolveAppVersion());
        String buildTime = resolveBuildTime();
        if (buildTime != null) {
            info.put("buildTime", buildTime);
        }
        info.put("javaVersion", System.getProperty("java.version"));
        info.put("osName", System.getProperty("os.name"));
        info.put("osArch", System.getProperty("os.arch"));
        info.put("pid", ProcessHandle.current().pid());
        return ApiResponse.success(info);
    }

    // ==================== 数据导出 / 导入（备份与恢复） ====================

    /**
     * 数据统计：各类别当前数据量（行数），用于导出界面展示。
     */
    @GetMapping("/data-stats")
    @Operation(summary = "数据统计", description = "返回 7 个数据类别（LLM 配置/智能体/技能/聊天记录/踩坑经验/MCP 服务器/数据库连接）的当前行数，用于导出界面展示。")
    public ApiResponse<Map<String, Object>> dataStats(HttpServletRequest request) {
        checkAdmin(request);
        return ApiResponse.success(dataTransferService.stats());
    }

    /**
     * 导出备份：按类别导出为 JSON 备份文件（浏览器直接下载）。
     * <p>
     * types 为逗号分隔的类别 key（llmProvider/agent/skill/chat/lesson/mcp/dbConnection），
     * 缺省导出全部类别。备份文件包含 API Key、数据库密码密文等敏感信息（用于重装后免重新配置），
     * 前端已提示用户妥善保管。
     * </p>
     */
    @GetMapping("/export-data")
    @Operation(summary = "导出备份数据", description = "导出指定类别的数据为 JSON 备份文件。types 为逗号分隔的类别 key，缺省导出全部；文件含敏感凭证，请妥善保管。")
    public ResponseEntity<byte[]> exportData(@RequestParam(value = "types", required = false) String types,
                                             HttpServletRequest request) throws IOException {
        checkAdmin(request);
        List<String> categoryKeys = (types == null || types.isBlank()) ? List.of() : Arrays.asList(types.split(","));
        Map<String, Object> bundle = dataTransferService.exportData(categoryKeys);
        byte[] bytes = objectMapper.writeValueAsBytes(bundle);
        String filename = "codecraft-backup-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json";
        log.info("数据导出完成：类别 [{}]，文件 {}（{} 字节）", types == null ? "全部" : types, filename, bytes.length);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8))
                .body(bytes);
    }

    /**
     * 导入备份：上传 JSON 备份文件，按「同 id 覆盖更新 / 新 id 追加插入」合并导入（不清空现有数据）。
     * <p>
     * 导入完成后自动刷新 LLM Provider 内存缓存，使新导入的 Provider / API Key 立即生效；
     * 单行导入失败不中断整体，结果统计（新增/更新/失败）返回给前端展示。
     * </p>
     * <p>
     * 体积：multipart 全局上限 500MB（见 application.yml）。这里刻意用
     * {@code file.getInputStream()} 而不是 {@code file.getBytes()}——后者会把整个文件
     * 再复制一份到堆里，500MB 备份会在解析峰值上多占 500MB，直接拖出 OOM。
     * </p>
     */
    @PostMapping("/import-data")
    @Operation(summary = "导入备份数据", description = "上传此前导出的 JSON 备份文件，一键恢复数据（合并策略：同 id 覆盖更新、新 id 追加，不清空现有数据）。导入后自动刷新 LLM Provider 缓存。")
    public ApiResponse<Map<String, Object>> importData(@RequestParam("file") MultipartFile file,
                                                       HttpServletRequest request) throws IOException {
        checkAdmin(request);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要导入的备份文件");
        }
        Map<String, Object> bundle = objectMapper.readValue(file.getInputStream(), new TypeReference<Map<String, Object>>() {});
        Map<String, Object> result = dataTransferService.importData(bundle);

        // 导入的 LLM Provider / API Key 立即生效
        try {
            llmClientManager.refreshClients();
        } catch (Exception e) {
            log.warn("导入后刷新 LLM Provider 缓存失败: {}", e.getMessage());
        }

        String summary = "导入完成：新增 " + result.get("inserted") + " 条，更新 " + result.get("updated")
                + " 条，失败 " + result.get("failed") + " 条";
        log.info(summary);
        return ApiResponse.success(result, summary);
    }

    /**
     * 递归删除目录（含目录本身）。
     */
    private void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("删除文件失败: {} ({})", p, e.getMessage());
                }
            });
            log.info("已删除目录: {}", dir.toAbsolutePath());
        } catch (IOException e) {
            log.warn("删除目录失败: {} ({})", dir, e.getMessage());
        }
    }

    /**
     * 清空目录内容，但保留目录本身（resetData 专用）。
     *
     * <p>为什么不能直接删目录：avatars / backgrounds / file-assets 三个目录是在各自 Store
     * 的构造函数里创建的，运行期删掉后不会重建 —— 之后的头像上传、背景切换、文件上传
     * 都会因为目录不存在而失败，用户看到的是「重置完之后传什么都失败」。</p>
     */
    private void deleteDirContentsQuietly(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> children = Files.list(dir)) {
            children.forEach(this::deleteQuietly);
            log.info("已清空目录内容: {}", dir.toAbsolutePath());
        } catch (IOException e) {
            log.warn("清空目录失败: {} ({})", dir, e.getMessage());
        }
    }

    /**
     * 删除日志文件（仅 .log 文件；日志文件可能正被 logback 占用，失败忽略）
     */
    private void deleteLogFiles() {
        String logPath = System.getProperty("LOG_PATH", "./logs");
        Path logDir = Paths.get(logPath);
        if (!Files.isDirectory(logDir)) {
            return;
        }
        try (Stream<Path> list = Files.list(logDir)) {
            list.filter(p -> p.toString().endsWith(".log"))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                            log.info("已删除日志文件: {}", p);
                        } catch (IOException e) {
                            log.warn("删除日志文件失败（可能被占用）: {} ({})", p, e.getMessage());
                        }
                    });
        } catch (IOException e) {
            log.warn("遍历日志目录失败: {} ({})", logDir, e.getMessage());
        }
    }

    private void checkAdmin(HttpServletRequest request) {
        String role = (String) request.getAttribute("userRole");
        if (!"admin".equals(role)) {
            throw new RuntimeException("权限不足，需要管理员权限");
        }
    }
}
