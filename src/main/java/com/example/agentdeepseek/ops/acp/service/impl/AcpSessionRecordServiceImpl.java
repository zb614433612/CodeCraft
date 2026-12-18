package com.example.agentdeepseek.ops.acp.service.impl;

import com.example.agentdeepseek.ops.acp.mapper.AcpSessionRecordMapper;
import com.example.agentdeepseek.ops.acp.model.entity.AcpSessionRecord;
import com.example.agentdeepseek.ops.acp.model.vo.AcpSessionRecordVO;
import com.example.agentdeepseek.ops.acp.service.AcpSessionRecordService;
import com.example.agentdeepseek.ops.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 方向 A 会话记录实现。
 */
@Slf4j
@Service
public class AcpSessionRecordServiceImpl implements AcpSessionRecordService {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_DISCONNECTED = "DISCONNECTED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    /** 启动修复文案（ARCH-3 ①） */
    public static final String REASON_APP_RESTARTED = "应用已重启，会话未正常结束";

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AcpSessionRecordMapper mapper;
    private final ConfigService configService;

    public AcpSessionRecordServiceImpl(AcpSessionRecordMapper mapper, ConfigService configService) {
        this.mapper = mapper;
        this.configService = configService;
    }

    @Override
    @Transactional
    public void recordStart(String sessionKey, String clientName, String clientVersion,
                            String protocolVersion, String workDir, Long conversationId) {
        AcpSessionRecord record = new AcpSessionRecord();
        record.setSessionKey(sessionKey);
        record.setClientName(clientName);
        record.setClientVersion(clientVersion);
        record.setProtocolVersion(protocolVersion);
        record.setWorkDir(workDir);
        record.setMessageCount(0);
        record.setToolCallCount(0);
        record.setResultStatus(STATUS_RUNNING);
        record.setConversationId(conversationId);
        record.setStartedAt(LocalDateTime.now());
        mapper.insert(record);
    }

    @Override
    @Transactional
    public void updateCounts(String sessionKey, int messageCount, int toolCallCount) {
        AcpSessionRecord patch = new AcpSessionRecord();
        patch.setSessionKey(sessionKey);
        patch.setMessageCount(messageCount);
        patch.setToolCallCount(toolCallCount);
        mapper.updateResult(patch);
    }

    @Override
    @Transactional
    public void recordEnd(String sessionKey, String resultStatus, String resultReason,
                          Integer messageCount, Integer toolCallCount) {
        AcpSessionRecord patch = new AcpSessionRecord();
        patch.setSessionKey(sessionKey);
        patch.setResultStatus(resultStatus);
        patch.setResultReason(resultReason);
        patch.setMessageCount(messageCount);
        patch.setToolCallCount(toolCallCount);
        patch.setEndedAt(LocalDateTime.now());
        int updated = mapper.updateResult(patch);
        if (updated == 0) {
            log.warn("[ACP] 落终态时未命中记录: sessionKey={}", sessionKey);
        }
    }

    @Override
    public List<AcpSessionRecordVO> listRecent(int limit) {
        int safeLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        List<AcpSessionRecordVO> out = new ArrayList<>();
        for (AcpSessionRecord r : mapper.selectRecent(safeLimit)) {
            out.add(toVO(r));
        }
        return out;
    }

    @Override
    @Transactional
    public int clearAll() {
        int deleted = mapper.deleteAll();
        log.info("[ACP] 已清空 ACP 会话记录: {} 条", deleted);
        return deleted;
    }

    @Override
    public int countActive() {
        return mapper.countByStatus(STATUS_RUNNING);
    }

    @Override
    @Transactional
    public int repairOnStartup() {
        int fixed = 0;
        for (AcpSessionRecord r : mapper.selectByStatus(STATUS_RUNNING)) {
            AcpSessionRecord patch = new AcpSessionRecord();
            patch.setSessionKey(r.getSessionKey());
            patch.setResultStatus(STATUS_FAILED);
            patch.setResultReason(REASON_APP_RESTARTED);
            patch.setEndedAt(LocalDateTime.now());
            fixed += mapper.updateResult(patch);
        }
        if (fixed > 0) {
            log.info("[ACP] 启动修复：{} 条遗留 RUNNING 会话记录已置 FAILED", fixed);
        }
        return fixed;
    }

    @Override
    @Transactional
    public int trimByRetention() {
        int max = readInt(AcpServerConfigServiceImpl.KEY_RETENTION_MAX,
                AcpServerConfigServiceImpl.DEFAULT_RETENTION_MAX);
        int days = readInt(AcpServerConfigServiceImpl.KEY_RETENTION_DAYS,
                AcpServerConfigServiceImpl.DEFAULT_RETENTION_DAYS);
        int deleted = 0;
        if (days > 0) {
            deleted += mapper.deleteOlderThan(LocalDateTime.now().minusDays(days));
        }
        if (max > 0 && mapper.countAll() > max) {
            deleted += mapper.deleteBeyondKeep(max);
        }
        if (deleted > 0) {
            log.info("[ACP] 会话记录保留期裁剪：删除 {} 条（retention-max={}, retention-days={}）",
                    deleted, max, days);
        }
        return deleted;
    }

    private int readInt(String key, int defaultValue) {
        String raw = configService.getValue(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static AcpSessionRecordVO toVO(AcpSessionRecord r) {
        AcpSessionRecordVO vo = new AcpSessionRecordVO();
        vo.setSessionKey(r.getSessionKey());
        vo.setClientName(r.getClientName());
        vo.setClientVersion(r.getClientVersion());
        vo.setWorkDir(r.getWorkDir());
        vo.setMessageCount(r.getMessageCount() == null ? 0 : r.getMessageCount());
        vo.setToolCallCount(r.getToolCallCount() == null ? 0 : r.getToolCallCount());
        vo.setResultStatus(r.getResultStatus());
        vo.setResultReason(r.getResultReason());
        vo.setStartedAt(r.getStartedAt() == null ? null : TIME_FORMATTER.format(r.getStartedAt()));
        vo.setEndedAt(r.getEndedAt() == null ? null : TIME_FORMATTER.format(r.getEndedAt()));
        return vo;
    }
}
