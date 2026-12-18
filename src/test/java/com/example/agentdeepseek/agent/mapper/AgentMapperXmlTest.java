package com.example.agentdeepseek.agent.mapper;

import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.model.entity.AgentInvokeLog;
import com.example.agentdeepseek.agent.model.entity.SubAgentLog;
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
 * 智能体域数据访问测试（批次 10b 新增，对应 7.4 的「数据访问测试」层）。
 *
 * <p><b>为什么必须有这层测试</b>：24 条 SQL 从注解搬到 XML 时，编译器什么都检查不出来 ——
 * 语句 id 写错、参数名写错、resultMap 名对不上、动态标签写错，全部只在运行期以
 * 「Invalid bound statement」或字段为 null 的形式暴露。这里用 H2 内存库逐个真实执行。</p>
 *
 * <p>三个 Mapper 共用一个库（都是 agent 域），但 XML 分别 parse 三次 —— 与 Spring 启动时
 * {@code mapper-locations} 逐文件加载的路径一致。</p>
 *
 * <p>刻意不启动 Spring：只验证「XML 与接口能正确绑定并执行」，不涉及事务编排。</p>
 */
class AgentMapperXmlTest {

    private static final String XML_DIR = "src/main/resources/mapper/agent/";

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        // 每个用例独立库，避免相互污染
        dataSource.setURL("jdbc:h2:mem:agent_mapper_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE agent_config ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(100), description VARCHAR(500), avatar VARCHAR(255),"
                    + "system_prompt CLOB, tool_names CLOB, model_name VARCHAR(100),"
                    + "thinking_mode VARCHAR(20), execution_mode VARCHAR(20), temperature DOUBLE,"
                    + "work_dir VARCHAR(500), sort_order INT, enabled INT, is_default INT, is_builtin INT,"
                    + "provider_id BIGINT, provider_code VARCHAR(50), character_profile CLOB,"
                    + "user_id BIGINT, created_at DATETIME, updated_at DATETIME)");

            st.execute("CREATE TABLE agent_invoke_log ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "call_id VARCHAR(64), caller_conversation_id BIGINT, caller_turn_id VARCHAR(64),"
                    // 2026-12-17 二期：agent_invoke_log 增 target_kind / target_acp_config_id（外部 ACP 委托复用本表）
                    + "caller_agent_config_id BIGINT, target_agent_config_id BIGINT,"
                    + "target_kind VARCHAR(20) DEFAULT 'AGENT', target_acp_config_id BIGINT,"
                    + "target_agent_name VARCHAR(100),"
                    + "target_session_id BIGINT, baseline_message_id BIGINT, mode VARCHAR(20),"
                    + "status VARCHAR(20), error_message VARCHAR(1000), elapsed_sec INT,"
                    + "created_at DATETIME, updated_at DATETIME)");

