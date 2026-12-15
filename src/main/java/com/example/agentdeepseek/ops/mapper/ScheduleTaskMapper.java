package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.ScheduleTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时任务数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/ScheduleTaskMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface ScheduleTaskMapper {

    List<ScheduleTask> selectAll();

    ScheduleTask selectById(@Param("id") Long id);

    int insert(ScheduleTask task);

    int update(ScheduleTask task);

    int updateStatus(@Param("id") Long id, @Param("status") String status);

    int updateExecuteInfo(@Param("id") Long id, @Param("conversationId") Long conversationId);

    int updateExecuteTime(@Param("id") Long id, @Param("executeTime") LocalDateTime executeTime);

    int delete(@Param("id") Long id);

    /**
     * 到期任务：启用 + 时间已到 + 未超次数上限。
     */
    List<ScheduleTask> selectDueTasks();
}
