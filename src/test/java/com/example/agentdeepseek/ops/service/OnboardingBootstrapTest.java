package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.model.vo.BootstrapAccountVO;
import com.example.agentdeepseek.ops.service.impl.OnboardingServiceImpl;
import com.example.agentdeepseek.ops.support.AvatarStore;
import com.example.agentdeepseek.ops.support.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引导期建号（{@code bootstrapAccount}）的拒绝矩阵与成功路径测试。
 *
 * <p>拒绝条件优先级：{@code 40901 已存在管理员} → {@code 40001 用户名/密码不合规则} →
 * {@code 40902 用户名已被占用}（含仅大小写不同）。40901 与 40902 必须分开：
 * 前端对 40901 重算快照、对 40902 只改个用户名重试，走错分支会卡死。</p>
 */
class OnboardingBootstrapTest {

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
            String name = method.getName();
            if ("toString".equals(name)) {
                return type.getSimpleName() + "$Stub";
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(p);
            }
            if ("equals".equals(name)) {
                return p == args[0];
            }
            Object result = handler.apply(name, args == null ? new Object[0] : args);
            if (result != null) {
                return result;
            }
            Class<?> rt = method.getReturnType();
            if (rt == int.class) {
                return 0;
            }
            if (rt == long.class) {
                return 0L;
            }
            if (rt == boolean.class) {
                return false;
            }
            return null;
        });
    }

    private static PlatformTransactionManager noopTxManager() {
        return proxy(PlatformTransactionManager.class, (name, args) -> {
            if ("getTransaction".equals(name)) {
                return new SimpleTransactionStatus();
            }
            return null;
        });
    }

    /** 建号场景的桩：readyAdmins / 同名命中数可配，insert 记录插入的用户并回填主键 */
    private static final class Stub {
        int readyAdmins;
        int sameNameCount;
        final List<User> inserted = new ArrayList<>();
        final AtomicInteger seq = new AtomicInteger(1);

        OnboardingServiceImpl service() {
            UserMapper mapper = proxy(UserMapper.class, (name, args) -> switch (name) {
                case "countReadyAdmins" -> readyAdmins;
                case "countByUsernameIgnoreCase" -> sameNameCount;
                case "insert" -> {
                    User u = (User) args[0];
                    u.setId((long) seq.getAndIncrement());
                    inserted.add(u);
                    yield 1;
                }
                default -> null;
            });
            ProviderConfigService providers = proxy(ProviderConfigService.class,
                    (name, args) -> "listEnabled".equals(name) ? List.of() : null);
            TokenAuthenticator authenticator = proxy(TokenAuthenticator.class, (name, args) -> null);
            AvatarStore avatarStore = new AvatarStore("target/test-avatars-bootstrap");
            return new OnboardingServiceImpl(mapper, new FakeConfig(), providers, avatarStore, authenticator,
                    noopTxManager());
        }
    }

    private static final class FakeConfig implements ConfigService {
        final Map<String, String> values = new HashMap<>();

        @Override
        public String getValue(String key) {
            return values.get(key);
        }

        @Override
        public void setValue(String key, String value) {
            values.put(key, value);
        }
    }

    @Test
    @DisplayName("已有可用管理员 → 40901（唯一拒绝条件）")
    void rejectsWhenAdminExists() {
        Stub stub = new Stub();
        stub.readyAdmins = 1;
        OnboardingServiceImpl service = stub.service();

        BizException e = assertThrows(BizException.class,
                () -> service.bootstrapAccount("alice", "abcd1234", null));
        assertEquals(40901, e.getCode());
        assertTrue(stub.inserted.isEmpty(), "被拒绝时不得插库");
    }

    @Test
    @DisplayName("用户名不合规则（2 位 / 含中文 / 含空格）→ 40001")
    void rejectsBadUsername() {
        for (String bad : new String[]{"ab", "小明明", "al ice", "1", "-abc"}) {
            Stub stub = new Stub();
            BizException e = assertThrows(BizException.class,
                    () -> stub.service().bootstrapAccount(bad, "abcd1234", null), "应拒绝: " + bad);
            assertEquals(40001, e.getCode(), "用户名: " + bad);
            assertTrue(stub.inserted.isEmpty());
        }
    }

    @Test
    @DisplayName("密码不合规则（7 位 / 纯字母 / 含空格 / 等于用户名）→ 40001")
    void rejectsBadPassword() {
        String[] bad = {"abc1234", "abcdefgh", "abcd 1234", "alice123"};
        for (String pwd : bad) {
            Stub stub = new Stub();
            BizException e = assertThrows(BizException.class,
                    () -> stub.service().bootstrapAccount("alice123", pwd, null), "应拒绝: " + pwd);
            assertEquals(40001, e.getCode(), "密码: " + pwd);
            assertTrue(stub.inserted.isEmpty());
        }
    }

    @Test
    @DisplayName("用户名已被占用（含仅大小写不同）→ 40902，且不得误报 40901")
    void rejectsDuplicateUsername() {
        Stub stub = new Stub();
        stub.sameNameCount = 1;

        BizException e = assertThrows(BizException.class,
                () -> stub.service().bootstrapAccount("Alice", "abcd1234", null));
        assertEquals(40902, e.getCode());
        assertTrue(stub.inserted.isEmpty());
    }

    @Test
    @DisplayName("成功：role/status/nickname 服务端强制，保留用户输入大小写，响应不含 token/password")
    void createsAdmin() {
        Stub stub = new Stub();
        OnboardingServiceImpl service = stub.service();

        BootstrapAccountVO vo = service.bootstrapAccount("  Alice  ", "abcd1234", null);

        assertNotNull(vo.getUserId(), "应回填主键");
        assertEquals("Alice", vo.getUsername(), "保留用户输入的大小写");
        assertEquals("Alice", vo.getNickname(), "nickname = username（服务端强制）");
        assertEquals("admin", vo.getRole());
        assertNull(vo.getAvatar(), "未传头像时为 null");

        assertEquals(1, stub.inserted.size());
        User inserted = stub.inserted.get(0);
        assertEquals("Alice", inserted.getUsername());
        assertEquals("admin", inserted.getRole(), "role 由服务端强制（客户端无法影响）");
        assertEquals(1, inserted.getStatus());
        assertNotNull(inserted.getPassword());
        assertEquals(32, inserted.getPassword().length(), "密码应为 MD5(32 位) 存库");
        assertTrue(!inserted.getPassword().contains("abcd1234"), "库里不得存明文");
    }

    @Test
    @DisplayName("头像不合规 → 40002，且不插库；合规则随建号落盘并回填 avatar URL")
    void avatarHandling() {
        Stub stub = new Stub();
        OnboardingServiceImpl service = stub.service();

        MockMultipartFile bad = new MockMultipartFile("avatar", "a.txt", "text/plain", "hello".getBytes());
        BizException e = assertThrows(BizException.class,
                () -> service.bootstrapAccount("alice", "abcd1234", bad));
        assertEquals(40002, e.getCode(), "头像不合规应当报 40002");
        assertTrue(stub.inserted.isEmpty(), "头像不合规时不得插库");

        MockMultipartFile good = new MockMultipartFile("avatar", "a.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0});
        BootstrapAccountVO vo = service.bootstrapAccount("alice", "abcd1234", good);
        assertNotNull(vo.getAvatar(), "带合格头像时应当回填 avatar URL");
        assertTrue(vo.getAvatar().startsWith("/api/avatar/file/"), "avatar 应为 /api/avatar/file/ 前缀");
        assertEquals(1, stub.inserted.size());
        assertEquals(vo.getAvatar(), stub.inserted.get(0).getAvatar(), "avatar 需一并写入 sys_user");
    }

    @Test
    @DisplayName("并发建号：两线程同时提交 → 恰好 1 条 admin，另一个拿 40901")
    void concurrentBootstrapCreatesExactlyOneAdmin() throws Exception {
        // countReadyAdmins 跟着已插入数走：第二个线程进锁后再算就是 1 → 40901
        List<User> inserted = new ArrayList<>();
        AtomicInteger seq = new AtomicInteger(1);
        UserMapper mapper = proxy(UserMapper.class, (name, args) -> switch (name) {
            case "countReadyAdmins" -> inserted.size();
            case "countByUsernameIgnoreCase" -> 0;
            case "insert" -> {
                User u = (User) args[0];
                u.setId((long) seq.getAndIncrement());
                inserted.add(u);
                yield 1;
            }
            default -> null;
        });
        ProviderConfigService providers = proxy(ProviderConfigService.class,
                (name, args) -> "listEnabled".equals(name) ? List.of() : null);
        TokenAuthenticator authenticator = proxy(TokenAuthenticator.class, (name, args) -> null);
        AvatarStore avatarStore = new AvatarStore("target/test-avatars-bootstrap");
        OnboardingServiceImpl service = new OnboardingServiceImpl(mapper, new FakeConfig(), providers,
                avatarStore, authenticator, noopTxManager());

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicReference<String> unexpected = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 2; i++) {
                final String name = "admin" + i;
                pool.submit(() -> {
                    try {
                        start.await(2, TimeUnit.SECONDS);
                        service.bootstrapAccount(name, "abcd1234", null);
                        success.incrementAndGet();
                    } catch (BizException biz) {
                        if (biz.getCode() == 40901) {
                            rejected.incrementAndGet();
                        } else {
                            unexpected.set("意外的业务码: " + biz.getCode() + " " + biz.getMessage());
                        }
                    } catch (Exception ex) {
                        unexpected.set(ex.getClass().getSimpleName() + ": " + ex.getMessage());
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS), "两线程应在超时前结束");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(null, unexpected.get(), "不应出现意外异常：" + unexpected.get());
        assertEquals(1, inserted.size(), "并发下恰好建出 1 条管理员");
        assertEquals(1, success.get(), "恰好一个成功");
        assertEquals(1, rejected.get(), "另一个应被 40901 拒绝");
    }
}
