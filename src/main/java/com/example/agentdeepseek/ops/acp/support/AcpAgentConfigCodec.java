package com.example.agentdeepseek.ops.acp.support;

import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 方向 B 配置的 args / env JSON 编解码（无状态，纯函数）。
 *
 * <p>敏感值口径：{@link #parseEnvKeys(String)} 只回 key + secret 标记，**永不回 value**；
 * {@link #mergeEnv(String, List)} 里「同一 key 的 value 为空 = 保持原值」（照 mcp_server.headers 的做法）。</p>
 */
@Slf4j
public final class AcpAgentConfigCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AcpAgentConfigCodec() {
    }

    public static String toJsonArray(List<String> values) {
        ArrayNode arr = MAPPER.createArrayNode();
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.isBlank()) {
                    arr.add(v);
                }
            }
        }
        return arr.toString();
    }

    public static List<String> parseArgs(String json) {
        List<String> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            JsonNode n = MAPPER.readTree(json);
            if (n.isArray()) {
                n.forEach(x -> out.add(x.asText("")));
            }
        } catch (Exception e) {
            log.warn("[ACP] args JSON 解析失败: {}", e.getMessage());
        }
        return out;
    }

    /** 只回 key + 是否敏感（**没有 value**） */
    public static List<AcpAgentDtos.EnvKeyVO> parseEnvKeys(String json) {
        List<AcpAgentDtos.EnvKeyVO> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            JsonNode n = MAPPER.readTree(json);
            if (n.isArray()) {
                for (JsonNode e : n) {
                    out.add(new AcpAgentDtos.EnvKeyVO(e.path("key").asText(""), e.path("secret").asBoolean(false)));
                }
            }
        } catch (Exception e) {
            log.warn("[ACP] env JSON 解析失败: {}", e.getMessage());
        }
        return out;
    }

    /**
     * 合并环境变量：同一 key 的 value 为空 / null → 保持原值。返回完整 JSON。
     */
    public static String mergeEnv(String oldJson, List<AcpAgentDtos.EnvVar> incoming) {
        if (incoming == null) {
            return oldJson;
        }
        ObjectNode oldByKey = MAPPER.createObjectNode();
        if (oldJson != null && !oldJson.isBlank()) {
            try {
                JsonNode arr = MAPPER.readTree(oldJson);
                if (arr.isArray()) {
                    for (JsonNode e : arr) {
                        oldByKey.put(e.path("key").asText(""), e.path("value").asText(""));
                    }
                }
            } catch (Exception e) {
                log.warn("[ACP] 旧 env JSON 解析失败，按空处理: {}", e.getMessage());
            }
        }
        ArrayNode out = MAPPER.createArrayNode();
        for (AcpAgentDtos.EnvVar e : incoming) {
            if (e == null || e.getKey() == null || e.getKey().isBlank()) {
                continue;
            }
            String key = e.getKey().trim();
            String value = e.getValue();
            if (value == null || value.isEmpty()) {
                value = oldByKey.path(key).asText("");
            }
            ObjectNode node = MAPPER.createObjectNode();
            node.put("key", key);
            node.put("value", value);
            node.put("secret", e.isSecret());
            out.add(node);
        }
        return out.toString();
    }

    /** 命令摘要（command + 前 3 个参数，最多 120 字符） */
    public static String summary(String command, List<String> args) {
        StringBuilder sb = new StringBuilder(command == null ? "" : command);
        if (args != null) {
            for (int i = 0; i < Math.min(args.size(), 3); i++) {
                sb.append(' ').append(args.get(i));
            }
        }
        String s = sb.toString();
        return s.length() <= 120 ? s : s.substring(0, 120) + "…";
    }

    /** 取 env JSON 里某 key 的 value（spawn 时用；仅内存，不落日志） */
    public static java.util.Map<String, String> parseEnvValues(String json) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            JsonNode n = MAPPER.readTree(json);
            if (n.isArray()) {
                for (JsonNode e : n) {
                    String key = e.path("key").asText("");
                    if (!key.isBlank()) {
                        out.put(key, e.path("value").asText(""));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[ACP] env JSON 解析失败: {}", e.getMessage());
        }
        return out;
    }
}
