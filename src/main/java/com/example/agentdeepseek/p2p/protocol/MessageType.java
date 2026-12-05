package com.example.agentdeepseek.p2p.protocol;

/**
 * P2P 消息类型枚举
 */
public enum MessageType {

    /** 心跳消息 */
    HEARTBEAT((byte) 0x00),

    /** 握手消息（HELLO / HELLO_ACK） */
    HANDSHAKE((byte) 0x01),

    /** 文件传输 */
    FILE_TRANSFER((byte) 0x02),

    /** 即时聊天消息 */
    CHAT_MESSAGE((byte) 0x03),

    /** 代码片段同步 */
    CODE_SYNC((byte) 0x04),

    /** 远程命令执行 */
    REMOTE_SHELL((byte) 0x05),

    /** 快照分享 */
    SNAPSHOT_SHARE((byte) 0x06),

    /** 断开通知（主动断开前告知对方取消重连） */
    DISCONNECT_NOTIFY((byte) 0x07),

    /** Agent 授权 */
    AGENT_AUTH_GRANT((byte) 0x08),

    /** 取消 Agent 授权 */
    AGENT_AUTH_CANCEL((byte) 0x09),

    /** 调用 Agent */
    AGENT_INVOKE((byte) 0x0A),

    /** Agent 返回结果 */
    AGENT_RESPONSE((byte) 0x0B),

    /**
     * 连接认证请求（携带设备 ID / 公钥 / 随机数 / 可选签名）。
     *
     * <p>未认证连接**只允许**本类型帧，其余一律断开——这是「连上什么都做不了」的强制点。</p>
     */
    CONNECT_REQUEST((byte) 0x0C),

    /** 连接认证挑战（服务端下发随机数，双方据此计算核对短码与签名内容） */
    AUTH_CHALLENGE((byte) 0x0D),

    /** 连接认证结果（accepted / rejected） */
    CONNECT_RESULT((byte) 0x0E);

    private final byte code;

    MessageType(byte code) {
        this.code = code;
    }

    public byte getCode() {
        return code;
    }

    /**
     * 根据字节码查找对应的消息类型
     */
    public static MessageType fromCode(byte code) {
        for (MessageType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown message type code: 0x" + Integer.toHexString(code & 0xFF));
    }
}
