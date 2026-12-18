package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.ops.mapper.RoleMapper;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.service.impl.UserServiceImpl;
import com.example.agentdeepseek.ops.support.BizException;
import com.example.agentdeepseek.util.TokenStore;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 个人信息改用户名（真实 SQL：H2 + UserMapper.xml）。
 *
 * <p>盯的四条（都是「不测就会静默错」的）：</p>
 * <ul>
 *   <li>共享的 {@code update} 不写 username → 改名必须走专用 {@code updateUsername}，否则改名静默丢失；</li>
 *   <li>大小写不敏感唯一：{@code Alice} 被别人占用 → 40902；只改自己的大小写 → 成功；</li>
 *   <li>字段缺席 / 与库一致 → **不改名**（P-03 契约：payload 不带 username 就是不改名）；</li>
 *   <li>提交之后同步会话里的 username 副本（{@code TokenStore.updateUsername}）。</li>
 * </ul>
 */
class UsernameRenameTest {

    private static final String XML_PATH = "mapper/ops/UserMapper.xml";

    private JdbcDataSource dataSource;
    private SqlSession session;
    private UserMapper userMapper;
    private TokenStore tokenStore;
    private UserService userService;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:rename_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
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

        RoleMapper roleMapper = (RoleMapper) Proxy.newProxyInstance(
                RoleMapper.class.getClassLoader(), new Class<?>[]{RoleMapper.class},
                (p, m, args) -> null);
        tokenStore = new TokenStore();
        PlatformTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        userService = new UserServiceImpl(userMapper, roleMapper, tokenStore, txManager);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private User seed(String username) {
        User user = new User();
        user.setUsername(username);
        user.setPassword("e10adc3949ba59abbe56e057f20f883e");
        user.setNickname(username);
        user.setRole("admin");
        user.setStatus(1);
        user.setCreateTime(LocalDateTime.now());
        user.setUpdateTime(LocalDateTime.now());
        userMapper.insert(user);
        return user;
    }

    private Map<String, String> tokenInfo(Long id, String username) {
        Map<String, String> info = new HashMap<>();
        info.put("id", String.valueOf(id));
        info.put("username", username);
        info.put("nickname", username);
        info.put("role", "admin");
        return info;
    }

    @Test
    @DisplayName("合法改名：落库 + 会话里的 username 副本同步（不需重新登录就能看到新名）")
    void renameSucceedsAndSyncsToken() {
        User alice = seed("alice");
        tokenStore.saveToken("tok-alice", tokenInfo(alice.getId(), "alice"));

        User input = new User();
        input.setUsername("alice-new");
        input.setNickname("新昵称");
        userService.updateProfile(alice.getId(), input);

        User after = userMapper.selectById(alice.getId()).orElseThrow();
        assertEquals("alice-new", after.getUsername(), "库里应已改名");
        assertEquals("新昵称", after.getNickname(), "同批保存的昵称也要落库");
        assertEquals("alice-new", tokenStore.getTokenField("tok-alice", "username"), "会话里的 username 副本要同步");
        assertEquals("admin", tokenStore.getTokenField("tok-alice", "role"), "role 不应被动过");
    }

    @Test
    @DisplayName("改成别人已占用的名字（含仅大小写不同）→ 40902，且库里没变")
    void renameToTakenNameRejected() {
        User alice = seed("alice");
        seed("bob");

        User input = new User();
        input.setUsername("BOB");
        BizException e = assertThrows(BizException.class, () -> userService.updateProfile(alice.getId(), input));
        assertEquals(40902, e.getCode());
        assertEquals("alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername(), "被拒绝后不得改名");
    }

    @Test
    @DisplayName("只改自己的大小写 → 成功（excludeId 排除自己）")
    void renameOwnCaseSucceeds() {
        User alice = seed("alice");
        User input = new User();
        input.setUsername("Alice");

        userService.updateProfile(alice.getId(), input);

        assertEquals("Alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername());
    }

    @Test
    @DisplayName("字段缺席 / 与库一致 → 不改名、不报错（P-03 契约）")
    void noUsernameFieldMeansNoRename() {
        User alice = seed("alice");

        // 1) 字段缺席（只改昵称/头像）
        User onlyNickname = new User();
        onlyNickname.setNickname("只改昵称");
        onlyNickname.setAvatar("/api/avatar/file/x.png");
        userService.updateProfile(alice.getId(), onlyNickname);
        assertEquals("alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername(), "不带 username 不得改名");

        // 2) 与库一致（前端顺手回传旧缓存）
        User sameName = new User();
        sameName.setUsername("alice");
        sameName.setNickname("又改昵称");
        userService.updateProfile(alice.getId(), sameName);
        assertEquals("alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername());
        assertEquals("又改昵称", userMapper.selectById(alice.getId()).orElseThrow().getNickname());
    }

    @Test
    @DisplayName("格式不合规则 → 40001（与引导页 S3 同一套规则）")
    void invalidUsernameRejected() {
        User alice = seed("alice");
        for (String bad : new String[]{"ab", "小明明", "a b", "-abc"}) {
            User input = new User();
            input.setUsername(bad);
            BizException e = assertThrows(BizException.class, () -> userService.updateProfile(alice.getId(), input));
            assertEquals(40001, e.getCode(), "应拒绝: " + bad);
        }
        assertTrue(userMapper.selectById(alice.getId()).isPresent());
        assertEquals("alice", userMapper.selectById(alice.getId()).orElseThrow().getUsername());
    }
}
