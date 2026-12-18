package com.example.agentdeepseek.ops.acp.mapper;

import com.example.agentdeepseek.ops.acp.model.entity.AcpSessionRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ACP 会话记录数据访问（SQL 全部在 {@code resources/mapper/ops/AcpSessionRecordMapper.xml}）。
 */
@Mapper
public interface AcpSessionRecordMapper {

    int insert(AcpSessionRecord record);

    /** 最近 N 条（按开始时间倒序） */
    List<AcpSessionRecord> selectRecent(@Param("limit") int limit);

    /** 按状态查（启动修复 / 保留期裁剪用） */
    List<AcpSessionRecord> selectByStatus(@Param("resultStatus") String resultStatus);

    /** 按 session_key 更新终态与计数（唯一键命中） */
    int updateResult(AcpSessionRecord record);

    /** 清空（A-5「清空记录」） */
    int deleteAll();

    /** 按时间裁剪（retention-days） */
    int deleteOlderThan(@Param("before") LocalDateTime before);

    /** 按条数裁剪（retention-max）：只保留最新 keep 条 */
    int deleteBeyondKeep(@Param("keep") int keep);

    /** 总条数（retention-max 裁剪用） */
    int countAll();

    /** 某状态条数（activeSessionCount = RUNNING 的条数） */
    int countByStatus(@Param("resultStatus") String resultStatus);
}
