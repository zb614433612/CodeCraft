package com.example.agentdeepseek.ops.service.impl;

import com.example.agentdeepseek.ops.mapper.ScheduleTaskMapper;
import com.example.agentdeepseek.ops.model.entity.ScheduleTask;
import com.example.agentdeepseek.ops.service.ScheduleTaskService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
@Slf4j
public class ScheduleTaskServiceImpl implements ScheduleTaskService {

    private final ScheduleTaskMapper taskMapper;

    public ScheduleTaskServiceImpl(ScheduleTaskMapper taskMapper) {
        this.taskMapper = taskMapper;
    }

    @Override
    public List<ScheduleTask> getAllTasks() {
        return taskMapper.selectAll();
    }

    @Override
    public ScheduleTask createTask(ScheduleTask task) {
        if (task.getStatus() == null) task.setStatus("ENABLED");
        if (task.getMaxExecuteCount() == null) task.setMaxExecuteCount(100);
        if (task.getExecuteCount() == null) task.setExecuteCount(0);
        // 默认每次新建会话（保持既有行为）；只有用户显式勾选才复用
        if (task.getReuseConversation() == null) task.setReuseConversation(false);
        // 权限档位默认 workspace（与历史行为一致：普通工具放行、高危拒绝）
        if (task.getPermissionLevel() == null || task.getPermissionLevel().isBlank()) {
            task.setPermissionLevel("workspace");
        }
        // 定时任务轮次预算默认 100（聊天默认 50，无人值守任务通常更长）
        if (task.getMaxIterations() == null || task.getMaxIterations() <= 0) {
            task.setMaxIterations(100);
        }
        taskMapper.insert(task);
        log.info("创建定时任务: id={}, name={}, agentType={}", task.getId(), task.getName(), task.getAgentType());
        return task;
    }

    @Override
    public void updateTask(ScheduleTask task) {
        /*
          部分更新语义（2026-12-07 修复）：UPDATE 语句对所有字段无条件覆盖，
          请求体没带的字段会被写成 NULL。最典型的是 execute_time —— 只改名字/指令时
          传 null 会让任务变成「已到期」（到期判定正是 execute_time IS NULL OR <= NOW()），
          下一轮扫描立刻额外执行一次。这里用库里原值回填所有未传字段。
         */
        if (task.getId() != null) {
            ScheduleTask existing = taskMapper.selectById(task.getId());
            if (existing != null) {
                if (task.getName() == null) task.setName(existing.getName());
                if (task.getAgentType() == null) task.setAgentType(existing.getAgentType());
                if (task.getAgentConfigId() == null) task.setAgentConfigId(existing.getAgentConfigId());
                if (task.getInstruction() == null) task.setInstruction(existing.getInstruction());
                if (task.getCronExpression() == null) task.setCronExpression(existing.getCronExpression());
                if (task.getExecuteTime() == null) task.setExecuteTime(existing.getExecuteTime());
                if (task.getStatus() == null) task.setStatus(existing.getStatus());
                if (task.getMaxExecuteCount() == null) task.setMaxExecuteCount(existing.getMaxExecuteCount());
                if (task.getReuseConversation() == null) task.setReuseConversation(existing.getReuseConversation());
                if (task.getPermissionLevel() == null) task.setPermissionLevel(existing.getPermissionLevel());
                if (task.getMaxIterations() == null) task.setMaxIterations(existing.getMaxIterations());
            }
        }
        taskMapper.update(task);
        log.info("更新定时任务: id={}", task.getId());
    }

    @Override
    public void deleteTask(Long id) {
        taskMapper.delete(id);
        log.info("删除定时任务: id={}", id);
    }

    @Override
    public void enableTask(Long id) {
        ScheduleTask task = taskMapper.selectById(id);
        if (task == null) {
            log.warn("启用定时任务失败，任务不存在: id={}", id);
            return;
        }
        String cron = task.getCronExpression();
        if (cron != null && !cron.isEmpty()) {
            // cron 任务：若 execute_time 为空或已过期，重新计算下次执行时间，
            // 避免任务被禁用一段时间后重新启用时立即执行一次
            try {
                org.springframework.scheduling.support.CronExpression ce =
                        org.springframework.scheduling.support.CronExpression.parse(cron);
                java.time.ZonedDateTime next = ce.next(java.time.ZonedDateTime.now());
                if (next != null) {
                    LocalDateTime nextTime = next.toLocalDateTime();
                    if (task.getExecuteTime() == null || !task.getExecuteTime().isAfter(LocalDateTime.now())) {
                        taskMapper.updateExecuteTime(id, nextTime);
                        log.info("启用定时任务时重置下次执行时间: id={}, nextTime={}", id, nextTime);
                    }
                }
            } catch (Exception e) {
                log.warn("解析 cron 表达式失败，跳过执行时间重置: id={}, cron={}", id, cron);
            }
        }
        taskMapper.updateStatus(id, "ENABLED");
        log.info("启用定时任务: id={}", id);
    }

    @Override
    public void disableTask(Long id) {
        taskMapper.updateStatus(id, "DISABLED");
        log.info("禁用定时任务: id={}", id);
    }

    @Override
    public ScheduleTask getTaskById(Long id) {
        return taskMapper.selectById(id);
    }
}
