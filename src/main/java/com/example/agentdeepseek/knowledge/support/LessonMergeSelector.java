package com.example.agentdeepseek.knowledge.support;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;

import java.util.Comparator;
import java.util.List;

/**
 * 经验归并的「选主」规则。
 *
 * <p>归并是把同一组重复经验合成一条，选主决定保留哪一条。规则：</p>
 * <ol>
 *   <li><b>有可用解法优先</b>——没解法的记录合并进来等于丢掉内容；</li>
 *   <li>命中次数高的优先——被检索命中越多说明越有用；</li>
 *   <li>id 小的优先——前两条打平时取最早那条，保证结果稳定可复现。</li>
 * </ol>
 *
 * <p>被「记录时的同坑合并」与「管理页的人工归并」共用：两处必须选同一条，
 * 否则同一次归并在两个入口下会留下不同的主记录。</p>
 */
public final class LessonMergeSelector {

    private LessonMergeSelector() {
    }

    /** 从一组经验里选出归并后保留的那条；空列表由调用方保证不会传进来 */
    public static Lesson pick(List<Lesson> group) {
        return group.stream()
                .min(Comparator.comparingInt((Lesson l) -> (l.hasUsableSolution() ? -1_000_000 : 0))
                        .thenComparingInt(l -> -(l.getHitCount() == null ? 0 : l.getHitCount()))
                        .thenComparingLong(Lesson::getId))
                .orElse(group.get(0));
    }
}