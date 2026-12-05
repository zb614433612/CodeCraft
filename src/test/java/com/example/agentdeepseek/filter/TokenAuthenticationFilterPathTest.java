package com.example.agentdeepseek.filter;

/**
 * TokenAuthenticationFilter 白名单匹配 — 自检程序
 *
 * <p>覆盖点：①技能接口已从白名单移除（含全部子路径）；②路径段边界匹配
 * （不会误放行 {@code /api/user/login-logs}）；③{@code ..} 构造无法绕过；
 * ④图片 / 文档 / 登录等确有必要的白名单仍然生效。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.filter.TokenAuthenticationFilterPathTest}</p>
 */
public class TokenAuthenticationFilterPathTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        System.out.println("═══════════════════════════════════════════");
        System.out.println("  认证白名单匹配 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        // ===== ① 技能接口必须恢复鉴权（本次修复的核心） =====
        test("T1 /api/skills 不再放行", () -> assertExcluded("/api/skills", false));
        test("T2 /api/skills/1 不再放行", () -> assertExcluded("/api/skills/1", false));
        test("T3 /api/skills/1/export 不再放行", () -> assertExcluded("/api/skills/1/export", false));
        test("T4 /api/skills/import 不再放行", () -> assertExcluded("/api/skills/import", false));
        test("T5 形似路径 /api/skills-admin 不放行", () -> assertExcluded("/api/skills-admin", false));

        // ===== ② 登录接口仍放行，且不按子串扩散 =====
        test("T6 /api/user/login 放行", () -> assertExcluded("/api/user/login", true));
        test("T7 /api/user/random-code 放行", () -> assertExcluded("/api/user/random-code", true));
        test("T8 /api/user/login-logs 不放行（段边界）", () -> assertExcluded("/api/user/login-logs", false));
        test("T9 /api/user/loginx 不放行", () -> assertExcluded("/api/user/loginx", false));

        // ===== ③ 路径规范化：.. 不能绕过 =====
        test("T10 /api/user/login/../admin/users 不放行", () -> assertExcluded("/api/user/login/../admin/users", false));
        test("T11 /api//user/./login 仍识别为登录（冗余段规范化）", () -> assertExcluded("/api//user/./login", true));

        // ===== ④ 确有必要的白名单仍生效 =====
        test("T12 头像图片放行", () -> assertExcluded("/api/avatar/file/a.png", true));
        test("T13 背景图放行", () -> assertExcluded("/api/appearance/file/bg.jpg", true));
        test("T14 P2P 文件放行（transferId 鉴权）", () -> assertExcluded("/api/p2p/file/peer1/tid-1", true));
        test("T15 Swagger UI 放行", () -> assertExcluded("/swagger-ui/index.html", true));
        test("T16 /api-docs 放行", () -> assertExcluded("/api-docs/swagger-config", true));
        test("T17 /v3/api-docs 放行", () -> assertExcluded("/v3/api-docs", true));

        // ===== ⑤ 普通业务接口一律要求鉴权 =====
        test("T18 /api/users 不放行", () -> assertExcluded("/api/users", false));
        test("T19 /api/conversations 不放行", () -> assertExcluded("/api/conversations", false));
        test("T20 /api/p2p/peer/list 不放行（非文件白名单）", () -> assertExcluded("/api/p2p/peer/list", false));

        // ===== ⑥ 规范化函数本身 =====
        test("T21 normalizePath 处理 ..", () -> {
            assertEquals("/api/admin", TokenAuthenticationFilter.normalizePath("/api/user/../admin"));
        });
        test("T22 normalizePath 处理 . 与空段", () -> {
            assertEquals("/api/user/login", TokenAuthenticationFilter.normalizePath("//api//user/./login"));
        });
        /*
         * 2026-12-05 补：无法回退的开头 .. 不能静默丢弃。
         * 旧实现丢弃后会把 /../../api/user/login 折叠成 /api/user/login，反而命中登录白名单；
         * 现在遇到无法回退的 .. 直接返回原路径（含 ..），任何白名单条目都不会命中。
         */
        test("T23 normalizePath 无法回退的 .. 返回原路径", () -> {
            assertEquals("/../../api/user/login",
                    TokenAuthenticationFilter.normalizePath("/../../api/user/login"));
        });
        test("T24 开头 .. 构造不能命中登录白名单", () -> assertExcluded("/../../api/user/login", false));

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 迷你断言 ====================

    static void assertExcluded(String uri, boolean expected) {
        boolean actual = TokenAuthenticationFilter.isExcludedPath(uri);
        if (actual != expected) {
            throw new AssertionError("路径 " + uri + " 期望 " + (expected ? "放行" : "拦截")
                    + "，实际 " + (actual ? "放行" : "拦截"));
        }
    }

    static void assertEquals(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("期望 " + expected + "，实际 " + actual);
        }
    }

    static void test(String name, ThrowingRunnable body) {
        try {
            body.run();
            passed++;
            System.out.println("  [OK] " + name);
        } catch (AssertionError e) {
            failed++;
            System.out.println("  [FAIL] " + name + " — " + e.getMessage());
        } catch (Exception e) {
            failed++;
            System.out.println("  [FAIL] " + name + " — 异常: " + e);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
