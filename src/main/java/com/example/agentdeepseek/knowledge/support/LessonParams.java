package com.example.agentdeepseek.knowledge.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;

/**
 * params_json 解析工具（{@code [{"name":"x","value":"y"}]} → Map）。
 *
 * <p>抽成独立工具类的原因：检索排序器（{@link LessonRanker}）也要按「参数是否一致」打分，
 * 但排序器是独立组件、不该反向依赖 {@code LessonRecordService} 的实例字段（objectMapper）。
 * 两处共用同一份解析实现，避免「过滤用一套、打分用另一套」的口径漂移。</p>
 */
public final class LessonParams {

    private LessonParams() {
    }

    /**
     * 解析 params_json；非法 JSON / 空值一律按「无参数」返回空 Map（不抛异常，与旧行为一致）。
     */
    public static Map<String, String> parse(String paramsJson, ObjectMapper objectMapper) {
        Map<String, String> result = new HashMap<>();
        if (paramsJson == null || paramsJson.isBlank() || "[]".equals(paramsJson) || objectMapper == null) {
            return result;
        }
        try {
            JsonNode array = objectMapper.readTree(paramsJson);
            if (array != null && array.isArray()) {
                for (JsonNode node : array) {
                    String name = node.path("name").asText("");
                    String value = node.path("value").asText("");
                    if (!name.isEmpty()) {
                        result.put(name, value);
                    }
                }
            }
        } catch (Exception e) {
            // 解析失败按「无参数」处理——检索链路的姿态是「参数维度缺失就不过滤」，不能因脏数据报错
        }
        return result;
    }

    /**
     * 归一化 params JSON：校验格式、按 name 排序、value 截断 200。
     *
     * <p>自动捕获（解析器已按 name 排序）与手动记录（LLM 输入顺序不定）的格式必须统一，
     * 否则同坑跨通道算出的指纹不一致，去重会失效。非数组/非法 JSON 一律归为 "[]"。</p>
     */
    public static String normalize(String paramsJson, ObjectMapper objectMapper) {
        Map<String, String> map = parse(paramsJson, objectMapper);
        if (map.isEmpty()) {
            return "[]";
        }
        try {
            com.fasterxml.jackson.databind.node.ArrayNode arr = objectMapper.createArrayNode();
            map.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> {
                        com.fasterxml.jackson.databind.node.ObjectNode node = objectMapper.createObjectNode();
                        node.put("name", e.getKey());
                        String value = e.getValue();
                        node.put("value", value.length() > 200 ? value.substring(0, 200) : value);
                        arr.add(node);
                    });
            return objectMapper.writeValueAsString(arr);
        } catch (Exception e) {
            return "[]";
        }
    }
}
