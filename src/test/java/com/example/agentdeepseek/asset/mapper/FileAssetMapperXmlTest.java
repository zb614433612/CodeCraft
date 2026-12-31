package com.example.agentdeepseek.asset.mapper;

import com.example.agentdeepseek.asset.model.entity.FileAsset;
import com.example.agentdeepseek.asset.model.entity.FileReference;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件资产数据访问测试（批次 4 新增，对应 7.4 DoD 的「数据访问测试」层）。
 *
 * <p>重点不在「语句能跑」，而在两条会静默出错的语义：</p>
 * <ul>
 *   <li><b>列表 / 计数 / 占用三条语句的筛选口径必须一致</b>：不一致会让分页出现
 *       「第 2 页空白但总数说有 50 条」或「合计体积与列表对不上」，前端很难自查；</li>
 *   <li><b>会话级联删除只影响该会话</b>：误删其他会话的引用会导致历史消息的截图丢失。</li>
 * </ul>
 */
class FileAssetMapperXmlTest {

    private static final String ASSET_XML = "src/main/resources/mapper/asset/FileAssetMapper.xml";
    private static final String REF_XML = "src/main/resources/mapper/asset/FileReferenceMapper.xml";

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:file_asset_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE file_asset ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "file_id VARCHAR(100),"
                    + "provider_code VARCHAR(30),"
                    + "user_id BIGINT NOT NULL,"
                    + "filename VARCHAR(512) NOT NULL,"
                    + "display_name VARCHAR(512),"
                    + "mime_type VARCHAR(100),"
                    + "size BIGINT NOT NULL,"
                    + "local_path VARCHAR(500) NOT NULL,"
                    + "storage_type VARCHAR(16) DEFAULT 'cloud',"
                    + "source VARCHAR(20) DEFAULT 'upload',"
                    + "status VARCHAR(20) DEFAULT 'active',"
                    + "orphan_retry_count INT DEFAULT 0,"
                    + "expires_at DATETIME,"
                    + "created_at DATETIME NOT NULL)");
            st.execute("CREATE TABLE file_reference ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "file_asset_id BIGINT NOT NULL,"
                    + "conversation_id BIGINT NOT NULL,"
                    + "message_id BIGINT,"
                    + "created_at DATETIME NOT NULL)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        for (String xmlPath : List.of(ASSET_XML, REF_XML)) {
            Path xml = Paths.get(xmlPath);
            assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
            try (InputStream in = Files.newInputStream(xml)) {
                new XMLMapperBuilder(in, configuration, xmlPath, configuration.getSqlFragments()).parse();
            }
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("file_asset：全部语句可执行，且列表/计数/占用三条口径一致")
    void assetStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            FileAssetMapper mapper = session.getMapper(FileAssetMapper.class);

            FileAsset a1 = asset(1L, "a.png", "image/png", 100L, "cloud", "active", null);
            FileAsset a2 = asset(1L, "b.pdf", "application/pdf", 200L, "local", "active", null);
            FileAsset a3 = asset(1L, "c.png", "image/png", 300L, "cloud", "deleted", null);
            FileAsset a4 = asset(2L, "d.png", "image/png", 400L, "cloud", "active", null);
            mapper.insert(a1);
            mapper.insert(a2);
            mapper.insert(a3);
            mapper.insert(a4);
            assertNotNull(a1.getId(), "insert 必须回填自增主键");

            // 用户 1 全部（数据隔离：用户 2 的 a4 不能出现）
            List<FileAsset> all = mapper.selectByUser(1L, null, null, 100, true, null, null, null, null);
            assertEquals(3, all.size(), "只能看到自己的文件");
            assertEquals(3L, mapper.countByUser(1L, null, null, null, null), "计数必须与列表一致");
            assertEquals(600L, mapper.sumSizeByUser(1L, null, null, null, null).longValue(),
                    "占用统计必须与列表实际字节合计一致");
            assertEquals(a3.getId().longValue(), all.get(0).getId().longValue(), "默认按 id 倒序（最新在前）");

            // 状态筛选：三条口径同时收窄
            assertEquals(2, mapper.selectByUser(1L, null, null, 100, true, null, "active", null, null).size());
            assertEquals(2L, mapper.countByUser(1L, null, "active", null, null));
            assertEquals(300L, mapper.sumSizeByUser(1L, null, "active", null, null).longValue());

            // 存储类型筛选（COALESCE 兜底：老数据 storage_type 为空按 cloud 算）
            assertEquals(1, mapper.selectByUser(1L, null, null, 100, true, null, null, "local", null).size());
            // 关键字筛选
            assertEquals(2, mapper.selectByUser(1L, null, null, 100, true, "png", null, null, null).size());

            // 游标翻页：取比 a3 更早的记录
            assertEquals(2, mapper.selectByUser(1L, a3.getId(), null, 100, true, null, null, null, null).size());
            // offset 分页：跳过 1 条取 2 条
            assertEquals(2, mapper.selectByUser(1L, null, 1, 2, true, null, null, null, null).size());

            // 单查 / 改名 / 改状态 / orphan 重试计数
            assertEquals("a.png", mapper.selectById(a1.getId()).getFilename());
            assertEquals(1, mapper.updateDisplayName(a1.getId(), "新名"));
            assertEquals("新名", mapper.selectById(a1.getId()).getDisplayName());
            assertEquals(1, mapper.updateStatus(a3.getId(), "orphan"));
            assertEquals(1, mapper.selectByStatus("orphan", 10).size());
            assertEquals(1, mapper.incrementOrphanRetry(a3.getId()));
            assertEquals("1", String.valueOf(mapper.selectById(a3.getId()).getOrphanRetryCount()));

            // Provider 维度查询：另插一条带远端 ID 的记录（selectByProvider 只取 file_id 非空的）
            FileAsset remote = asset(1L, "e.png", "image/png", 50L, "cloud", "active", "file-api-9");
            remote.setProviderCode("deepseek");
            mapper.insert(remote);
            assertEquals(1, mapper.selectByProviderAndFileId("deepseek", "file-api-9").size());
            assertEquals(1, mapper.selectByProvider("deepseek").size());

            // 删除（删用户 1 自己的 a1，验证列表随之减少）
            assertEquals(1, mapper.deleteById(a1.getId()));
            assertEquals(3L, mapper.countByUser(1L, null, null, null, null));
        }
    }

    @Test
    @DisplayName("file_reference：语句可执行，会话级联删除只影响该会话")
    void referenceStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            FileReferenceMapper mapper = session.getMapper(FileReferenceMapper.class);

            mapper.insert(reference(10L, 1L, 100L));
            mapper.insert(reference(11L, 1L, 100L));
            mapper.insert(reference(10L, 2L, 200L));
            mapper.insert(reference(12L, 2L, null));

            assertEquals(2, mapper.selectByConversationId(1L).size());
            assertEquals(2, mapper.selectByAssetId(10L).size());
            assertEquals(2, mapper.countByAssetId(10L));
            assertEquals(List.of(10L, 11L), mapper.selectAssetIdsByMessageId(100L),
                    "按引用创建顺序返回，供重建多模态消息");
            assertEquals(2, mapper.selectAssetIdsByConversationId(1L).size());
            assertEquals(2, mapper.selectAssetIdsByConversationId(2L).size());

            // 会话 1 级联删除：会话 2 的引用必须原样保留
            assertEquals(2, mapper.deleteByConversationId(1L));
            assertEquals(0, mapper.selectByConversationId(1L).size());
            assertEquals(2, mapper.selectByConversationId(2L).size(), "不能误删其他会话的引用");

            // 资产维度删除（只剩 conv2 的那条）
            assertEquals(1, mapper.deleteByAssetId(10L));
            assertEquals(1, mapper.selectByConversationId(2L).size());
        }
    }

    @Test
    @DisplayName("file_reference：按「资产+会话」删除只影响那一对（删轮次清理口径）")
    void deleteByAssetAndConversationWorks() {
        try (SqlSession session = factory.openSession(true)) {
            FileReferenceMapper mapper = session.getMapper(FileReferenceMapper.class);

            mapper.insert(reference(10L, 1L, null));
            mapper.insert(reference(10L, 2L, null));
            mapper.insert(reference(11L, 1L, null));

            // 只删「资产 10 在会话 1」这一条
            assertEquals(1, mapper.deleteByAssetAndConversation(10L, 1L));
            assertEquals(1, mapper.selectByAssetId(10L).size(), "资产 10 在其它会话的引用必须保留");
            assertEquals(1, mapper.selectByConversationId(1L).size(), "会话 1 其它资产的引用必须保留");
            assertEquals(0, mapper.deleteByAssetAndConversation(999L, 1L), "不存在的组合应删除 0 条");
        }
    }

    private FileAsset asset(Long userId, String filename, String mimeType, Long size,
                            String storageType, String status, String fileId) {
        FileAsset asset = new FileAsset();
        asset.setUserId(userId);
        asset.setFilename(filename);
        asset.setMimeType(mimeType);
        asset.setSize(size);
        asset.setLocalPath("local-" + filename);
        asset.setStorageType(storageType);
        asset.setStatus(status);
        asset.setFileId(fileId);
        asset.setCreatedAt(LocalDateTime.now());
        return asset;
    }

    private FileReference reference(Long assetId, Long conversationId, Long messageId) {
        FileReference reference = new FileReference();
        reference.setFileAssetId(assetId);
        reference.setConversationId(conversationId);
        reference.setMessageId(messageId);
        reference.setCreatedAt(LocalDateTime.now());
        return reference;
    }
}