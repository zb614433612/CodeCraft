package com.example.agentdeepseek.tool.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 任务清单 → 结构化 JSON（工具输出尾部 {@code ---TASK_JSON---} 段落）。
 *
 * <p><b>为什么要抽成公共类</b>：任务工具（create / list / complete）和搭车式进度更新
 * 都要产出这份 JSON，前端靠它刷新任务面板、还原历史进度。两处各写一遍，
 * 字段名/大小写迟早会漂移——前端解析失败的表现是「面板不刷新」或「进度倒退」，
 * 排查成本极高。统一在这里生成，格式永远一致。</p>
 *
 * <p>字段约定（前端 {@code toTaskItems} 依赖）：[id, description, status(小写),
 * priority(大写), group(非空才带), depends_on(非空才带)]。</p>
 */
@Component
public class TaskListJson {

    private final ObjectMapper objectMapper;

    public TaskListJson(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 空清单返回 null（调用方不该输出一个空的 JSON 段） */
    public String toJson(List<TaskItem> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return null;
        }
        try {
            ArrayNode arr = objectMapper.createArrayNode();
            for (TaskItem t : tasks) {
                ObjectNode node = objectMapper.createObjectNode();
                node.put("id", t.id);
                node.put("description", t.description);
                // 小写：前端 normalizeStatus 认 completed / in_progress / doing 等写法
                node.put("status", t.status.name().toLowerCase());
                node.put("priority", t.priority.name());
                if (!t.group.isEmpty()) {
                    node.put("group", t.group);
                }
                if (!t.dependsOn.isEmpty()) {
                    ArrayNode deps = objectMapper.createArrayNode();
                    for (String dep : t.dependsOn) {
                        deps.add(dep);
                    }
                    node.set("depends_on", deps);
                }
                arr.add(node);
            }
            return objectMapper.writeValueAsString(arr);
        } catch (Exception e) {
            return null;
        }
    }
}
