package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.McpServerConfig;
import com.example.agentdeepseek.ops.model.entity.Menu;
import com.example.agentdeepseek.ops.model.entity.Role;
import com.example.agentdeepseek.ops.model.entity.ScheduleTask;
import com.example.agentdeepseek.ops.model.entity.SysConfig;
import com.example.agentdeepseek.ops.model.entity.User;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ops 域数据访问测试（批次 11b：46 条注解 SQL 外置为 7 个 XML 后的等价性证明）。
 *
 * <p><b>为什么必须有这层</b>：SQL 从注解搬到 XML 时，编译器什么也检查不出来 ——
 * 语句 id 拼错、参数名不匹配、{@code <if>} 写错、resultMap 引用了错误的类，
 * 全都只在运行期以「找不到语句」或「结果为空」的形式暴露，而且往往要等到用户点了那个页面才发现。</p>
 *
 * <p>这里用 H2 内存库把 7 个 mapper 的语句逐个真跑一遍，另外专门盯两条容易写错的：</p>
 * <ul>
 *   <li><b>McpServer 的动态更新</b>：null 字段必须保持原值（headers 含密钥，全量覆盖会清空它）；</li>
 *   <li><b>ScheduleTask 的到期判定</b>：启用 + 时间已到 + 未超次数，三个条件缺一不可。</li>
 * </ul>
 */
class OpsMapperXmlTest {

