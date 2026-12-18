package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.acp.mapper.AcpAgentConfigMapper;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部 ACP Agent 配置的真实 SQL 测试（2026-12-17 二期补测，H2 内存库 + 真跑 XML）。
 *
 * <p>重点盯一条：{@code update} 是**动态 &lt;set&gt;** —— 传 null 的字段必须<b>保持原值</b>
 * （env 列含密钥，全量覆盖会静默清空它，与 mcp_server.headers 同一套口径）。</p>
 */
class AcpAgentConfigMapperSqlTest {

    private static final String XML_PATH = "mapper/ops/AcpAgentConfigMapper.xml";

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:acpagent_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            // 表结构照 schema.sql 的「ACP 双向接入（二期：方向 B）」节
            st.execute("CREATE TABLE acp_agent_config ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(100) NOT NULL,"
                    + "description TEXT,"
                    + "command VARCHAR(500) NOT NULL,"
                    + "args TEXT,"
                    + "env TEXT,"
                    + "work_dir VARCHAR(500) NOT NULL,"
                    + "permission_level VARCHAR(20) DEFAULT 'MANUAL',"
                    + "connect_timeout_sec INT DEFAULT 30,"
                    + "task_timeout_sec INT DEFAULT 600,"
                    + "enabled BOOLEAN DEFAULT 0,"
                    + "auto_connect BOOLEAN DEFAULT 1,"
                    + "last_status VARCHAR(20) DEFAULT 'DISABLED',"
                    + "last_child_pid BIGINT DEFAULT NULL,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
            st.execute("CREATE UNIQUE INDEX uk_acp_agent_name ON acp_agent_config (name)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);
        Path xml = Paths.get("src/main/resources/" + XML_PATH);
        assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, XML_PATH, configuration.getSqlFragments()).parse();
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    private static AcpAgentConfig cfg(String name, int enabled) {
        AcpAgentConfig c = new AcpAgentConfig();
        c.setName(name);
        c.setDescription("说明");
        c.setCommand("node");
        c.setArgs("[\"--mode=normal\"]");
        c.setEnv("[{\"key\":\"API_KEY\",\"value\":\"secret-value\",\"secret\":true}]");
        c.setWorkDir("D:/work");
        c.setPermissionLevel("MANUAL");
        c.setConnectTimeoutSec(30);
        c.setTaskTimeoutSec(600);
        c.setEnabled(enabled == 1);
        c.setAutoConnect(true);
        c.setLastStatus(enabled == 1 ? "IDLE" : "DISABLED");
        c.setCreatedAt(LocalDateTime.now());
        c.setUpdatedAt(LocalDateTime.now());
        return c;
    }

    @Test
    @DisplayName("insert / selectById / selectAll / selectByName / selectEnabled / delete")
    void insertAndQuery() {
        try (SqlSession session = factory.openSession(true)) {
            AcpAgentConfigMapper mapper = session.getMapper(AcpAgentConfigMapper.class);

            AcpAgentConfig a = cfg("外部助手A", 1);
            AcpAgentConfig b = cfg("外部助手B", 0);
            assertEquals(1, mapper.insert(a));
            assertNotNull(a.getId(), "insert 必须回填自增主键");
            assertEquals(1, mapper.insert(b));

            AcpAgentConfig loaded = mapper.selectById(a.getId());
            assertEquals("外部助手A", loaded.getName());
            assertEquals("D:/work", loaded.getWorkDir());
            assertEquals(30, loaded.getConnectTimeoutSec());
            assertEquals("IDLE", loaded.getLastStatus());

            assertEquals(2, mapper.selectAll().size());
            assertEquals(1, mapper.selectEnabled().size(), "只返回 enabled=1 的");
            assertNotNull(mapper.selectByName("外部助手B"));
            assertNull(mapper.selectByName("不存在"));

            assertEquals(1, mapper.delete(b.getId()));
            assertEquals(1, mapper.selectAll().size());
        }
    }

    @Test
    @DisplayName("update 是动态 set：null 字段保持原值（env / args / 命令 不会被清空）")
    void updateKeepsNullFields() {
        try (SqlSession session = factory.openSession(true)) {
            AcpAgentConfigMapper mapper = session.getMapper(AcpAgentConfigMapper.class);
            AcpAgentConfig a = cfg("外部助手A", 1);
            mapper.insert(a);

            // 只改名字：其余字段全 null
            AcpAgentConfig patch = new AcpAgentConfig();
            patch.setId(a.getId());
            patch.setName("外部助手A-改名");
            patch.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.update(patch));

            AcpAgentConfig after = mapper.selectById(a.getId());
            assertEquals("外部助手A-改名", after.getName());
            assertEquals("node", after.getCommand(), "未传 command 必须保持原值");
            assertEquals("[\"--mode=normal\"]", after.getArgs(), "未传 args 必须保持原值");
            assertEquals("[{\"key\":\"API_KEY\",\"value\":\"secret-value\",\"secret\":true}]",
                    after.getEnv(), "关键：未传 env 必须保住原密钥（全量覆盖会静默清空它）");
            assertEquals("D:/work", after.getWorkDir());
            assertEquals(30, after.getConnectTimeoutSec());

            // 显式传 env = 新 JSON 时才覆盖
            AcpAgentConfig envPatch = new AcpAgentConfig();
            envPatch.setId(a.getId());
            envPatch.setEnv("[{\"key\":\"API_KEY\",\"value\":\"new-secret\",\"secret\":true}]");
            envPatch.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.update(envPatch));
            assertTrue(mapper.selectById(a.getId()).getEnv().contains("new-secret"));
        }
    }

    @Test
    @DisplayName("updateEnabled / updateRuntime：启停与运行态（PID 用 COALESCE 保留原值）")
    void runtimeAndEnabledUpdates() {
        try (SqlSession session = factory.openSession(true)) {
            AcpAgentConfigMapper mapper = session.getMapper(AcpAgentConfigMapper.class);
            AcpAgentConfig a = cfg("外部助手C", 0);
            mapper.insert(a);

            assertEquals(1, mapper.updateEnabled(a.getId(), true, "IDLE"));
            AcpAgentConfig afterEnable = mapper.selectById(a.getId());
            assertTrue(afterEnable.getEnabled(), "启用后 enabled 应为 true");
            assertEquals("IDLE", afterEnable.getLastStatus());
            assertEquals(1, mapper.selectEnabled().size());

            assertEquals(1, mapper.updateRuntime(a.getId(), "CONNECTED", 4321L));
            AcpAgentConfig afterRuntime = mapper.selectById(a.getId());
            assertEquals("CONNECTED", afterRuntime.getLastStatus());
            assertEquals(4321L, afterRuntime.getLastChildPid());

            // 传 null PID 时不覆盖（只改状态）
            assertEquals(1, mapper.updateRuntime(a.getId(), "FAILED", null));
            AcpAgentConfig afterFail = mapper.selectById(a.getId());
            assertEquals("FAILED", afterFail.getLastStatus());
            assertEquals(4321L, afterFail.getLastChildPid(), "null PID 不得把已记录的 PID 清空");

            assertEquals(1, mapper.updateEnabled(a.getId(), false, "DISABLED"));
            assertEquals(0, mapper.selectEnabled().size());
        }
    }

    @Test
    @DisplayName("名称唯一索引：重名插入失败（服务层另有 selectByName 预检，给出 409 语义的报错）")
    void duplicateNameIsRejectedByDb() {
        try (SqlSession session = factory.openSession(true)) {
            AcpAgentConfigMapper mapper = session.getMapper(AcpAgentConfigMapper.class);
            mapper.insert(cfg("重名", 0));
            boolean failed = false;
            try {
                mapper.insert(cfg("重名", 0));
            } catch (Exception e) {
                failed = true;
            }
            assertTrue(failed, "唯一索引 uk_acp_agent_name 应拦住重名");
            List<AcpAgentConfig> all = mapper.selectAll();
            assertEquals(1, all.size());
        }
    }
}