            st.execute("CREATE TABLE sub_agent_log ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "agent_id VARCHAR(64), parent_conversation_id BIGINT, parent_turn_id VARCHAR(64),"
                    + "name VARCHAR(100), status VARCHAR(20), instructions CLOB, context_mode VARCHAR(20),"
                    + "tools CLOB, skills CLOB, summary CLOB, full_messages CLOB, file_changes CLOB,"
                    + "compile_result CLOB, iterations_used INT, max_iterations INT, error_message VARCHAR(1000),"
                    + "created_at DATETIME, completed_at DATETIME, updated_at DATETIME)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        // 与 application.yml 保持一致
        configuration.setMapUnderscoreToCamelCase(true);

        for (String name : List.of("AgentConfigMapper.xml", "AgentInvokeLogMapper.xml", "SubAgentLogMapper.xml")) {
            Path xml = Paths.get(XML_DIR + name);
            assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
            try (InputStream in = Files.newInputStream(xml)) {
                // parse() 按 namespace 自动把接口注册进 Configuration
                new XMLMapperBuilder(in, configuration, "mapper/agent/" + name,
                        configuration.getSqlFragments()).parse();
            }
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("AgentConfigMapper：8 条语句全部可执行（insert / 5 查询 / update / delete）")
    void agentConfigStatementsWork() {
        LocalDateTime now = LocalDateTime.now();
        try (SqlSession session = factory.openSession(true)) {
            AgentConfigMapper mapper = session.getMapper(AgentConfigMapper.class);

            // ---- 系统内置（user_id IS NULL）----
            AgentConfig builtin = config("系统助手", null, 1, 0, 1, 10, now);
            assertEquals(1, mapper.insert(builtin), "insert 应影响 1 行");
            assertNotNull(builtin.getId(), "insert 必须回填自增主键（useGeneratedKeys）");

            // ---- 用户自己的 ----
            AgentConfig mine = config("我的助手", 7L, 1, 1, 0, 20, now.plusSeconds(1));
            mapper.insert(mine);

            // ---- 禁用的（不应出现在启用类查询里）----
            AgentConfig disabled = config("停用助手", 7L, 0, 0, 0, 30, now.plusSeconds(2));
            mapper.insert(disabled);

            // ---- 按主键 ----
            assertTrue(mapper.selectById(builtin.getId()).isPresent(), "selectById 应查到刚插入的记录");
            assertEquals("系统助手", mapper.selectById(builtin.getId()).orElseThrow().getName(),
                    "resultMap 的 name 映射应正确");

            // ---- 用户可见 = 自己的 + 系统内置；只取启用中的 ----
            List<AgentConfig> visible = mapper.selectByUser(7L);
            assertEquals(2, visible.size(), "应看到 1 条系统内置 + 1 条自己的，停用的不算");
            assertEquals("系统助手", visible.get(0).getName(), "排序：is_builtin DESC 优先");

            // userId 传 null 时不过滤用户
            assertEquals(2, mapper.selectByUser(null).size(), "userId 为 null 时只按 enabled=1 过滤");

            // ---- 系统级 ----
            List<AgentConfig> system = mapper.selectAllSystem();
            assertEquals(1, system.size(), "只有 1 条 user_id IS NULL 且启用的");

            // ---- 全部启用 ----
            assertEquals(2, mapper.selectAllEnabled().size(), "全部启用中的应有 2 条（不含停用）");

            // ---- 默认配置：自己的优先 ----
            assertTrue(mapper.selectDefaultByUser(7L).isPresent(), "应能查到默认配置");
            assertEquals("我的助手", mapper.selectDefaultByUser(7L).orElseThrow().getName(),
                    "自己标记为默认的应优先于系统内置");

            // ---- 更新 ----
            AgentConfig toUpdate = mapper.selectById(mine.getId()).orElseThrow();
            toUpdate.setName("改名后的助手");
            toUpdate.setUpdatedAt(now.plusMinutes(1));
            assertEquals(1, mapper.update(toUpdate), "update 应影响 1 行");
            assertEquals("改名后的助手", mapper.selectById(mine.getId()).orElseThrow().getName(),
                    "更新后的名称应能读回");

            // ---- 删除 ----
            assertEquals(1, mapper.delete(disabled.getId()), "delete 应影响 1 行");
            assertFalse(mapper.selectById(disabled.getId()).isPresent(), "删除后应查不到");
        }
    }

    @Test
    @DisplayName("AgentInvokeLogMapper：6 条语句全部可执行（含动态轮次过滤与两种删除）")
    void agentInvokeLogStatementsWork() {
        LocalDateTime now = LocalDateTime.now();
        try (SqlSession session = factory.openSession(true)) {
            AgentInvokeLogMapper mapper = session.getMapper(AgentInvokeLogMapper.class);

            AgentInvokeLog first = invokeLog("call-1", "turn-a", "running", now);
            assertEquals(1, mapper.insert(first), "insert 应影响 1 行");
            assertNotNull(first.getId(), "insert 必须回填自增主键");

            AgentInvokeLog second = invokeLog("call-2", "turn-b", "success", now.plusSeconds(1));
            mapper.insert(second);

            // ---- 按 callId ----
            assertTrue(mapper.selectByCallId("call-1").isPresent(), "selectByCallId 应查到记录");
            assertEquals("turn-a", mapper.selectByCallId("call-1").orElseThrow().getCallerTurnId(),
                    "resultMap 的 callerTurnId 映射应正确");
            assertFalse(mapper.selectByCallId("not-exist").isPresent(), "不存在的 callId 应返回空");

            // ---- 动态 SQL：带 turnId ----
            assertEquals(1, mapper.selectByConversation(1L, "turn-a").size(), "按轮次过滤应命中 1 条");
            // ---- 动态 SQL：不带 turnId（查全部）----
            assertEquals(2, mapper.selectByConversation(1L, null).size(), "turnId 为 null 时应返回该会话全部");
            assertEquals(2, mapper.selectByConversation(1L, "").size(), "turnId 为空串时同样不过滤");
            assertEquals(0, mapper.selectByConversation(999L, null).size(), "不存在的会话应返回空");

            // ---- 按 callId 回填终态 ----
            AgentInvokeLog done = mapper.selectByCallId("call-1").orElseThrow();
            done.setStatus("success");
            done.setElapsedSec(42);
            done.setUpdatedAt(now.plusMinutes(1));
            assertEquals(1, mapper.updateByCallId(done), "updateByCallId 应影响 1 行");
            assertEquals("success", mapper.selectByCallId("call-1").orElseThrow().getStatus(),
                    "终态应能读回");
            assertEquals(42, mapper.selectByCallId("call-1").orElseThrow().getElapsedSec(),
                    "elapsedSec 应能读回");

            // ---- 按轮次删除 ----
            assertEquals(1, mapper.deleteByCallerTurnId("turn-b"), "按轮次删除应命中 1 条");
            assertEquals(1, mapper.selectByConversation(1L, null).size(), "删除后只剩 1 条");

            // ---- 会话级联删除 ----
            assertEquals(1, mapper.deleteByCallerConversationId(1L), "按会话删除应清掉剩余 1 条");
            assertEquals(0, mapper.selectByConversation(1L, null).size(), "级联删除后应为空");
        }
    }

    @Test
    @DisplayName("SubAgentLogMapper：10 条语句全部可执行（含轻量版不查 full_messages）")
    void subAgentLogStatementsWork() {
        LocalDateTime now = LocalDateTime.now();
        try (SqlSession session = factory.openSession(true)) {
            SubAgentLogMapper mapper = session.getMapper(SubAgentLogMapper.class);

            SubAgentLog log = subAgentLog("agent-1", 1L, "turn-a", "completed", now);
            assertEquals(1, mapper.insert(log), "insert 应影响 1 行");
            assertNotNull(log.getId(), "insert 必须回填自增主键");

            // ---- 完整版 ----
            assertTrue(mapper.selectById(log.getId()).isPresent(), "selectById 应查到记录");
            SubAgentLog full = mapper.selectByAgentId("agent-1").orElseThrow();
            assertEquals("{\"messages\":[]}", full.getFullMessages(), "完整版应返回 full_messages");
            assertEquals("completed", full.getStatus(), "resultMap 的 status 映射应正确");

            // ---- 轻量版：full_messages 必须为 null（这是两套列清单的意义）----
            SubAgentLog meta = mapper.selectMetaByAgentId("agent-1").orElseThrow();
            assertNull(meta.getFullMessages(), "轻量版不应查 full_messages");
            assertEquals("completed", meta.getStatus(), "轻量版其余字段照常返回");

            // ---- 按会话 ----
            SubAgentLog another = subAgentLog("agent-2", 1L, "turn-b", "running", now.plusSeconds(1));
            mapper.insert(another);
            assertEquals(2, mapper.selectByConversationId(1L).size(), "完整版列表应有 2 条");
            assertEquals(2, mapper.selectMetaByConversationId(1L).size(), "轻量版列表应有 2 条");
            assertNull(mapper.selectMetaByConversationId(1L).get(0).getFullMessages(),
                    "轻量版列表同样不查 full_messages");

            // ---- 更新终态 ----
            SubAgentLog toUpdate = mapper.selectById(another.getId()).orElseThrow();
            toUpdate.setStatus("completed");
            toUpdate.setSummary("做完了");
            toUpdate.setIterationsUsed(5);
            toUpdate.setCompletedAt(now.plusMinutes(1));
            toUpdate.setUpdatedAt(now.plusMinutes(1));
            assertEquals(1, mapper.update(toUpdate), "update 应影响 1 行");
            assertEquals("做完了", mapper.selectById(another.getId()).orElseThrow().getSummary(),
                    "summary 应能读回");
            assertEquals(5, mapper.selectById(another.getId()).orElseThrow().getIterationsUsed(),
                    "iterationsUsed 应能读回");

            // ---- 按轮次删除 ----
            assertEquals(1, mapper.deleteByParentTurnId("turn-b"), "按轮次删除应命中 1 条");

            // ---- 按主键删除 ----
            assertEquals(1, mapper.deleteById(log.getId()), "按主键删除应命中 1 条");

            // ---- 会话级联删除（此时已空）----
            assertEquals(0, mapper.deleteByConversationId(1L), "已清空，级联删除影响 0 行");
        }
    }

    // ==================== 构造辅助 ====================

    private AgentConfig config(String name, Long userId, int enabled, int isDefault, int isBuiltin,
                               int sortOrder, LocalDateTime at) {
        AgentConfig c = new AgentConfig();
        c.setName(name);
        c.setDescription(name + " 的描述");
        c.setAvatar("🤖");
        c.setSystemPrompt("你是" + name);
        c.setToolNames("[]");
        c.setModelName("deepseek-v4-pro");
        c.setThinkingMode("auto");
        c.setExecutionMode("auto");
        c.setTemperature(0.7);
        c.setWorkDir(null);
        c.setSortOrder(sortOrder);
        c.setEnabled(enabled);
        c.setIsDefault(isDefault);
        c.setIsBuiltin(isBuiltin);
        c.setProviderId(1L);
        c.setProviderCode("deepseek");
        c.setCharacterProfile(null);
        c.setUserId(userId);
        c.setCreatedAt(at);
        c.setUpdatedAt(at);
        return c;
    }

    private AgentInvokeLog invokeLog(String callId, String turnId, String status, LocalDateTime at) {
        AgentInvokeLog l = new AgentInvokeLog();
        l.setCallId(callId);
        l.setCallerConversationId(1L);
        l.setCallerTurnId(turnId);
        l.setCallerAgentConfigId(10L);
        l.setTargetAgentConfigId(20L);
        l.setTargetAgentName("后端工程师");
        l.setTargetSessionId(100L);
        l.setBaselineMessageId(500L);
        l.setMode("create_session");
        l.setStatus(status);
        l.setErrorMessage(null);
        l.setElapsedSec(0);
        l.setCreatedAt(at);
        l.setUpdatedAt(at);
        return l;
    }

    private SubAgentLog subAgentLog(String agentId, Long conversationId, String turnId,
                                    String status, LocalDateTime at) {
        SubAgentLog s = new SubAgentLog();
        s.setAgentId(agentId);
        s.setParentConversationId(conversationId);
        s.setParentTurnId(turnId);
        s.setName("子任务-" + agentId);
        s.setStatus(status);
        s.setInstructions("探索项目结构");
        s.setContextMode("inherit_summary");
        s.setTools("[\"file_explorer\"]");
        s.setSkills(null);
        s.setSummary(null);
        s.setFullMessages("{\"messages\":[]}");
        s.setFileChanges(null);
        s.setCompileResult(null);
        s.setIterationsUsed(0);
        s.setMaxIterations(30);
        s.setErrorMessage(null);
        s.setCreatedAt(at);
        s.setCompletedAt(null);
        s.setUpdatedAt(at);
        return s;
    }
}