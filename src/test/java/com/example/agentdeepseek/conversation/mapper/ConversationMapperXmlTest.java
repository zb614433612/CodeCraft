package com.example.agentdeepseek.conversation.mapper;

import com.example.agentdeepseek.conversation.model.entity.CompactionRecord;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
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
 * 会话域三个 Mapper 的数据访问测试（批次 8a 新增）。
 *
 * <p>38 条语句搬进 XML 后编译器查不出问题，这里用 H2 压四条最容易静默出错的语义：</p>
 * <ul>
 *   <li><b>会话列表按 updated_at 排序</b>：它是「最近活跃时间」，排错会让侧栏最新会话沉底；</li>
 *   <li><b>role 枚举读写</b>：typeHandler 漏写会按序号落库，读回来全是错的角色；</li>
 *   <li><b>水位线增量拉取</b>：过滤条件写歪会让长会话重新整表加载（实测单会话 3 万条 / 4400 万字符）；</li>
 *   <li><b>按轮分页的页起点</b>：漏排除 inject_summary 会让每页少一轮真实问答。</li>
 * </ul>
 */
class ConversationMapperXmlTest {

    private static final String[] XMLS = {
            "src/main/resources/mapper/conversation/ConversationMapper.xml",
            "src/main/resources/mapper/conversation/ConversationMessageMapper.xml",
            "src/main/resources/mapper/conversation/CompactionMapper.xml"
    };

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:conv_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE conversation ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(200), user_id BIGINT, agent_type VARCHAR(50),"
                    + "agent_config_id BIGINT, work_dir VARCHAR(500),"
                    + "created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL)");
            st.execute("CREATE TABLE conversation_message ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "conversation_id BIGINT NOT NULL, role VARCHAR(20), content CLOB, reasoning CLOB,"
                    + "tool_calls CLOB, turn_id VARCHAR(64), message_type VARCHAR(64),"
                    + "latest_reminder CLOB, tool_status VARCHAR(32), tool_error_code VARCHAR(64),"
                    + "created_at DATETIME NOT NULL)");
            st.execute("CREATE TABLE conversation_compaction ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "conversation_id BIGINT NOT NULL, summary CLOB,"
                    + "start_message_id BIGINT, end_message_id BIGINT,"
                    + "token_savings BIGINT, superseded BOOLEAN DEFAULT FALSE,"
                    + "created_at DATETIME NOT NULL)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);
        for (String xmlPath : XMLS) {
            Path xml = Paths.get(xmlPath);
            assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
            try (InputStream in = Files.newInputStream(xml)) {
                new XMLMapperBuilder(in, configuration, xmlPath, configuration.getSqlFragments()).parse();
            }
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("会话列表按最近活跃时间倒序（updated_at 而非 created_at）")
    void conversationsSortedByLastActive() {
        try (SqlSession session = factory.openSession(true)) {
            ConversationMapper mapper = session.getMapper(ConversationMapper.class);

            // 老会话（创建早）但刚聊过 —— 必须排在最前
            Conversation old = conversation("老会话", 1L);
            old.setCreatedAt(LocalDateTime.now().minusDays(10));
            old.setUpdatedAt(LocalDateTime.now());
            mapper.insert(old);

            // 新会话但很久没聊 —— 应排在后面
            Conversation fresh = conversation("新但闲置", 1L);
            fresh.setCreatedAt(LocalDateTime.now());
            fresh.setUpdatedAt(LocalDateTime.now().minusDays(5));
            mapper.insert(fresh);

            List<Conversation> list = mapper.selectByUserId(1L);
            assertEquals(2, list.size());
            assertEquals("老会话", list.get(0).getName(), "刚聊过的老会话应置顶");

            assertNotNull(mapper.selectById(old.getId()).orElse(null));
            assertTrue(mapper.selectById(9999L).isEmpty(), "查不到时应返回空 Optional");
        }
    }

    @Test
    @DisplayName("消息插入与读取：role 枚举经 typeHandler 往返不变形")
    void messageRoleEnumRoundTrip() {
        try (SqlSession session = factory.openSession(true)) {
            ConversationMessageMapper mapper = session.getMapper(ConversationMessageMapper.class);

            mapper.insert(message(1L, MessageRole.USER, "你好", null, "t1"));
            mapper.insert(message(1L, MessageRole.SYSTEM, "系统提示", "base_system", null));

            List<ConversationMessage> list = mapper.selectByConversationId(1L);
            assertEquals(2, list.size());
            assertEquals(MessageRole.USER, list.get(0).getRole());
            assertEquals(MessageRole.SYSTEM, list.get(1).getRole());
            assertEquals(1L, mapper.countRealSystemMessages(1L), "真实系统提示词应计为 1 条");
        }
    }

    @Test
    @DisplayName("水位线增量拉取：真实系统提示词始终保留，其余只取水位线之后的")
    void selectForContextKeepsSystemAndNewerMessages() {
        try (SqlSession session = factory.openSession(true)) {
            ConversationMessageMapper mapper = session.getMapper(ConversationMessageMapper.class);

            ConversationMessage baseSystem = message(1L, MessageRole.SYSTEM, "基础系统提示", "base_system", null);
            mapper.insert(baseSystem);

            ConversationMessage injected = message(1L, MessageRole.SYSTEM,
                    "[动态运行时注入] 弯路预警", "inject_detour", "t0");
            mapper.insert(injected);

            ConversationMessage oldUser = message(1L, MessageRole.USER, "很老的提问", null, "t0");
            mapper.insert(oldUser);

            ConversationMessage newUser = message(1L, MessageRole.USER, "新提问", null, "t1");
            mapper.insert(newUser);

            List<ConversationMessage> context = mapper.selectForContext(1L, oldUser.getId());

            assertEquals(2, context.size(), "应只剩基础系统提示 + 水位线之后的新提问");
            assertEquals(MessageRole.SYSTEM, context.get(0).getRole());
            assertEquals("基础系统提示", context.get(0).getContent());
            assertEquals("新提问", context.get(1).getContent());
        }
    }

    @Test
    @DisplayName("按轮分页：inject_summary 这类系统拼装的 user 消息不能占一轮")
    void nthUserMessageSkipsInjectedRounds() {
        try (SqlSession session = factory.openSession(true)) {
            ConversationMessageMapper mapper = session.getMapper(ConversationMessageMapper.class);

            mapper.insert(message(1L, MessageRole.USER, "第一轮", null, "t1"));
            mapper.insert(message(1L, MessageRole.USER, "汇总指令", "inject_summary", null));
            ConversationMessage second = message(1L, MessageRole.USER, "第二轮", null, "t2");
            mapper.insert(second);
            ConversationMessage third = message(1L, MessageRole.USER, "第三轮", null, "t3");
            mapper.insert(third);

            // offset=1 → 倒数第 2 个「真实提问」= 第二轮
            Long pageStart = mapper.selectNthUserMessageIdFromTail(1L, null, 1);
            assertEquals(second.getId(), pageStart, "inject_summary 不应占用一轮");

            assertEquals(4L, mapper.countBefore(1L, third.getId() + 1), "第三轮之前应有 3 条消息");
        }
    }

    @Test
    @DisplayName("压缩记录：只取未废弃的最新一条，markSupersededExcept 保留指定记录")
    void compactionLatestActiveOnly() {
        try (SqlSession session = factory.openSession(true)) {
            CompactionMapper mapper = session.getMapper(CompactionMapper.class);

            CompactionRecord first = compaction(1L, "第一版摘要", true);
            mapper.insert(first);
            CompactionRecord second = compaction(1L, "第二版摘要", true);
            mapper.insert(second);

            mapper.markSupersededExcept(1L, second.getId());

            CompactionRecord latest = mapper.selectLatestActive(1L);
            assertNotNull(latest);
            assertEquals("第二版摘要", latest.getSummary());
            assertEquals(1, mapper.selectActiveByConversationId(1L).size(), "旧记录应被废弃");

            assertTrue(mapper.selectById(first.getId()).orElseThrow().isSuperseded());
            assertNull(mapper.selectLatestActive(2L), "没有记录的会话应返回 null");
            assertEquals(LocalDateTime.class, latest.getCreatedAt().getClass());
        }
    }

    private Conversation conversation(String name, Long userId) {
        Conversation c = new Conversation();
        c.setName(name);
        c.setUserId(userId);
        c.setAgentType("chat");
        c.setCreatedAt(LocalDateTime.now());
        c.setUpdatedAt(LocalDateTime.now());
        return c;
    }

    private ConversationMessage message(Long conversationId, MessageRole role, String content,
                                        String messageType, String turnId) {
        ConversationMessage m = new ConversationMessage();
        m.setConversationId(conversationId);
        m.setRole(role);
        m.setContent(content);
        m.setMessageType(messageType);
        m.setTurnId(turnId);
        m.setCreatedAt(LocalDateTime.now());
        return m;
    }

    private CompactionRecord compaction(Long conversationId, String summary, boolean active) {
        CompactionRecord r = new CompactionRecord();
        r.setConversationId(conversationId);
        r.setSummary(summary);
        r.setStartMessageId(1L);
        r.setEndMessageId(10L);
        r.setTokenSavings(100);
        r.setSuperseded(!active);
        r.setCreatedAt(LocalDateTime.now());
        return r;
    }
}