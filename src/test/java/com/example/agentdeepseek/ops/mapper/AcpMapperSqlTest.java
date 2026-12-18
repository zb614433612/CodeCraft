package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.acp.mapper.AcpSessionRecordMapper;
import com.example.agentdeepseek.ops.acp.model.entity.AcpSessionRecord;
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
 * ACP 会话记录的真实 SQL 测试（H2 内存库 + 真跑 XML 语句）—— 第 2 轮补齐。
 *
 * <p>为什么必须有：AGENTS §10「有表的域必配真实 SQL 测试」。SQL 外置到 XML 后，语句拼错 /
 * 参数名不匹配 / COALESCE 漏写，编译器一个都查不出来 —— 只会在线上表现为「记录永远停在 RUNNING」。</p>
 *
 * <p>重点盯一条：{@code updateResult} 同时被「只更计数」与「只落终态」两条路径使用，
 * 所有字段必须靠 {@code COALESCE} 兜 null，否则会把别的列刷成 NULL。</p>
 */
class AcpMapperSqlTest {

    private static final String XML_PATH = "mapper/ops/AcpSessionRecordMapper.xml";

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:acp_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            // 表结构照 schema.sql 的「2026-12-17：ACP 双向接入（一期）」节
            st.execute("CREATE TABLE acp_session_record ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "session_key VARCHAR(64) NOT NULL,"
                    + "client_name VARCHAR(100),"
                    + "client_version VARCHAR(50),"
                    + "protocol_version VARCHAR(20),"
                    + "work_dir VARCHAR(500),"
                    + "message_count INT DEFAULT 0,"
                    + "tool_call_count INT DEFAULT 0,"
                    + "result_status VARCHAR(20) DEFAULT 'RUNNING',"
                    + "result_reason VARCHAR(500),"
                    + "conversation_id BIGINT,"
                    + "started_at DATETIME NOT NULL,"
                    + "ended_at DATETIME)");
            st.execute("CREATE UNIQUE INDEX uk_acp_session_key ON acp_session_record (session_key)");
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

    private static AcpSessionRecord record(String key, int minutesAgo, String status) {
        AcpSessionRecord r = new AcpSessionRecord();
        r.setSessionKey(key);
        r.setClientName("mock-client");
        r.setClientVersion("1.0");
        r.setProtocolVersion("1");
        r.setWorkDir("D:/work");
        r.setMessageCount(0);
        r.setToolCallCount(0);
        r.setResultStatus(status);
        r.setStartedAt(LocalDateTime.now().minusMinutes(minutesAgo));
        return r;
    }

    @Test
    @DisplayName("insert / selectRecent / countByStatus：插入回填主键、按时间倒序、按状态计数")
    void insertAndQuery() {
        try (SqlSession session = factory.openSession(true)) {
            AcpSessionRecordMapper mapper = session.getMapper(AcpSessionRecordMapper.class);

            AcpSessionRecord a = record("s-a", 30, "RUNNING");
            AcpSessionRecord b = record("s-b", 10, "COMPLETED");
            assertEquals(1, mapper.insert(a));
            assertNotNull(a.getId(), "insert 必须回填自增主键");
            assertEquals(1, mapper.insert(b));

            List<AcpSessionRecord> recent = mapper.selectRecent(10);
            assertEquals(2, recent.size());
            assertEquals("s-b", recent.get(0).getSessionKey(), "按 started_at 倒序：更新的在前");

            assertEquals(1, mapper.countByStatus("RUNNING"));
            assertEquals(1, mapper.countByStatus("COMPLETED"));
            assertEquals(2, mapper.countAll());
            assertEquals(1, mapper.selectByStatus("RUNNING").size());
        }
    }

    @Test
    @DisplayName("updateResult：只更计数时不得把 result_status 刷成 NULL；只落终态时不得把计数刷成 NULL")
    void updateResultIsNullSafe() {
        try (SqlSession session = factory.openSession(true)) {
            AcpSessionRecordMapper mapper = session.getMapper(AcpSessionRecordMapper.class);
            mapper.insert(record("s-c", 5, "RUNNING"));

            // 只更计数
            AcpSessionRecord counts = new AcpSessionRecord();
            counts.setSessionKey("s-c");
            counts.setMessageCount(4);
            counts.setToolCallCount(2);
            assertEquals(1, mapper.updateResult(counts));

            AcpSessionRecord afterCounts = mapper.selectByStatus("RUNNING").get(0);
            assertEquals("RUNNING", afterCounts.getResultStatus(), "只更计数不得动 result_status");
            assertEquals(4, afterCounts.getMessageCount());
            assertEquals(2, afterCounts.getToolCallCount());
            assertNull(afterCounts.getEndedAt(), "未落终态时 ended_at 仍为 null");

            // 只落终态
            AcpSessionRecord end = new AcpSessionRecord();
            end.setSessionKey("s-c");
            end.setResultStatus("COMPLETED");
            end.setResultReason("正常结束");
            end.setEndedAt(LocalDateTime.now());
            assertEquals(1, mapper.updateResult(end));

            AcpSessionRecord afterEnd = mapper.selectRecent(1).get(0);
            assertEquals("COMPLETED", afterEnd.getResultStatus());
            assertEquals("正常结束", afterEnd.getResultReason());
            assertEquals(4, afterEnd.getMessageCount(), "只落终态不得把计数刷成 NULL");
            assertNotNull(afterEnd.getEndedAt());
            assertEquals(0, mapper.countByStatus("RUNNING"), "终态后不再计入活跃");
        }
    }

    @Test
    @DisplayName("deleteOlderThan / deleteBeyondKeep / deleteAll：保留期裁剪与清空")
    void retentionTrimAndClear() {
        try (SqlSession session = factory.openSession(true)) {
            AcpSessionRecordMapper mapper = session.getMapper(AcpSessionRecordMapper.class);
            mapper.insert(record("s-1", 90, "COMPLETED"));
            mapper.insert(record("s-2", 60, "COMPLETED"));
            mapper.insert(record("s-3", 30, "COMPLETED"));
            mapper.insert(record("s-4", 5, "RUNNING"));

            assertEquals(1, mapper.deleteOlderThan(LocalDateTime.now().minusMinutes(70)),
                    "只删掉 90 分钟前那一条");
            assertEquals(3, mapper.countAll());

            assertEquals(1, mapper.deleteBeyondKeep(2), "只保留最新 2 条");
            assertEquals(2, mapper.countAll());
            assertEquals("s-4", mapper.selectRecent(2).get(0).getSessionKey());

            assertEquals(2, mapper.deleteAll());
            assertEquals(0, mapper.countAll());
        }
    }
}
