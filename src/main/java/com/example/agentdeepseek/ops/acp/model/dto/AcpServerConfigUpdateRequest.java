package com.example.agentdeepseek.ops.acp.model.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 方向 A 配置保存入参（A-2）。
 *
 * <p>{@code riskAcknowledged}：开启对外提供、或把白名单切到 {@code ALL} 时必须为 true
 * （FA1 / FA2 的二次确认），否则 400。</p>
 */
@Data
public class AcpServerConfigUpdateRequest {

    private Boolean enabled;

    /** READONLY_SET / SPECIFIED / ALL；null 表示不改 */
    private String whitelistMode;

    private List<String> toolWhitelist = new ArrayList<>();

    private List<String> allowedDirs = new ArrayList<>();

    /** manual / readonly；null 表示不改 */
    private String permissionMode;

    /** 二次确认勾选（开启 / 全部开放时必填 true） */
    private Boolean riskAcknowledged;
}
