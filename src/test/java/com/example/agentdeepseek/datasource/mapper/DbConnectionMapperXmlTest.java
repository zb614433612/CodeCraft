package com.example.agentdeepseek.datasource.mapper;

import com.example.agentdeepseek.datasource.model.entity.DbConnection;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部数据库连接数据访问测试（批次 3 新增，对应 7.4 DoD 的「数据访问测试」层）。
 *
 * <p>SQL 从注解搬到 XML 时编译器查不出任何问题；这里用 H2 内存库把 6 条语句真实跑一遍，
 * 重点是 <b>可见性规则</b>（系统级 user_id 为空 + 本人，且 userId 为 null 时返回全部）——
 * 这条规则一旦写错，普通用户就能看到别人的连接配置。</p>
 */
class DbConnectionMapperXmlTest {

    private static final String XML_PATH = "mapper/datasource/DbConnectionMapper.xml";
    private static final String XML_FILE = "src/main/resources/" + XML_PATH;

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:db_conn_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE db_connection ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(100) NOT NULL,"
                    + "db_type VARCHAR(20) NOT NULL DEFAULT 'mysql',"
                    + "host VARCHAR(200),"
                    + "port INT,"
                    + "database_name VARCHAR(200),"
                    + "username VARCHAR(100),"
                    + "password_encrypted TEXT,"
                    + "extra_params VARCHAR(500),"
                    + "enabled BOOLEAN DEFAULT 1,"
                    + "user_id BIGINT,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        Path xml = Paths.get(XML_FILE);
        assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, XML_PATH, configuration.getSqlFragments()).parse();
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("XML 映射：6 条语句可执行，且可见性规则正确（系统级 + 本人，userId 为空返回全部）")
    void allStatementsWork() {
        try (SqlSession session = factory.openSession(true)) {
            DbConnectionMapper mapper = session.getMapper(DbConnectionMapper.class);

            DbConnection systemLevel = conn("系统库", null);
            assertEquals(1, mapper.insert(systemLevel));
            assertNotNull(systemLevel.getId(), "insert 必须回填自增主键");

            DbConnection user1 = conn("订单库", 1L);
            mapper.insert(user1);
            DbConnection user2 = conn("报表库", 2L);
            mapper.insert(user2);

            assertTrue(mapper.selectById(systemLevel.getId()).isPresent());
            assertTrue(mapper.selectById(9999L).isEmpty(), "不存在的 id 应返回 empty");

            assertEquals(2, mapper.selectVisible(1L).size(),
                    "用户 1 应看到：系统级 1 条 + 本人 1 条，看不到用户 2 的");
            assertEquals(2, mapper.selectVisible(2L).size(), "用户 2 同理");
            assertEquals(3, mapper.selectVisible(null).size(), "userId 为 null（管理视角）应看到全部");
            assertEquals(3, mapper.selectAll().size());

            systemLevel.setName("系统库-改名");
            systemLevel.setUpdatedAt(LocalDateTime.now());
            assertEquals(1, mapper.update(systemLevel));
            assertEquals("系统库-改名", mapper.selectById(systemLevel.getId()).orElseThrow().getName());

            assertEquals(1, mapper.delete(user2.getId()));
            assertEquals(2, mapper.selectAll().size());
        }
    }

    /** 只填必填与用于断言的字段，避免依赖 port/enabled 的具体类型 */
    private DbConnection conn(String name, Long userId) {
        DbConnection connection = new DbConnection();
        connection.setName(name);
        connection.setDbType("mysql");
        connection.setHost("127.0.0.1");
        connection.setDatabaseName("demo");
        connection.setUserId(userId);
        connection.setCreatedAt(LocalDateTime.now());
        connection.setUpdatedAt(LocalDateTime.now());
        return connection;
    }
}