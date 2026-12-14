package com.example.agentdeepseek.knowledge.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.example.agentdeepseek.knowledge.service.skill.SkillAssetService;
import com.example.agentdeepseek.knowledge.service.skill.SkillExportService;
import com.example.agentdeepseek.knowledge.service.skill.SkillImportService;
import com.example.agentdeepseek.knowledge.service.skill.SkillService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能管理 REST 控制器
 * 供前端查看和删除技能
 */
@Slf4j
@RestController
@RequestMapping("/api/skills")
@Tag(name = "技能管理", description = "Skill 技能的查看、创建、编辑、删除")
public class SkillController {

    /** 默认助手类型：`skill.agent_type` 为 NOT NULL 列，前端不传时用它兜底 */
    private static final String DEFAULT_AGENT_TYPE = "code_assistant";

    private final SkillService skillService;
    private final SkillAssetService skillAssetService;
    private final SkillExportService skillExportService;
    private final SkillImportService skillImportService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public SkillController(SkillService skillService, SkillAssetService skillAssetService,
                           SkillExportService skillExportService,
                           SkillImportService skillImportService,
                           org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
        this.skillService = skillService;
        this.skillAssetService = skillAssetService;
        this.skillExportService = skillExportService;
        this.skillImportService = skillImportService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping
    @Operation(summary = "获取技能列表")
    public ApiResponse<List<Skill>> listSkills(@RequestParam Long userId,
                                   @RequestParam(required = false) Long agentConfigId) {
        List<Skill> skills = skillService.listSkills(userId);
        if (agentConfigId != null) {
            skills = skills.stream()
                .filter(s -> s.getAgentConfigId() == null || s.getAgentConfigId().equals(agentConfigId))
                .collect(java.util.stream.Collectors.toList());
        }
        return ApiResponse.success(skills);
    }

    @PostMapping
    @Operation(summary = "创建技能")
    public ApiResponse<Skill> createSkill(@RequestBody Skill skill, HttpServletRequest request) {
        try {
            /*
             * 2026-12-05 修复：user_id 是 NOT NULL 列，但前端管理页不传（也不该知道）该字段，
             * 原实现直接读 body 里的 skill.getUserId() → NULL → INSERT 违反非空约束，
             * 表现为「创建技能 100% 失败」。与 UserController 保持一致：从登录态注入。
             */
            Long userId = (Long) request.getAttribute("userId");
            if (userId == null) {
                return ApiResponse.error(401, "未登录");
            }
            skill.setUserId(userId);
            Skill created = skillService.createSkill(
                skill.getName(), skill.getDescription(),
                skill.getToolNames(), skill.getInstructions(),
                skill.getTriggerWords(), skill.getUserId(),
                // agent_type 是 NOT NULL 列（schema 注释值 code_assistant），
                // 前端管理页不关心该内部字段，缺省时兜底为默认助手类型，否则插入直接违反非空约束
                StringUtils.hasText(skill.getAgentType()) ? skill.getAgentType() : DEFAULT_AGENT_TYPE);
            // 作用域：仅 agentConfigId > 0 才绑定到具体 Agent；0 / null 表示全局（保持 NULL）
            if (skill.getAgentConfigId() != null && skill.getAgentConfigId() > 0) {
                created.setAgentConfigId(skill.getAgentConfigId());
                jdbcTemplate.update("UPDATE skill SET agent_config_id = ? WHERE id = ?",
                        skill.getAgentConfigId(), created.getId());
            }
            return ApiResponse.success(created, "技能创建成功");
        } catch (Exception e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PutMapping("/{id}")
    @Operation(summary = "更新技能")
    public ApiResponse<Skill> updateSkill(@PathVariable Long id, @RequestBody Skill skill) {
        try {
            Skill updated = skillService.updateSkill(id, skill.getName(), skill.getDescription(),
                skill.getToolNames(), skill.getInstructions(), skill.getTriggerWords(), skill.getUserId());
            // 作用域（agent_config_id）不在 SkillMapper.update 的更新列内，这里沿用 createSkill 的补写方式。
            // 约定：agentConfigId > 0 → 绑定到该 Agent；= 0 → 改为全局（NULL）；传 null → 保持不变。
            Long agentConfigId = skill.getAgentConfigId();
            if (agentConfigId != null) {
                if (agentConfigId > 0) {
                    jdbcTemplate.update("UPDATE skill SET agent_config_id = ? WHERE id = ?", agentConfigId, id);
                    updated.setAgentConfigId(agentConfigId);
                } else {
                    jdbcTemplate.update("UPDATE skill SET agent_config_id = NULL WHERE id = ?", id);
                    updated.setAgentConfigId(null);
                }
            }
            return ApiResponse.success(updated, "技能更新成功");
        } catch (Exception e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /**
     * 查看某技能的附件目录与文件清单。
     *
     * <p>给前端「技能编辑页」用：显示技能目录在哪、已经放了哪些脚本/文档/素材，
     * 用户据此把自己的文件拖进去。技能附件是「放进去就生效」的——
     * 不经过上传接口，也不写数据库，所以这里每次都是实时扫盘的结果。</p>
     */
    @GetMapping("/{id}/assets")
    @Operation(summary = "查看技能附件目录", description = "返回技能目录路径与 scripts/references/assets 下的文件清单")
    public ApiResponse<Map<String, Object>> getSkillAssets(@PathVariable Long id) {
        try {
            SkillAssetService.AssetListing listing = skillAssetService.list(id);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("dir", listing.dir().toString().replace('\\', '/'));
            result.put("truncated", listing.truncated());
            List<Map<String, Object>> assets = new ArrayList<>();
            for (SkillAssetService.Asset asset : listing.assets()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("category", asset.category());
                item.put("relativePath", asset.relativePath());
                item.put("sizeBytes", asset.sizeBytes());
                item.put("sizeText", SkillAssetService.humanSize(asset.sizeBytes()));
                item.put("oversized", asset.oversized());
                assets.add(item);
            }
            result.put("assets", assets);
            return ApiResponse.success(result);
        } catch (Exception e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /**
     * 把技能导出成标准 Agent Skills 目录（{@code SKILL.md} + 附件子目录）。
     *
     * <p><b>为什么 slug 由前端传而不是服务端自动生成</b>：标准要求 frontmatter 的 {@code name}
     * 与目录名完全一致，而这个名字是用户之后长期要面对的东西——让用户自己起一个能看懂的
     * 英文名（如 {@code code-review}），比服务端强行生成 {@code skill-12} 更合理。
     * 合规性由 Service 统一校验，不合规直接 400 并给出具体原因。</p>
     */
    @PostMapping("/{id}/export")
    @Operation(summary = "导出技能为标准 SKILL.md 目录")
    public ApiResponse<Map<String, Object>> exportSkill(@PathVariable Long id,
                                                        @RequestBody(required = false) Map<String, Object> body) {
        try {
            String slug = body == null ? null : asText(body.get("slug"));
            String targetDir = body == null ? null : asText(body.get("targetDir"));
            Long userId = body == null ? null : asLong(body.get("userId"));

            SkillExportService.ExportResult result =
                    skillExportService.export(id, userId, slug, targetDir);

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("outputDir", result.outputDir());
            data.put("assetCount", result.assetCount());
            data.put("warnings", result.warnings());
            return ApiResponse.success(data, "导出成功");
        } catch (IllegalArgumentException e) {
            // slug 不合规 / 目录已存在 / 无权导出 —— 都是用户自己能修的，回 400
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.warn("导出技能失败: id={}", id, e);
            return ApiResponse.error(500, "导出失败：" + e.getMessage());
        }
    }

    /**
     * 从标准 Agent Skills 目录导入一个技能（{@code SKILL.md} + 附件）。
     *
     * <p><b>为什么 sourceDir 由前端传绝对路径而不是上传文件</b>：前后端同机运行
     * （Electron 桌面端），DirectoryPicker 选完目录后后端可以直接读盘，省掉一整套
     * multipart 上传与临时文件清理。这也和导出走的是同一条路径模型，往返对称。</p>
     */
    @PostMapping("/import")
    @Operation(summary = "从 SKILL.md 目录导入技能")
    public ApiResponse<Map<String, Object>> importSkill(@RequestBody(required = false) Map<String, Object> body) {
        try {
            String sourceDir = body == null ? null : asText(body.get("sourceDir"));
            Long userId = body == null ? null : asLong(body.get("userId"));
            if (userId == null) {
                return ApiResponse.error(400, "缺少 userId");
            }

            SkillImportService.ImportResult result = skillImportService.importFromDir(sourceDir, userId);

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("skillId", result.skillId());
            data.put("name", result.name());
            data.put("description", result.description());
            data.put("assetCount", result.assetCount());
            data.put("skippedAssets", result.skippedAssets());
            data.put("warnings", result.warnings());
            return ApiResponse.success(data, "导入成功");
        } catch (IllegalArgumentException e) {
            // 目录里没有 SKILL.md、frontmatter 坏了 —— 用户换个目录/改文件就能解决
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.warn("导入技能失败", e);
            return ApiResponse.error(500, "导入失败：" + e.getMessage());
        }
    }

    /** 取请求体里的字符串（Map 反序列化后类型不确定，统一转一次） */
    private String asText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** 取请求体里的数字（兼容数字与数字字符串） */
    private Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除技能")
    public ApiResponse<Void> deleteSkill(@PathVariable Long id, @RequestParam Long userId) {
        try {
            skillService.deleteSkill(id, userId);
            // 附件目录一并清理，与 skill 工具的 delete 行为保持一致；
            // 清理失败不影响删除结果（残留目录下次同 ID 创建时会被复用）
            skillAssetService.deleteSkillDir(id);
            return ApiResponse.success(null, "技能已删除");
        } catch (Exception e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }
}
