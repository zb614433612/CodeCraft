package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.P2pAgentAuthorization;
import com.example.agentdeepseek.model.entity.P2pAgentConversation;
import com.example.agentdeepseek.model.entity.P2pChatMessage;
import com.example.agentdeepseek.model.entity.P2pKnownPeer;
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
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2P 四个 Mapper 的 XML 映射测试（批次 13 新增）。
 *
 * <p>SQL 从注解搬到 XML 时编译器查不出任何问题；这里在 H2 内存库上把 4 个 XML 的
 * 建表 / 索引 / MERGE / 查询语句真实跑一遍，重点锁住：
 * ① MERGE 的 KEY 语义（授权按 peer+agent+direction 合并、已知节点按 peer_id 合并）；
 * ② 授权取消后不再算 active；③ 信任标记与吊销；④ 文件消息按 transferId 只取两列。</p>
 */
class P2pMapperXmlTest {

    private static final List<String> XML_NAMES = List.of(
            "P2pAgentAuthorizationMapper.xml",
            "P2pAgentConversationMapper.xml",
            "P2pChatMessageMapper.xml",
            "P2pKnownPeerMapper.xml");

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:p2p_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        for (String name : XML_NAMES) {
            String path = "mapper/p2p/" + name;
            Path xml = Paths.get("src/main/resources/" + path);
            assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
            try (InputStream in = Files.newInputStream(xml)) {
                new XMLMapperBuilder(in, configuration, path, configuration.getSqlFragments()).parse();
            }
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("P2pAgentAuthorizationMapper：建表/索引、MERGE 授权、查询与取消")
    void agentAuthorizationStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            P2pAgentAuthorizationMapper mapper = session.getMapper(P2pAgentAuthorizationMapper.class);

            mapper.createTableIfNotExists();
            mapper.createIndexPeerDir();
            mapper.createIndexPeerAgent();
            mapper.createUniqueIndex();
            try {
                // H2/MySQL 语法兼容性差异由生产代码 catch 兜底，这里同样不阻断
                mapper.widenAgentAvatar();
            } catch (Exception ignored) {
                // 忽略：与 P2pAgentService.widenAvatarColumn 的降级口径一致
            }

            P2pAgentAuthorization auth = new P2pAgentAuthorization("peer-1", 7L, "小助手", "描述",
                    "/api/avatar/file/a.jpg", 1L, "sent", "active", LocalDateTime.now());
            assertEquals(1, mapper.upsert(auth));

            assertEquals(1, mapper.findAllActive().size());
            assertEquals(1, mapper.findActiveByPeerAndDirection("peer-1", "sent").size());
            assertNotNull(mapper.findActive("peer-1", 7L, "sent"));
            assertNull(mapper.findActive("peer-1", 7L, "received"), "方向不匹配不应命中");

            // 取消后不再 active（记录仍在）
            assertEquals(1, mapper.cancel("peer-1", 7L, "sent"));
            assertNull(mapper.findActive("peer-1", 7L, "sent"));
            assertEquals(0, mapper.findAllActive().size());
            assertEquals(0, mapper.findActiveByPeerAndDirection("peer-1", "sent").size());

            // 重新授权 = MERGE 回 active
            assertEquals(1, mapper.upsert(auth));
            assertEquals(1, mapper.findAllActive().size());
        }
    }

    @Test
    @DisplayName("P2pAgentConversationMapper：建表/索引、插入回填主键、查找/改时间/删除")
    void agentConversationStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            P2pAgentConversationMapper mapper = session.getMapper(P2pAgentConversationMapper.class);

            mapper.createTableIfNotExists();
            mapper.createIndexPeerAgent();
            mapper.createIndexConv();
            mapper.createUniqueIndex();

            P2pAgentConversation mapping = new P2pAgentConversation("peer-1", 7L, 123L, LocalDateTime.now());
            mapping.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.insert(mapping));
            assertNotNull(mapping.getId(), "insert 必须回填自增主键");

            P2pAgentConversation found = mapper.findByPeerAndAgent("peer-1", 7L);
            assertNotNull(found);
            assertEquals(123L, found.getConversationId());
            assertNotNull(found.getCreatedAt());
            assertNotNull(found.getUpdatedAt());

            assertEquals(1, mapper.updateTime(found.getId()));
            assertEquals(1, mapper.findByPeerId("peer-1").size());

            assertEquals(1, mapper.deleteByPeerAndAgent("peer-1", 7L));
            assertNull(mapper.findByPeerAndAgent("peer-1", 7L));
            assertEquals(0, mapper.findByPeerId("peer-1").size());
        }
    }

    @Test
    @DisplayName("P2pChatMessageMapper：建表/索引、插入回填主键、分页查询、按 transferId 取文件路径")
    void chatMessageStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            P2pChatMessageMapper mapper = session.getMapper(P2pChatMessageMapper.class);

            mapper.createTableIfNotExists();
            mapper.createIndexPeer();
            mapper.createIndexTime();

            P2pChatMessage message = new P2pChatMessage("peer-1", "我", "发一个文件", "sent", LocalDateTime.now());
            message.setMessageType("file");
            message.setAgentConfigId(7L);
            message.setAgentName("小助手");
            message.setFileName("report.pdf");
            message.setFileSize(1024L);
            message.setMimeType("application/pdf");
            message.setFileCategory("file");
            message.setTransferId("tr-1");
            message.setFileStatus("completed");
            message.setLocalPath("/tmp/report.pdf");
            assertEquals(1, mapper.insert(message));
            assertNotNull(message.getId(), "insert 必须回填自增主键");

            List<P2pChatMessage> page = mapper.findByPeerId("peer-1", 0, 10);
            assertEquals(1, page.size());
            assertEquals("report.pdf", page.get(0).getFileName());
            assertEquals(1024L, page.get(0).getFileSize());
            assertEquals("completed", page.get(0).getFileStatus());

            P2pChatMessage byTransfer = mapper.findByTransferId("tr-1");
            assertNotNull(byTransfer);
            assertEquals("/tmp/report.pdf", byTransfer.getLocalPath());
            assertEquals("application/pdf", byTransfer.getMimeType());
            assertNull(mapper.findByTransferId("tr-missing"));

            assertEquals(1, mapper.deleteByPeerId("peer-1"));
            assertEquals(0, mapper.findByPeerId("peer-1", 0, 10).size());
        }
    }

    @Test
    @DisplayName("P2pKnownPeerMapper：建表/补列、握手 upsert、信任标记/吊销、删除")
    void knownPeerStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            P2pKnownPeerMapper mapper = session.getMapper(P2pKnownPeerMapper.class);

            mapper.createTableIfNotExists();
            mapper.addPublicKeyColumn();
            mapper.addTrustedColumn();
            mapper.addPermissionsColumn();

            P2pKnownPeer peer = new P2pKnownPeer();
            peer.setPeerId("peer-1");
            peer.setName("对端A");
            peer.setAddress("127.0.0.1:9527");
            peer.setCertFingerprint("fp-abc");
            assertEquals(1, mapper.upsertOnHandshake(peer));

            P2pKnownPeer saved = mapper.findByPeerId("peer-1");
            assertNotNull(saved);
            assertEquals("对端A", saved.getName());
            assertEquals(0, saved.getTrusted());
            assertEquals(1, saved.getConnectCount());
            assertNotNull(saved.getFirstConnectedAt());
            assertNotNull(saved.getLastConnectedAt());

            assertEquals(1, mapper.updateConnectTime("peer-1"));
            assertEquals(2, mapper.findByPeerId("peer-1").getConnectCount());
            assertEquals(1, mapper.updateName("peer-1", "改名"));
            assertEquals(1, mapper.updateRemark("peer-1", "同事的电脑"));
            assertEquals("改名", mapper.findByPeerId("peer-1").getName());
            assertEquals("同事的电脑", mapper.findByPeerId("peer-1").getRemark());

            // 信任标记后可被公钥查到；再 markTrusted = MERGE 覆盖凭据
            assertEquals(1, mapper.markTrusted("peer-1", "改名", "fp-abc", "pub-key-abc"));
            assertNotNull(mapper.findTrustedByPublicKey("pub-key-abc"));
            assertEquals(1, mapper.findAllTrusted().size());
            assertEquals(1, mapper.findAll().size());

            // 吊销后不在信任列表，但记录保留
            assertEquals(1, mapper.revokeTrust("peer-1"));
            assertNull(mapper.findTrustedByPublicKey("pub-key-abc"));
            assertEquals(0, mapper.findAllTrusted().size());
            assertNotNull(mapper.findByPeerId("peer-1"));

            assertEquals(1, mapper.deleteByPeerId("peer-1"));
            assertNull(mapper.findByPeerId("peer-1"));
            assertEquals(0, mapper.findAll().size());
        }
    }
}
