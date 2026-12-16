package com.example.agentdeepseek.cost.mapper;

import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 成本用量数据访问测试（批次 2 新增，对应 7.4 DoD 的「数据访问测试」层）。
 *
 * <p><b>为什么必须有这层测试</b>：SQL 从注解搬到 XML 时，编译器什么都检查不出来 ——
 * 语句 id 写错、参数名写错、XML 语法错误、漏配 {@code mapper-locations}，
 * 全部只在运行期以「找不到语句」或结果为空的形式暴露。这里用 H2 内存库真实执行一遍，
 * 把 15 条语句逐个跑通，作为迁移前后「语义等价」的机器证据。</p>
 *
 * <p>刻意不启动 Spring：本测试只验证「XML 与接口能正确绑定并执行」，
 * 不涉及业务逻辑与事务编排，用原生 MyBatis 启动更快、失败信息更直接。</p>
 */
class LlmTokenUsageMapperXmlTest {

    private static final String XML_PATH = "mapper/cost/LlmTokenUsageMapper.xml";
    private static final String XML_FILE = "src/main/resources/" + XML_PATH;

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        // 每个用例独立库，避免相互污染
        dataSource.setURL("jdbc:h2:mem:cost_usage_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE llm_token_usage ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "conversation_id BIGINT,"
                    + "turn_id VARCHAR(64),"
                    + "message_id BIGINT,"
                    + "iteration INT DEFAULT 0,"
                    + "provider VARCHAR(50),"
                    + "model VARCHAR(100),"
                    + "prompt_tokens INT DEFAULT 0,"
                    + "prompt_raw_tokens INT,"
                    + "prompt_base_raw INT,"
                    + "prompt_envelope_digest VARCHAR(64),"
                    + "completion_tokens INT DEFAULT 0,"
                    + "total_tokens INT DEFAULT 0,"
                    + "cache_hit_tokens INT DEFAULT 0,"
                    + "cache_miss_tokens INT DEFAULT 0,"
                    + "reasoning_tokens INT DEFAULT 0,"
                    + "cost_estimate DECIMAL(14,6) DEFAULT 0,"
                    + "pricing_period VARCHAR(10),"
                    + "pricing_version VARCHAR(32),"
                    + "unit_price_snapshot VARCHAR(200),"
                    + "created_at DATETIME NOT NULL)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        // 与 application.yml 保持一致：聚合 SQL 依赖下划线转驼峰
        configuration.setMapUnderscoreToCamelCase(true);

        Path xml = Paths.get(XML_FILE);
        assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
        try (InputStream in = Files.newInputStream(xml)) {
            // parse() 会按 namespace 自动把接口注册进 Configuration，无需再 addMapper
            new XMLMapperBuilder(in, configuration, XML_PATH, configuration.getSqlFragments()).parse();
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("XML 映射：15 条语句全部可执行（insert / 聚合 / 明细 / 删除）")
    void allStatementsWork() {
        LocalDateTime now = LocalDateTime.now();
        try (SqlSession session = factory.openSession(true)) {
            LlmTokenUsageMapper mapper = session.getMapper(LlmTokenUsageMapper.class);

            // ---- 写入 ----
            LlmTokenUsage first = usage(1L, "turn-a", "deepseek-v4-pro", 100, 50, 0.5, now);
            assertEquals(1, mapper.insert(first), "insert 应影响 1 行");
            assertNotNull(first.getId(), "insert 必须回填自增主键（useGeneratedKeys）");

            // 无 turn_id 的降级写入：任务/后台场景
            LlmTokenUsage second = usage(1L, null, "deepseek-v4-flash", 200, 100, 1.0, now.plusSeconds(1));
            assertEquals(1, mapper.insertWithoutTurn(second), "insertWithoutTurn 应影响 1 行");

            // ---- 明细与最新一条 ----
            var details = mapper.selectByConversationId(1L);
            assertEquals(2, details.size(), "会话明细应返回 2 条");
            assertEquals("turn-a", details.get(0).getTurnId(), "明细按 id 正序，第一条应带 turn_id");
            assertEquals(100, details.get(0).getPromptTokens(), "prompt_tokens 映射应正确");

            LlmTokenUsage latest = mapper.selectLatestUsage(1L);
            assertNotNull(latest, "selectLatestUsage 应有结果");
            assertEquals("deepseek-v4-flash", latest.getModel(), "最新一条按 id DESC 取");
            assertNull(latest.getTurnId(), "最新一条是降级写入的，turn_id 应为 null");

            var recent = mapper.selectRecentByConversationId(1L, 1);
            assertEquals(1, recent.size(), "selectRecentByConversationId 应按 limit 截断");

            // ---- 聚合 ----
            assertNotNull(mapper.summarizeByConversation(1L), "summarizeByConversation 应有结果");
            assertEquals(2, mapper.summarizeByModel(now.minusDays(1)).size(), "两个模型应各一组");
            assertEquals(1, mapper.summarizeTopConversations(now.minusDays(1), 10).size(), "只涉及一个会话");
            assertEquals(1, mapper.summarizeByTurn(1L).size(), "只有 1 条带 turn_id，按轮聚合应为 1 组");
            assertEquals(2, mapper.summarizeBreakdownByConversation(1L).size(), "按模型+时段拆分应为 2 组");
            assertEquals(2, mapper.summarizeBreakdownByRange(now.minusDays(1), now.plusDays(1)).size(),
                    "时间维度拆分应为 2 组");
            assertNotNull(mapper.summarizeByTimeRange(now.minusDays(1), now.plusDays(1)),
                    "summarizeByTimeRange 应有结果");
            assertEquals(1, mapper.selectDistinctProviders(now.minusDays(1), now.plusDays(1)).size(),
                    "两条记录的 provider 相同，去重后应为 1 条");

            // ---- 删除 ----
            assertEquals(2, mapper.deleteByConversationId(1L), "按会话删除应清掉 2 条");
            assertEquals(0, mapper.selectByConversationId(1L).size(), "删除后明细应为空");
            assertEquals(0, mapper.deleteBefore(now.plusDays(1)), "已清空，deleteBefore 影响 0 行");
        }
    }

    private LlmTokenUsage usage(Long conversationId, String turnId, String model,
                               int promptTokens, int completionTokens, double cost, LocalDateTime createdAt) {
        LlmTokenUsage usage = new LlmTokenUsage();
        usage.setConversationId(conversationId);
        usage.setTurnId(turnId);
        usage.setMessageId(null);
        usage.setIteration(0);
        usage.setProvider("deepseek");
        usage.setModel(model);
        usage.setPromptTokens(promptTokens);
        usage.setCompletionTokens(completionTokens);
        usage.setTotalTokens(promptTokens + completionTokens);
        usage.setCacheHitTokens(0);
        usage.setCacheMissTokens(promptTokens);
        usage.setReasoningTokens(0);
        usage.setCostEstimate(cost);
        usage.setPricingPeriod(null);
        usage.setPricingVersion(null);
        usage.setUnitPriceSnapshot(null);
        usage.setCreatedAt(createdAt);
        return usage;
    }
}