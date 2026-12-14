package com.example.agentdeepseek.knowledge.support;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 模糊检索的关键词切分。
 *
 * <p>规则：空白/标点切段；ASCII 段整词保留（滤英文停用词）；中文段切 2-gram
 * （首/尾字为虚词的单字过滤，降低跨界噪声）；去重后取前 {@link #MAX_FUZZY_WORDS} 个。</p>
 *
 * <p>为什么放在 support 而不是某个服务里：检索服务的 SQL 模糊匹配与查询侧同义扩展
 * （{@code QueryAliasExpander}）都要用同一套切词口径，两边的词表与切法必须一致，
 * 否则「扩展出来的词」和「SQL 匹配的词」对不上，扩展就白做了。</p>
 *
 * <p><b>不做长度截断之外的任何改写</b>：词序按出现顺序保留（LinkedHashSet），
 * 后续「词命中数」精排依赖这个稳定顺序。</p>
 */
public final class KeywordSplitter {

    /** 模糊检索最大词数（多词 OR 上限，防 SQL 条件膨胀；数据量小无压力） */
    public static final int MAX_FUZZY_WORDS = 10;

    /** 中文单字虚词集（2-gram 首/尾字命中即丢弃，过滤跨界噪声词） */
    private static final Set<Character> CN_STOP_CHARS = Set.of(
            '我', '你', '他', '她', '它', '们', '的', '了', '着', '是', '在', '和', '与', '及',
            '把', '被', '请', '让', '就', '都', '也', '还', '又', '吗', '呢', '吧', '啊', '呀',
            '么', '这', '那', '哪', '谁', '什', '怎', '帮', '并', '或', '而', '且', '以', '之');

    /** 英文停用词集（ASCII 段整词过滤） */
    private static final Set<String> EN_STOP_WORDS = Set.of(
            "the", "a", "an", "and", "or", "for", "with", "that", "this", "these", "those",
            "is", "are", "was", "were", "be", "been", "to", "of", "in", "on", "at", "by",
            "it", "its", "as", "not", "no", "do", "does", "did", "can", "could", "should",
            "would", "please", "help", "need", "want", "make", "let", "get", "use", "using",
            "from", "into", "than", "then", "when", "where", "which", "what", "how", "why");

    private KeywordSplitter() {
    }

    /**
     * 把一段自然语言（报错文本、任务描述）切成检索用关键词。
     *
     * @return 去重后的关键词列表，最多 {@link #MAX_FUZZY_WORDS} 个；输入空白时返回空列表
     */
    public static List<String> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] segments = text.split("[\\s\\p{Punct}\\u3000-\\u303F\\uFF00-\\uFFEF]+");
        Set<String> words = new LinkedHashSet<>();
        for (String seg : segments) {
            if (seg.isEmpty()) {
                continue;
            }
            boolean ascii = seg.chars().allMatch(c -> c < 128);
            if (ascii) {
                String w = seg.toLowerCase(Locale.ROOT);
                if (w.length() >= 2 && !EN_STOP_WORDS.contains(w)) {
                    words.add(w);
                }
            } else {
                // 中文（含混合）段：2-gram 滑窗（长度为 2 的段自然生成自身）
                for (int i = 0; i + 2 <= seg.length(); i++) {
                    String bg = seg.substring(i, i + 2);
                    if (CN_STOP_CHARS.contains(bg.charAt(0)) || CN_STOP_CHARS.contains(bg.charAt(1))) {
                        continue;
                    }
                    words.add(bg);
                }
            }
            if (words.size() >= MAX_FUZZY_WORDS) {
                break;
            }
        }
        if (words.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(words);
        return result.size() > MAX_FUZZY_WORDS ? new ArrayList<>(result.subList(0, MAX_FUZZY_WORDS)) : result;
    }
}