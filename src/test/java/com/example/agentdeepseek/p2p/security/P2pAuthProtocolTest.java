package com.example.agentdeepseek.p2p.security;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;

/**
 * P2P 连接认证协议 — 自检程序
 *
 * <p>覆盖点：①短码双方算出同一个值（防中间人的核心）；②签名/验签（防冒充已授权设备）；
 * ③公钥编解码往返；④指纹归一化。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.p2p.security.P2pAuthProtocolTest}</p>
 */
public class P2pAuthProtocolTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();

        String fpA = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99";
        String fpB = "99:88:77:66:55:44:33:22:11:00:FF:EE:DD:CC:BB:AA";
        String nonceA = P2pAuthProtocol.generateNonce();
        String nonceB = P2pAuthProtocol.generateNonce();

        System.out.println("═══════════════════════════════════════════");
        System.out.println("  P2P 连接认证协议 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        // ===== ① 短码 =====
        test("T1 双方视角参数顺序相反，短码必须一致", () -> {
            String clientView = P2pAuthProtocol.shortCode(fpA, fpB, nonceA, nonceB);
            String serverView = P2pAuthProtocol.shortCode(fpB, fpA, nonceB, nonceA);
            assertEquals(clientView, serverView);
        });
        test("T2 短码为 6 位数字", () -> {
            String code = P2pAuthProtocol.shortCode(fpA, fpB, nonceA, nonceB);
            assertTrue(code.matches("\\d{6}"), "实际: " + code);
        });
        test("T3 指纹大小写/冒号不影响结果", () -> {
            String a = P2pAuthProtocol.shortCode(fpA, fpB, nonceA, nonceB);
            String b = P2pAuthProtocol.shortCode(fpA.replace(":", "").toLowerCase(),
                    fpB.replace(":", "").toLowerCase(), nonceA, nonceB);
            assertEquals(a, b);
        });
        test("T4 随机数不同则短码大概率不同（防重放）", () -> {
            String a = P2pAuthProtocol.shortCode(fpA, fpB, nonceA, nonceB);
            String b = P2pAuthProtocol.shortCode(fpA, fpB, P2pAuthProtocol.generateNonce(), nonceB);
            // 1/1,000,000 的碰撞概率，测试里视为不同
            assertTrue(!a.equals(b), "不同随机数不应得到同一短码");
        });

        // ===== ② 签名 / 验签 =====
        test("T5 正确签名验签通过", () -> {
            String payload = P2pAuthProtocol.signingPayload(nonceA, nonceB);
            String signature = P2pAuthProtocol.sign(payload, keyPair.getPrivate());
            assertTrue(P2pAuthProtocol.verify(payload, signature, keyPair.getPublic()), "合法签名应通过");
        });
        test("T6 篡改内容验签失败", () -> {
            String payload = P2pAuthProtocol.signingPayload(nonceA, nonceB);
            String signature = P2pAuthProtocol.sign(payload, keyPair.getPrivate());
            assertTrue(!P2pAuthProtocol.verify(payload + "x", signature, keyPair.getPublic()), "篡改后必须失败");
        });
        test("T7 换一把公钥验签失败（防冒充）", () -> {
            KeyPair other = KeyPairGenerator.getInstance("RSA").generateKeyPair();
            String payload = P2pAuthProtocol.signingPayload(nonceA, nonceB);
            String signature = P2pAuthProtocol.sign(payload, keyPair.getPrivate());
            assertTrue(!P2pAuthProtocol.verify(payload, signature, other.getPublic()), "他人公钥必须验不过");
        });
        test("T8 空签名/非法签名不抛异常且失败", () -> {
            assertTrue(!P2pAuthProtocol.verify("data", "", keyPair.getPublic()), "空签名应失败");
            assertTrue(!P2pAuthProtocol.verify("data", "not-base64!!", keyPair.getPublic()), "非法签名应失败");
            assertTrue(!P2pAuthProtocol.verify("data", "AAAA", null), "空公钥应失败");
        });

        // ===== ③ 公钥编解码 =====
        test("T9 公钥编解码往返一致", () -> {
            String encoded = P2pAuthProtocol.encodePublicKey(keyPair.getPublic());
            PublicKey decoded = P2pAuthProtocol.decodePublicKey(encoded);
            assertTrue(decoded.equals(keyPair.getPublic()), "解码后的公钥应与原公钥相等");
        });
        test("T10 非法公钥字符串抛异常（由调用方拒绝连接）", () -> {
            try {
                P2pAuthProtocol.decodePublicKey("not-a-key");
                throw new AssertionError("应抛异常");
            } catch (java.security.GeneralSecurityException expected) {
                // 预期
            }
        });

        // ===== ④ 指纹与随机数 =====
        test("T11 指纹归一化去冒号转小写", () -> {
            assertEquals("aabbcc", P2pAuthProtocol.normalizeFingerprint("AA:BB:CC"));
        });
        test("T12 随机数长度为 32 字节 Base64（44 字符）", () -> {
            String nonce = P2pAuthProtocol.generateNonce();
            assertEquals(44, nonce.length());
        });
        test("T13 两次随机数不同", () -> {
            assertTrue(!P2pAuthProtocol.generateNonce().equals(P2pAuthProtocol.generateNonce()), "随机数不可重复");
        });

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 迷你断言 ====================

    static void assertEquals(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("期望 [" + expected + "]，实际 [" + actual + "]");
        }
    }

    static void assertEquals(int expected, int actual) {
        if (expected != actual) {
            throw new AssertionError("期望 [" + expected + "]，实际 [" + actual + "]");
        }
    }

    static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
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
