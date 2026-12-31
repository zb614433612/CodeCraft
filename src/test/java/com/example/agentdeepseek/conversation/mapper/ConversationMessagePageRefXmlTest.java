package com.example.agentdeepseek.conversation.mapper;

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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * conversation_message 窄查询测试：{@code selectTextsContainingFromId}（删轮次收集页面编号用）。
 *
 * <p>重点：只返回命中文本（SQL 侧 LIKE 过滤，不拉整轮长文本）、按会话与起点过滤、
 * content 与 tool_calls 两列都算。</p>
 */
class ConversationMessagePageRefXmlTest {

    private static final String XML = "src/main/resources/mapper/conversation/ConversationMessageMapper.xml";

    private JdbcDataSource dataSource;
    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:conv_msg_page_ref_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE conversation_message ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "conversation_id BIGINT NOT NULL,"
                    + "content LONGTEXT,"
                    + "tool_calls LONGTEXT)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        Path xml = Paths.get(XML);
        assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, XML, configuration.getSqlFragments()).parse();
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("只返回命中文本：按会话、按起点过滤，content 与 tool_calls 都算")
    void selectsOnlyMatchedTexts() throws Exception {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO conversation_message (conversation_id, content, tool_calls) "
                    + "VALUES (1, 'hello ![图](cc-page:123)', NULL)");
            st.execute("INSERT INTO conversation_message (conversation_id, content, tool_calls) "
                    + "VALUES (1, '普通文本，没有标记', NULL)");
            st.execute("INSERT INTO conversation_message (conversation_id, content, tool_calls) "
                    + "VALUES (1, NULL, '{\"name\":\"render_page\"} ![图](cc-page:456)')");
            st.execute("INSERT INTO conversation_message (conversation_id, content, tool_calls) "
                    + "VALUES (2, 'cc-page:789', NULL)");
        }

        try (SqlSession session = factory.openSession(true)) {
            ConversationMessageMapper mapper = session.getMapper(ConversationMessageMapper.class);

            List<String> all = mapper.selectTextsContainingFromId(1L, 1L, "cc-page:");
            assertEquals(2, all.size(), "只返回命中行（普通文本、其它会话都不该返回）");
            assertTrue(all.stream().anyMatch(t -> t.contains("cc-page:123")));
            assertTrue(all.stream().anyMatch(t -> t.contains("cc-page:456")), "tool_calls 列也要算命中");

            // 起点过滤：id >= 3 时只剩第 3 条（tool_calls 那条）
            List<String> fromId3 = mapper.selectTextsContainingFromId(1L, 3L, "cc-page:");
            assertEquals(1, fromId3.size());
            assertTrue(fromId3.get(0).contains("cc-page:456"));

            // 无命中标记 → 空结果，不报错
            assertTrue(mapper.selectTextsContainingFromId(1L, 1L, "not-exist-marker").isEmpty());
        }
    }
}
