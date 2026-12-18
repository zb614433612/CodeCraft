package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.model.vo.AccountStatsVO;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 用户表新增 SQL 的真实执行测试（H2，与 {@code OpsMapperXmlTest} 同一套建表方式）。
 *
 * <p>盯的四条（2026-12-17 新增，XML 外置，编译器检查不出来）：</p>
 * <ul>
 *   <li>{@code countReadyAdmins} —— 引导期建号的唯一拒绝条件，口径错会把所有人挡在引导页外；</li>
 *   <li>{@code selectAccountStats} —— accountReady + accountUnavailableReason 一次算完；</li>
 *   <li>{@code countByUsernameIgnoreCase} —— H2 未开 IGNORECASE，大小写唯一性只能应用层查；</li>
 *   <li>{@code updateUsername} —— 共享的 {@code update} 不写 username，改名必须走它。</li>
 * </ul>
 */
class UserMapperOnboardingSqlTest {

    private static final String XML_PATH = "mapper/ops/UserMapper.xml";

    private JdbcDataSource dataSource;
    private SqlSession session;
    private UserMapper userMapper;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:onboarding_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE sys_user ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "username VARCHAR(50) NOT NULL UNIQUE,"
                    + "password VARCHAR(100),"
                    + "nickname VARCHAR(50),"
                    + "role VARCHAR(20) DEFAULT 'user',"
                    + "email VARCHAR(100),"
                    + "phone VARCHAR(20),"
                    + "avatar VARCHAR(255),"
                    + "status INT DEFAULT 1,"
                    + "create_time DATETIME,"
                    + "update_time DATETIME)");
        }

        Configuration configuration = new Configuration(
                new Environment("test", new JdbcTransactionFactory(), dataSource));
        try (InputStream in = Resources.getResourceAsStream(XML_PATH)) {
            new XMLMapperBuilder(in, configuration, XML_PATH, configuration.getSqlFragments()).parse();
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(configuration);
        session = factory.openSession(true);
        userMapper = session.getMapper(UserMapper.class);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    /** 建一个用户：走 mapper.insert（与 OpsMapperXmlTest 一致，同一 session 写入保证可见） */
    private void insertUser(String username, String password, String role, int status) {
        User user = new User();
        user.setUsername(username);
        user.setPassword(password);
        user.setNickname(username);
        user.setRole(role);
        user.setStatus(status);
        user.setCreateTime(LocalDateTime.now());
        user.setUpdateTime(LocalDateTime.now());
        assertEquals(1, userMapper.insert(user), "插入应返回 1 行");
    }

    @Test
    @DisplayName("countReadyAdmins：只有 role=admin && status=1 && 密码非空 才计数")
    void countReadyAdmins() {
        assertEquals(0, userMapper.countReadyAdmins(), "空表应为 0");

        insertUser("disabled_admin", "hash", "admin", 0);
        assertEquals(0, userMapper.countReadyAdmins(), "被禁用的管理员不算可用");

        insertUser("empty_pwd_admin", null, "admin", 1);
        assertEquals(0, userMapper.countReadyAdmins(), "密码为空的管理员不算可用");

        insertUser("plain_user", "hash", "user", 1);
        assertEquals(0, userMapper.countReadyAdmins(), "普通用户不算可用");

        insertUser("alice", "hash", "admin", 1);
        assertEquals(1, userMapper.countReadyAdmins(), "有可用管理员 → 1");
    }

    @Test
    @DisplayName("selectAccountStats：四计数正确（含空表不 NPE）")
    void selectAccountStats() {
        AccountStatsVO empty = userMapper.selectAccountStats();
        assertNotNull(empty);
        assertEquals(0, empty.getReadyAdmins() == null ? 0 : empty.getReadyAdmins(), "空表 ready 计 0");
        assertEquals(0, empty.getTotalUsers() == null ? 0 : empty.getTotalUsers(), "空表 total 计 0");

        insertUser("ok_admin", "hash", "admin", 1);
        insertUser("disabled_admin", "hash", "admin", 0);
        insertUser("empty_pwd_admin", null, "admin", 1);
        insertUser("bob", "hash", "user", 1);

        AccountStatsVO stats = userMapper.selectAccountStats();
        assertEquals(1, stats.getReadyAdmins());
        assertEquals(1, stats.getDisabledAdmins());
        assertEquals(1, stats.getPasswordEmptyAdmins());
        assertEquals(4, stats.getTotalUsers());
    }

    @Test
    @DisplayName("countByUsernameIgnoreCase：大小写不敏感 + excludeId 排除自己")
    void countByUsernameIgnoreCase() {
        insertUser("alice", "hash", "admin", 1);

        assertEquals(1, userMapper.countByUsernameIgnoreCase("Alice", null), "大小写不敏感命中");
        assertEquals(1, userMapper.countByUsernameIgnoreCase("ALICE", null));
        assertEquals(0, userMapper.countByUsernameIgnoreCase("bob", null), "不存在 → 0");

        User alice = userMapper.selectByUsername("alice").orElseThrow();
        assertEquals(0, userMapper.countByUsernameIgnoreCase("ALICE", alice.getId()), "排除自己 → 0（只改大小写可成功）");
        insertUser("bobby", "hash", "user", 1);
        User bob = userMapper.selectByUsername("bobby").orElseThrow();
        assertEquals(1, userMapper.countByUsernameIgnoreCase("Alice", bob.getId()), "排除别人不命中自己 → 1");
    }

    @Test
    @DisplayName("updateUsername：只改用户名；共享的 update 不写 username（回归守卫）")
    void updateUsername() {
        insertUser("alice", "hash", "admin", 1);
        User alice = userMapper.selectByUsername("alice").orElseThrow();

        assertEquals(1, userMapper.updateUsername(alice.getId(), "Alice"));
        assertEquals("Alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername());

        // 共享 update（改昵称/邮箱等）不得改 username —— 否则「顺手回传旧 username」会静默改名
        User patch = new User();
        patch.setId(alice.getId());
        patch.setUsername("someone-else");
        patch.setNickname("新昵称");
        patch.setRole("admin");
        patch.setStatus(1);
        userMapper.update(patch);
        assertEquals("Alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername(),
                "共享 update 不应写 username");
        assertEquals("新昵称", userMapper.selectById(alice.getId()).orElseThrow().getNickname());
    }

    @Test
    @DisplayName("insert：建号走既有 insert，主键回填")
    void insertAdmin() {
        User user = new User();
        user.setUsername("newadmin");
        user.setPassword("md5hash");
        user.setNickname("newadmin");
        user.setRole("admin");
        user.setStatus(1);
        user.setCreateTime(java.time.LocalDateTime.now());
        user.setUpdateTime(java.time.LocalDateTime.now());

        userMapper.insert(user);

        assertNotNull(user.getId(), "insert 应回填主键");
        assertEquals(1, userMapper.countReadyAdmins());
    }
}
