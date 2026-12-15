package com.example.agentdeepseek.llm.mapper;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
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
 * 模型接入配置数据访问测试（批次 7a 新增）。
 *
 * <p>6 条语句搬进 XML 后编译器查不出问题，这里用 H2 逐条执行，重点压两条静默语义：</p>
 * <ul>
 *   <li><b>启用过滤 + 排序</b>：列表页只该看到启用中的 Provider，且顺序按 sort_order，
 *       顺序错了用户在设置页会看到"配置项乱跳"；</li>
 *   <li><b>api_key 原样存取</b>：数据层不做加解密转换，把密文弄坏等于所有调用都 401。</li>
 * </ul>
 */
class ProviderConfigMapperXmlTest {

    private static final String XML_PATH = "src/main/resources/mapper/llm/ProviderConfigMapper.xml";

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:llm_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE llm_provider ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "code VARCHAR(30) NOT NULL UNIQUE,"
                    + "name VARCHAR(100) NOT NULL,"
                    + "base_url VARCHAR(300) NOT NULL,"
                    + "api_key VARCHAR(200),"
                    + "default_model VARCHAR(100),"
                    + "model_list TEXT,"
                    + "extra_config TEXT,"
                    + "request_template VARCHAR(30) DEFAULT 'deepseek',"
                    + "is_default BOOLEAN DEFAULT FALSE,"
                    + "enabled BOOLEAN DEFAULT TRUE,"
                    + "sort_order INT DEFAULT 0,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        Path xml = Paths.get(XML_PATH);
        assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, XML_PATH, configuration.getSqlFragments()).parse();
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("新增与按 id 查：api_key 必须原样存取（数据层不做加解密）")
    void insertAndSelectByIdKeepsApiKeyVerbatim() {
        try (SqlSession session = factory.openSession(true)) {
            ProviderConfigMapper mapper = session.getMapper(ProviderConfigMapper.class);

            ProviderConfig config = config("deepseek", "DeepSeek", 1, 1);
            config.setApiKey("enc:AES:Zm9vYmFy");
            mapper.insert(config);

            assertNotNull(config.getId(), "自增主键应回填");
            ProviderConfig loaded = mapper.selectById(config.getId());
            assertEquals("enc:AES:Zm9vYmFy", loaded.getApiKey(), "密文必须原样读回");
            assertEquals("deepseek", loaded.getCode());
            assertEquals("https://api.deepseek.com", loaded.getBaseUrl());
        }
    }

    @Test
    @DisplayName("按 code 查：查不到返回 null")
    void selectByCodeReturnsNullWhenMissing() {
        try (SqlSession session = factory.openSession(true)) {
            ProviderConfigMapper mapper = session.getMapper(ProviderConfigMapper.class);

            assertNull(mapper.selectByCode("not-exist"));

            mapper.insert(config("openai", "OpenAI", 1, 0));
            ProviderConfig found = mapper.selectByCode("openai");
            assertNotNull(found);
            assertEquals("OpenAI", found.getName());
        }
    }

    @Test
    @DisplayName("启用列表：只返回 enabled=1，且按 sort_order 升序（同序时按 id）")
    void selectAllEnabledFiltersAndSorts() {
        try (SqlSession session = factory.openSession(true)) {
            ProviderConfigMapper mapper = session.getMapper(ProviderConfigMapper.class);

            mapper.insert(config("c", "第三", 1, 30));
            mapper.insert(config("a", "第一", 1, 10));
            mapper.insert(config("b", "第二", 0, 20));   // 未启用，不该出现
            mapper.insert(config("d", "并列", 1, 10));   // 与 a 同序，按 id 在后

            List<ProviderConfig> enabled = mapper.selectAllEnabled();

            assertEquals(3, enabled.size(), "未启用的 Provider 不能被列出");
            assertEquals(List.of("a", "d", "c"), enabled.stream().map(ProviderConfig::getCode).toList());
        }
    }

    @Test
    @DisplayName("更新与删除")
    void updateAndDelete() {
        try (SqlSession session = factory.openSession(true)) {
            ProviderConfigMapper mapper = session.getMapper(ProviderConfigMapper.class);

            ProviderConfig config = config("custom", "自建", 1, 0);
            mapper.insert(config);

            config.setName("改名后");
            config.setEnabled(0);
            config.setUpdatedAt(LocalDateTime.now());
            mapper.update(config);

            ProviderConfig updated = mapper.selectById(config.getId());
            assertEquals("改名后", updated.getName());
            assertEquals(0, updated.getEnabled());

            mapper.delete(config.getId());
            assertNull(mapper.selectById(config.getId()));
        }
    }

    private ProviderConfig config(String code, String name, int enabled, int sortOrder) {
        ProviderConfig config = new ProviderConfig();
        config.setCode(code);
        config.setName(name);
        config.setBaseUrl("https://api.deepseek.com");
        config.setDefaultModel("deepseek-v4-flash");
        config.setModelList("[\"deepseek-v4-flash\"]");
        config.setRequestTemplate("deepseek");
        config.setIsDefault(sortOrder == 10 ? 1 : 0);
        config.setEnabled(enabled);
        config.setSortOrder(sortOrder);
        config.setCreatedAt(LocalDateTime.now());
        config.setUpdatedAt(LocalDateTime.now());
        return config;
    }
}