    private static final String[] XML_PATHS = {
            "mapper/ops/UserMapper.xml",
            "mapper/ops/MenuMapper.xml",
            "mapper/ops/RoleMapper.xml",
            "mapper/ops/RoleMenuMapper.xml",
            "mapper/ops/SysConfigMapper.xml",
            "mapper/ops/ScheduleTaskMapper.xml",
            "mapper/ops/McpServerMapper.xml",
            // 2026-12-17：ACP 双向接入（一期）新增；真跑 CRUD 的用例在 AcpMapperSqlTest
            "mapper/ops/AcpSessionRecordMapper.xml",
            // 2026-12-17 二期：方向 B 的外部 ACP Agent 配置；真跑用例在 AcpAgentConfigMapperSqlTest
            "mapper/ops/AcpAgentConfigMapper.xml",
    };

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        // 每个用例独立库；MODE=MySQL 以支持 LIMIT offset,count 与 ON DUPLICATE KEY UPDATE
        dataSource.setURL("jdbc:h2:mem:ops_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            // 表结构照 schema.sql（批次 18 起 schedule_task 等表的 DDL 统一由 schema.sql 维护）
            st.execute("CREATE TABLE sys_user ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "username VARCHAR(50) NOT NULL UNIQUE,"
                    + "password VARCHAR(100),"
                    + "nickname VARCHAR(50),"
                    + "role VARCHAR(20) DEFAULT 'user',"
                    + "email VARCHAR(100),"
                    + "phone VARCHAR(20),"
                    + "avatar VARCHAR(255),"
                    + "status INT DEFAULT 1,"
                    + "create_time DATETIME,"
                    + "update_time DATETIME)");

            st.execute("CREATE TABLE sys_menu ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(50) NOT NULL,"
                    + "path VARCHAR(200),"
                    + "icon VARCHAR(50),"
                    + "parent_id BIGINT DEFAULT NULL,"
                    + "sort_order INT DEFAULT 0,"
                    + "permission_code VARCHAR(100),"
                    + "menu_type VARCHAR(20) DEFAULT 'LINK',"
                    + "visible BOOLEAN DEFAULT 1,"
                    + "status TINYINT DEFAULT 1,"
                    + "created_at DATETIME DEFAULT CURRENT_TIMESTAMP,"
                    + "updated_at DATETIME DEFAULT CURRENT_TIMESTAMP)");

            st.execute("CREATE TABLE sys_role ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(50) NOT NULL,"
                    + "code VARCHAR(50) NOT NULL UNIQUE,"
                    + "description VARCHAR(200),"
                    + "status TINYINT DEFAULT 1,"
                    + "created_at DATETIME DEFAULT CURRENT_TIMESTAMP,"
                    + "updated_at DATETIME DEFAULT CURRENT_TIMESTAMP)");

            st.execute("CREATE TABLE sys_role_menu ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "role_id BIGINT NOT NULL,"
                    + "menu_id BIGINT NOT NULL)");

            st.execute("CREATE TABLE sys_config ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "config_key VARCHAR(100) NOT NULL UNIQUE,"
                    + "config_value TEXT,"
                    + "updated_at DATETIME DEFAULT CURRENT_TIMESTAMP)");

            st.execute("CREATE TABLE schedule_task ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(100) NOT NULL,"
                    + "agent_type VARCHAR(50) NOT NULL,"
                    + "agent_config_id BIGINT,"
                    + "instruction TEXT NOT NULL,"
                    + "cron_expression VARCHAR(100),"
                    + "execute_time DATETIME,"
                    + "status VARCHAR(20) DEFAULT 'ENABLED',"
                    + "last_execute_time DATETIME,"
                    + "last_conversation_id BIGINT,"
                    + "reuse_conversation BOOLEAN DEFAULT FALSE,"
                    + "execute_count INT DEFAULT 0,"
                    + "max_execute_count INT DEFAULT 0,"
                    + "permission_level VARCHAR(20) DEFAULT 'workspace',"
                    + "max_iterations INT DEFAULT 100,"
                    + "user_id BIGINT NOT NULL,"
                    + "created_at DATETIME DEFAULT CURRENT_TIMESTAMP,"
                    + "updated_at DATETIME DEFAULT CURRENT_TIMESTAMP)");

            st.execute("CREATE TABLE mcp_server ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(100) NOT NULL,"
                    + "type VARCHAR(20),"
                    + "url VARCHAR(500),"
                    + "command VARCHAR(500),"
                    + "headers TEXT,"
                    + "tool_prefix VARCHAR(50),"
                    + "permission_level VARCHAR(20) DEFAULT 'SAFE',"
                    + "enabled INT DEFAULT 0,"
                    + "auto_register INT DEFAULT 0,"
                    + "created_at DATETIME DEFAULT CURRENT_TIMESTAMP,"
                    + "updated_at DATETIME DEFAULT CURRENT_TIMESTAMP)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        for (String path : XML_PATHS) {
            Path xml = Paths.get("src/main/resources/" + path);
            assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
            try (InputStream in = Files.newInputStream(xml)) {
                new XMLMapperBuilder(in, configuration, path, configuration.getSqlFragments()).parse();
            }
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    // ==================== 用户 ====================

    @Test
    @DisplayName("UserMapper：插入回填主键、按 ID/用户名查、分页、计数、模糊搜索、更新、删除")
    void userMapperStatements() {
        try (SqlSession session = factory.openSession(true)) {
            UserMapper mapper = session.getMapper(UserMapper.class);

            assertEquals(1, mapper.createTable(), "createTable 应返回 1");

            User user = new User();
            user.setUsername("alice");
            user.setPassword("pwd");
            user.setNickname("爱丽丝");
            user.setRole("admin");
            user.setStatus(1);
            user.setCreateTime(LocalDateTime.now());
            user.setUpdateTime(LocalDateTime.now());
            assertEquals(1, mapper.insert(user));
            assertNotNull(user.getId(), "insert 必须回填自增主键");

            assertTrue(mapper.selectById(user.getId()).isPresent(), "selectById 应命中");
            assertTrue(mapper.selectByUsername("alice").isPresent(), "selectByUsername 应命中");
            assertFalse(mapper.selectByUsername("bob").isPresent(), "不存在的用户名应返回空 Optional");

            assertEquals(1, mapper.selectAll(0, 10).size());
            assertEquals(1L, mapper.selectCount());

            assertEquals(1, mapper.searchByUsername("ali", 0, 10).size(), "模糊搜索应命中");
            assertEquals(0, mapper.searchByUsername("zzz", 0, 10).size());
            assertEquals(1L, mapper.countByUsername("ali"));
            assertEquals(1L, mapper.countByUsername(null), "username 为空时条件不生效，应统计全部");

            user.setNickname("新昵称");
            user.setUpdateTime(LocalDateTime.now());
            assertEquals(1, mapper.update(user));
            assertEquals("新昵称", mapper.selectById(user.getId()).orElseThrow().getNickname());

            assertEquals(1, mapper.delete(user.getId()));
            assertEquals(0L, mapper.selectCount());
        }
    }

    // ==================== 菜单 ====================

    @Test
    @DisplayName("MenuMapper：插入、按类型、按 ID 集合、父级去重、更新、删除")
    void menuMapperStatements() {
        try (SqlSession session = factory.openSession(true)) {
            MenuMapper mapper = session.getMapper(MenuMapper.class);

            Menu parent = menu("AI 助手", "/chat", "LINK", null, 1);
            assertEquals(1, mapper.insert(parent));
            assertNotNull(parent.getId());
            Menu child = menu("配置", "/config", "SETTING", parent.getId(), 2);
            assertEquals(1, mapper.insert(child));

            assertEquals(2, mapper.selectAll().size());
            assertEquals(1, mapper.selectByType("LINK").size());
            assertEquals(2, mapper.selectByIds(List.of(parent.getId(), child.getId())).size());
            assertEquals(1, mapper.selectParentIds().size(), "只有一个菜单有父级");
            assertEquals(parent.getId(), mapper.selectByIds(List.of(parent.getId())).get(0).getId());

            child.setName("系统配置");
            assertEquals(1, mapper.update(child));
            assertEquals("系统配置", mapper.selectById(child.getId()).getName());

            assertEquals(1, mapper.delete(child.getId()));
            assertEquals(1, mapper.selectAll().size());
        }
    }

    // ==================== 角色与关联 ====================

    @Test
    @DisplayName("RoleMapper 与 RoleMenuMapper：角色增删改查、菜单关联的建立与两种删除")
    void roleMapperStatements() {
        try (SqlSession session = factory.openSession(true)) {
            RoleMapper mapper = session.getMapper(RoleMapper.class);
            RoleMenuMapper roleMenu = session.getMapper(RoleMenuMapper.class);

            Role role = new Role();
            role.setName("管理员");
            role.setCode("admin");
            role.setDescription("全部权限");
            role.setStatus(1);
            assertEquals(1, mapper.insert(role));
            assertNotNull(role.getId());

            assertEquals(1, mapper.selectAll().size());
            assertEquals("管理员", mapper.selectByCode("admin").getName());
            assertEquals("admin", mapper.selectById(role.getId()).getCode());

            role.setDescription("改过的描述");
            assertEquals(1, mapper.update(role));
            assertEquals("改过的描述", mapper.selectById(role.getId()).getDescription());

            // 关联：建两条，按角色删、按菜单删
            assertEquals(1, roleMenu.insert(role.getId(), 10L));
            assertEquals(1, roleMenu.insert(role.getId(), 11L));
            assertEquals(2, roleMenu.selectMenuIdsByRoleId(role.getId()).size());

            assertEquals(1, roleMenu.deleteByMenuId(10L));
            assertEquals(1, roleMenu.selectMenuIdsByRoleId(role.getId()).size());
            assertEquals(1, roleMenu.deleteByRoleId(role.getId()));
            assertEquals(0, roleMenu.selectMenuIdsByRoleId(role.getId()).size());

            assertEquals(1, mapper.delete(role.getId()));
            assertEquals(0, mapper.selectAll().size());
        }
    }

    // ==================== 系统配置 ====================

    @Test
    @DisplayName("SysConfigMapper：upsert 先插后更、按 key 查、普通更新")
    void sysConfigMapperStatements() {
        try (SqlSession session = factory.openSession(true)) {
            SysConfigMapper mapper = session.getMapper(SysConfigMapper.class);

            // 第一次 upsert 走插入（MySQL 语义返回 1）
            assertEquals(1, mapper.upsert("deepseek_api_key", "k1"));
            SysConfig config = mapper.selectByKey("deepseek_api_key");
            assertNotNull(config, "upsert 后应能查到");
            assertEquals("k1", config.getConfigValue());

            // 第二次 upsert 走更新：MySQL 语义下 ON DUPLICATE KEY 命中更新时返回 2，
            // 不能断言等于 1。
            assertTrue(mapper.upsert("deepseek_api_key", "k2") >= 1);
            assertEquals("k2", mapper.selectByKey("deepseek_api_key").getConfigValue(),
                    "同 key 再 upsert 应更新而不是报唯一键冲突");

            assertEquals(1, mapper.updateValue("deepseek_api_key", "k3"));
            assertEquals("k3", mapper.selectByKey("deepseek_api_key").getConfigValue());

            assertNull(mapper.selectByKey("not-exist"), "不存在的 key 返回 null");
        }
    }

    // ==================== 定时任务 ====================

    @Test
    @DisplayName("ScheduleTaskMapper：插入默认值、到期判定三条件、三种更新、删除")
    void scheduleTaskMapperStatements() {
        try (SqlSession session = factory.openSession(true)) {
            ScheduleTaskMapper mapper = session.getMapper(ScheduleTaskMapper.class);

            // 到期任务：启用 + 时间已到 + 未超次数
            ScheduleTask due = task("到点任务", LocalDateTime.now().minusMinutes(1), 0);
            assertEquals(1, mapper.insert(due));
            assertNotNull(due.getId());

            // 未到点：不应出现在 due 列表
            ScheduleTask future = task("未来任务", LocalDateTime.now().plusDays(1), 0);
            assertEquals(1, mapper.insert(future));

            // 次数已满：不应出现在 due 列表
            // 注意 insert 语句的列清单不含 execute_count（它只能靠 updateExecuteInfo 递增），
            // 所以这里必须先插入、再把执行次数加到上限。
            ScheduleTask exhausted = task("次数用尽", LocalDateTime.now().minusMinutes(1), 1);
            assertEquals(1, mapper.insert(exhausted));
            assertEquals(1, mapper.updateExecuteInfo(exhausted.getId(), null));

            List<ScheduleTask> dueList = mapper.selectDueTasks();
            assertEquals(1, dueList.size(), "三个条件缺一不可：只有真正到点且未超次数的任务到期");
            assertEquals("到点任务", dueList.get(0).getName());

            assertEquals(3, mapper.selectAll().size());
            assertNotNull(mapper.selectById(due.getId()));

            assertEquals(1, mapper.updateStatus(due.getId(), "DISABLED"));
            assertEquals("DISABLED", mapper.selectById(due.getId()).getStatus());
            assertEquals(0, mapper.selectDueTasks().size(), "停用后不再到期");

            assertEquals(1, mapper.updateExecuteInfo(due.getId(), 88L));
            ScheduleTask executed = mapper.selectById(due.getId());
            assertEquals(1, executed.getExecuteCount(), "执行次数应 +1");
            assertEquals(88L, executed.getLastConversationId());
            assertNotNull(executed.getLastExecuteTime(), "上次执行时间应被写入");

            LocalDateTime newTime = LocalDateTime.now().plusHours(2);
            assertEquals(1, mapper.updateExecuteTime(due.getId(), newTime));
            assertNotNull(mapper.selectById(due.getId()).getExecuteTime());

            due.setName("改名任务");
            due.setStatus("ENABLED");
            assertEquals(1, mapper.update(due));
            assertEquals("改名任务", mapper.selectById(due.getId()).getName());

            assertEquals(3, mapper.delete(due.getId()) + mapper.delete(future.getId()) + mapper.delete(exhausted.getId()));
            assertEquals(0, mapper.selectAll().size());
        }
    }

    // ==================== MCP 服务器 ====================

    @Test
    @DisplayName("McpServerMapper：动态更新时必须保留未传字段（headers 是密钥，清空即静默丢失）")
    void mcpServerMapperStatements() {
        try (SqlSession session = factory.openSession(true)) {
            McpServerMapper mapper = session.getMapper(McpServerMapper.class);

            McpServerConfig config = new McpServerConfig();
            config.setName("GitHub");
            config.setType("http");
            config.setUrl("http://localhost:3001/mcp");
            config.setHeaders("{\"Authorization\":\"Bearer secret\"}");
            config.setToolPrefix("github_");
            config.setPermissionLevel("SAFE");
            config.setEnabled(1);
            config.setAutoRegister(1);
            config.setCreatedAt(LocalDateTime.now());
            config.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.insert(config));
            assertNotNull(config.getId());

            McpServerConfig loaded = mapper.selectById(config.getId());
            assertEquals("GitHub", loaded.getName());
            assertEquals("{\"Authorization\":\"Bearer secret\"}", loaded.getHeaders(), "headers 应原样读回");

            assertEquals(1, mapper.selectAll().size());
            assertEquals(1, mapper.selectAllEnabled().size());

            // 只改名字：其余字段传 null，必须保持原值
            McpServerConfig patch = new McpServerConfig();
            patch.setId(config.getId());
            patch.setName("GitHub 改名");
            patch.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.update(patch));

            McpServerConfig after = mapper.selectById(config.getId());
            assertEquals("GitHub 改名", after.getName());
            assertEquals("{\"Authorization\":\"Bearer secret\"}", after.getHeaders(),
                    "关键：未传 headers 时必须保留原密钥，全量覆盖会把它清空");
            assertEquals("http", after.getType(), "未传的 type 也应保持原值");
            assertEquals(1, after.getEnabled(), "未传的 enabled 也应保持原值");

            McpServerConfig disable = new McpServerConfig();
            disable.setId(config.getId());
            disable.setEnabled(0);
            disable.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.update(disable));
            assertEquals(0, mapper.selectAllEnabled().size(), "停用后不应出现在启用列表");

            assertEquals(1, mapper.delete(config.getId()));
            assertEquals(0, mapper.selectAll().size());
        }
    }

    // ==================== 构造辅助 ====================

    private Menu menu(String name, String path, String menuType, Long parentId, int sortOrder) {
        Menu menu = new Menu();
        menu.setName(name);
        menu.setPath(path);
        menu.setIcon("Icon");
        menu.setParentId(parentId);
        menu.setSortOrder(sortOrder);
        menu.setMenuType(menuType);
        menu.setVisible(1);
        menu.setStatus(1);
        return menu;
    }

    private ScheduleTask task(String name, LocalDateTime executeTime, int maxExecuteCount) {
        ScheduleTask task = new ScheduleTask();
        task.setName(name);
        task.setAgentType("default");
        task.setInstruction("执行任务");
        task.setExecuteTime(executeTime);
        task.setStatus("ENABLED");
        task.setMaxExecuteCount(maxExecuteCount);
        task.setUserId(1L);
        return task;
    }
}
