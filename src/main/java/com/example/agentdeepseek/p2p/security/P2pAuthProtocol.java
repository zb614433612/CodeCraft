package com.example.agentdeepseek.p2p.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * P2P 连接认证的纯逻辑工具：核对短码、签名/验签、公钥编解码。
 *
 * <p><b>信任模型（人工确认 + 私钥签名）</b>：</p>
 * <ul>
 *   <li><b>首次连接</b>：任何设备都能连上并发起认证请求，但服务端不放行业务帧；
 *       本机用户核对「双方算出同一个 6 位短码」后手动确认，设备公钥才写入信任表。</li>
 *   <li><b>短码为什么能防中间人</b>：短码由「双方证书指纹 + 双方随机数」共同算出。
 *       中间人没有两边的私钥、也无法控制双方随机数，因此无法让两端算出相同短码。</li>
 *   <li><b>已授权设备为什么冒充不了</b>：每次连接用私钥对「客户端随机数:服务端随机数」
 *       签名，服务端用信任表里保存的公钥验签。攻击者没有私钥，签不出名。</li>
 * </ul>
 */
public final class P2pAuthProtocol {

    public static final String SIGN_ALGORITHM = "SHA256withRSA";
    public static final String KEY_ALGORITHM = "RSA";

    private P2pAuthProtocol() {
    }

    /** 生成 32 字节安全随机数（Base64） */
    public static String generateNonce() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * 计算 6 位核对短码。
     *
     * <p>指纹与随机数都先排序再拼接，保证「客户端算」与「服务端算」得到同一结果
     * ——双方视角的参数顺序是相反的。</p>
     */
    public static String shortCode(String fingerprintA, String fingerprintB, String nonceA, String nonceB) {
        String fp1 = normalizeFingerprint(fingerprintA);
        String fp2 = normalizeFingerprint(fingerprintB);
        boolean fpFirst = fp1.compareTo(fp2) <= 0;
        String fLow = fpFirst ? fp1 : fp2;
        String fHigh = fpFirst ? fp2 : fp1;
        boolean nonceFirst = nonceA.compareTo(nonceB) <= 0;
        String nLow = nonceFirst ? nonceA : nonceB;
        String nHigh = nonceFirst ? nonceB : nonceA;

        byte[] digest = sha256(fLow + ":" + fHigh + ":" + nLow + ":" + nHigh);
        int num = ((digest[0] & 0xFF) << 16) | ((digest[1] & 0xFF) << 8) | (digest[2] & 0xFF);
        return String.format("%06d", num % 1_000_000);
    }

    /** 待签名内容：顺序固定为「客户端随机数:服务端随机数」 */
    public static String signingPayload(String clientNonce, String serverNonce) {
        return clientNonce + ":" + serverNonce;
    }

    /** 用私钥签名（Base64） */
    public static String sign(String data, PrivateKey privateKey) throws GeneralSecurityException {
        Signature sig = Signature.getInstance(SIGN_ALGORITHM);
        sig.initSign(privateKey);
        sig.update(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(sig.sign());
    }

    /** 用公钥验签；任何异常一律视为「验签不通过」，不向上抛 */
    public static boolean verify(String data, String signatureBase64, PublicKey publicKey) {
        if (signatureBase64 == null || signatureBase64.isBlank() || publicKey == null) {
            return false;
        }
        try {
            Signature sig = Signature.getInstance(SIGN_ALGORITHM);
            sig.initVerify(publicKey);
            sig.update(data.getBytes(StandardCharsets.UTF_8));
            return sig.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            return false;
        }
    }

    /** 公钥 → Base64（X.509 编码，随连接请求传输） */
    public static String encodePublicKey(PublicKey publicKey) {
        return Base64.getEncoder().encodeToString(publicKey.getEncoded());
    }

    public static PublicKey decodePublicKey(String base64) throws GeneralSecurityException {
        try {
            byte[] der = Base64.getDecoder().decode(base64);
            return KeyFactory.getInstance(KEY_ALGORITHM).generatePublic(new X509EncodedKeySpec(der));
        } catch (IllegalArgumentException e) {
            // Base64 解码非法时抛的是非受检异常，统一包装成 GeneralSecurityException，
            // 让调用方（拒绝连接分支）只需要处理一种异常类型
            throw new GeneralSecurityException("公钥 Base64 非法", e);
        }
    }

    /** 指纹归一化：去冒号、去空白、转小写 */
    public static String normalizeFingerprint(String fingerprint) {
        return fingerprint == null ? "" : fingerprint.replace(":", "").trim().toLowerCase();
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
