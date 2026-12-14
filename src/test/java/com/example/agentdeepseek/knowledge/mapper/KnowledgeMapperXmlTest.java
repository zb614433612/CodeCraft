package com.example.agentdeepseek.knowledge.mapper;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.model.entity.LessonNormCache;
import com.example.agentdeepseek.knowledge.model.entity.LessonRule;
import com.example.agentdeepseek.knowledge.model.entity.Skill;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * knowledge 域数据访问测试（批次 6a 新增，对应 7.4 DoD 的「数据访问测试」层）。
 *
 * <p>43 条语句从注解搬到 XML 时编译器查不出任何问题，这里用 H2 逐条执行，重点压四条<b>会静默出错</b>的语义：</p>
 * <ul>
 *   <li><b>检索排序</b>：项目内经验必须优先于全局共享池，否则用户总看到别人的通用经验；</li>
 *   <li><b>反馈状态机</b>：草稿成功 2 次才转正、失败 5 次才隐藏，阈值写错会污染检索结果；</li>
 *   <li><b>归一化只补空</b>：并发通道可能已补全，晚到的回写不能覆盖；</li>
 *   <li><b>规则淘汰边界</b>：只淘汰「候选 + 未命中 + 非人工」，误删转正规则等于丢掉学到的知识。</li>
 * </ul>
 */
class KnowledgeMapperXmlTest {

    private static final String[] XMLS = {
            "src/main/resources/mapper/knowledge/LessonMapper.xml",
            "src/main/resources/mapper/knowledge/LessonNormCacheMapper.xml",
            "src/main/resources/mapper/knowledge/LessonRuleMapper.xml",
            "src/main/resources/mapper/knowledge/SkillMapper.xml"
    };

    private SqlSessionFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:knowledge_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUser("sa");

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE lesson ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "project_key VARCHAR(64) NOT NULL,"
                    + "tool_name VARCHAR(64) NOT NULL,"
                    + "error_category VARCHAR(32) NOT NULL,"
                    + "error_code VARCHAR(128) NOT NULL,"
                    + "error_signature VARCHAR(64) NOT NULL,"
                    + "symptom VARCHAR(512) NOT NULL,"
                    + "root_cause VARCHAR(1024),"
                    + "solution VARCHAR(2048) NOT NULL,"
                    + "params_json TEXT,"
                    + "applicable_cond VARCHAR(512),"
                    + "keywords VARCHAR(512),"
                    + "status TINYINT DEFAULT 0,"
                    + "source VARCHAR(16) DEFAULT 'auto',"
                    + "hit_count INT DEFAULT 0,"
                    + "success_count INT DEFAULT 0,"
                    + "fail_count INT DEFAULT 0,"
                    + "type VARCHAR(16) DEFAULT 'FAILURE',"
                    + "goal VARCHAR(256),"
                    + "env_params VARCHAR(512),"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
            st.execute("CREATE TABLE lesson_norm_cache ("
                    + "cache_key VARCHAR(64) PRIMARY KEY,"
                    + "error_category VARCHAR(32) NOT NULL,"
                    + "error_code VARCHAR(128) NOT NULL,"
                    + "tool_name VARCHAR(64) NOT NULL,"
                    + "root_cause VARCHAR(1024),"
                    + "solution VARCHAR(2048),"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
            st.execute("CREATE TABLE lesson_rule ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "text_pattern VARCHAR(512) NOT NULL,"
                    + "error_category VARCHAR(32) NOT NULL,"
                    + "error_code VARCHAR(128) NOT NULL,"
                    + "hit_count INT DEFAULT 0,"
                    + "match_hit_count INT DEFAULT 0,"
                    + "source VARCHAR(16) DEFAULT 'llm',"
                    + "status TINYINT DEFAULT 0,"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
            st.execute("CREATE TABLE skill ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "name VARCHAR(100) NOT NULL,"
                    + "description VARCHAR(1024) NOT NULL,"
                    + "tool_names TEXT NOT NULL,"
                    + "instructions TEXT,"
                    + "trigger_words TEXT,"
                    + "confidence DOUBLE DEFAULT 0.5,"
                    + "usage_count INT DEFAULT 0,"
                    + "success_count INT DEFAULT 0,"
                    + "fail_count INT DEFAULT 0,"
                    + "user_id BIGINT NOT NULL,"
                    + "agent_type VARCHAR(50) NOT NULL,"
                    + "agent_config_id BIGINT,"
                    + "license VARCHAR(100),"
                    + "compatibility VARCHAR(500),"
                    + "metadata TEXT,"
                    + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                    + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        }

        Configuration configuration = new Configuration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);

        for (String xmlPath : XMLS) {
            Path xml = Paths.get(xmlPath);
            assertTrue(Files.exists(xml), "XML 映射文件缺失：" + xml.toAbsolutePath());
            try (InputStream in = Files.newInputStream(xml)) {
                new XMLMapperBuilder(in, configuration, xmlPath, configuration.getSqlFragments()).parse();
            }
        }
        factory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("lesson：检索时项目内经验优先于全局共享池，且命中数参与排序")
    void lessonSearchRanksProjectBeforeGlobal() {
        try (SqlSession session = factory.openSession(true)) {
            LessonMapper mapper = session.getMapper(LessonMapper.class);

            Lesson global = lesson("__global__", "端口被占用", 0);
            global.setHitCount(99);            // 全局池命中数很高
            mapper.insert(global);

            Lesson project = lesson("CodeCraft", "端口被占用", 0);
            project.setHitCount(1);            // 项目内命中数低
            mapper.insert(project);

            Lesson otherProject = lesson("OtherProj", "端口被占用", 0);
            mapper.insert(otherProject);

            List<Lesson> found = mapper.selectByScope("CodeCraft", null, null, null, null, 10);
            assertEquals(2, found.size(), "只应命中本项目的经验 + 全局共享池");
            assertEquals("CodeCraft", found.get(0).getProjectKey(), "项目内经验必须排在全局池之前");
            assertEquals("__global__", found.get(1).getProjectKey());

            // 查重：按指纹只取一条
            assertTrue(mapper.selectBySignature(project.getErrorSignature()).isPresent());
            assertTrue(mapper.selectById(project.getId()).isPresent());
        }
    }

    @Test
    @DisplayName("lesson：反馈状态机（成功2次转正 / 失败5次隐藏）与模糊检索")
    void lessonFeedbackStateMachineAndFuzzySearch() {
        try (SqlSession session = factory.openSession(true)) {
            LessonMapper mapper = session.getMapper(LessonMapper.class);

            Lesson draft = lesson("CodeCraft", "NullPointerException 空指针", 0);
            mapper.insert(draft);
            LocalDateTime now = LocalDateTime.now();

            // 第 1 次成功：仍是草稿
            mapper.feedbackSuccess(draft.getId(), now);
            assertEquals(Integer.valueOf(0), mapper.selectById(draft.getId()).orElseThrow().getStatus(),
                    "成功 1 次还不够转正");

            // 第 2 次成功：转正
            mapper.feedbackSuccess(draft.getId(), now);
            assertEquals(Integer.valueOf(1), mapper.selectById(draft.getId()).orElseThrow().getStatus(),
                    "成功 2 次应自动转正");

            // 连续失败 5 次：隐藏
            Lesson failing = lesson("CodeCraft", "Timed out 超时", 0);
            mapper.insert(failing);
            for (int i = 0; i < 5; i++) {
                mapper.feedbackFail(failing.getId(), now);
            }
            assertEquals(Integer.valueOf(2), mapper.selectById(failing.getId()).orElseThrow().getStatus(),
                    "失败 5 次应自动隐藏");

            // 模糊检索：按 symptom 关键词命中（大小写不敏感）
            List<Lesson> fuzzy = mapper.selectFuzzy("CodeCraft", null, List.of("NULLPOINTER"), null, 10);
            assertEquals(1, fuzzy.size(), "模糊检索应大小写不敏感命中");
        }
    }

    @Test
    @DisplayName("lesson：归一化回写只补空，已被其他通道补全的草稿不受影响")
    void lessonNormalizedWriteOnlyFillsUnknown() {
        try (SqlSession session = factory.openSession(true)) {
            LessonMapper mapper = session.getMapper(LessonMapper.class);
            LocalDateTime now = LocalDateTime.now();

            Lesson unknown = lesson("CodeCraft", "未知错误", 0);
            unknown.setErrorCode("UNKNOWN");
            unknown.setRootCause(null);   // 补空语义：只有空值才会被回写（非空不覆盖）
            mapper.insert(unknown);

            int updated = mapper.updateNormalized(unknown.getId(), "COMPILE", "NoSuchMethodError",
                    "调用了不存在的方法", "sig-new", now);
            assertEquals(1, updated);
            Lesson after = mapper.selectById(unknown.getId()).orElseThrow();
            assertEquals("NoSuchMethodError", after.getErrorCode(), "UNKNOWN 应被替换");
            assertEquals("调用了不存在的方法", after.getRootCause());

            // 已补全的记录：回写影响 0 行，内容不变
            Lesson known = lesson("CodeCraft", "已知错误", 0);
            known.setErrorCode("KNOWN_CODE");
            mapper.insert(known);
            int notUpdated = mapper.updateNormalized(known.getId(), "NETWORK", "ECONNREFUSED",
                    "不该覆盖", "sig-x", now);
            assertEquals(0, notUpdated, "已补全的记录不能被覆盖");
            assertEquals("KNOWN_CODE", mapper.selectById(known.getId()).orElseThrow().getErrorCode());
        }
    }

    @Test
    @DisplayName("lesson：分页与计数口径一致")
    void lessonPageAndCountAgree() {
        try (SqlSession session = factory.openSession(true)) {
            LessonMapper mapper = session.getMapper(LessonMapper.class);
            for (int i = 0; i < 5; i++) {
                mapper.insert(lesson("CodeCraft", "错误" + i, i % 2));
            }

            List<Lesson> page = mapper.selectPage("CodeCraft", null, null, null, null, null, 0, 2);
            assertEquals(2, page.size());
            long total = mapper.countByFilter("CodeCraft", null, null, null, null, null);
            assertEquals(5L, total, "总数必须与筛选条件一致，否则分页会出现空白页");

            Map<String, Object> stats = mapper.selectStats("CodeCraft", LocalDateTime.now().minusDays(1));
            assertNotNull(stats);
            // H2 的列别名可能返回大写键（TOTAL），MySQL 保留小写 —— 断言需要兼容两种方言
            Object totalFromStats = stats.get("total") != null ? stats.get("total") : stats.get("TOTAL");
            assertNotNull(totalFromStats, "统计结果应包含 total 列，实际键：" + stats.keySet());
            assertEquals(5L, ((Number) totalFromStats).longValue());
        }
    }

    @Test
    @DisplayName("skill：INSERT 列数与值匹配（历史坑），置信度按贝叶斯公式更新")
    void skillInsertAndConfidence() {
        try (SqlSession session = factory.openSession(true)) {
            SkillMapper mapper = session.getMapper(SkillMapper.class);

            Skill skill = new Skill();
            skill.setName("查天气");
            skill.setDescription("查询指定城市天气");
            skill.setToolNames("[\"web_search\"]");
            skill.setTriggerWords("[\"天气\"]");
            skill.setConfidence(0.5);
            skill.setUsageCount(0);
            skill.setSuccessCount(0);
            skill.setFailCount(0);
            skill.setUserId(1L);
            skill.setAgentType("code_assistant");
            skill.setCreatedAt(LocalDateTime.now());
            skill.setUpdatedAt(LocalDateTime.now());
            mapper.insert(skill);   // 列数不匹配会在这里直接抛「Column count does not match」
            assertNotNull(skill.getId());

            // 一次成功：usage=1, success=1, confidence = (0+1+1)/(0+3) = 0.6667
            mapper.atomicReportResult(skill.getId(), 1, 0);
            Skill after = mapper.selectById(skill.getId()).orElseThrow();
            assertEquals(Integer.valueOf(1), after.getUsageCount());
            assertEquals(Integer.valueOf(1), after.getSuccessCount());
            assertEquals(0.6667, after.getConfidence(), 0.0001);

            // 活跃技能查询：confidence ≥ 0.1 才返回
            assertEquals(1, mapper.selectActiveByUserAndAgent(1L, "code_assistant").size());
            assertEquals(1, mapper.selectByUserId(1L).size());
            // agentConfigId 查询包含未绑定的通用技能（agent_config_id IS NULL）
            assertEquals(1, mapper.selectActiveByAgentConfigId(999L).size());
        }
    }

    @Test
    @DisplayName("lesson_rule：沉淀 2 次自动转正；容量淘汰只清「候选 + 未命中 + 非人工」")
    void ruleLearningAndEviction() {
        try (SqlSession session = factory.openSession(true)) {
            LessonRuleMapper mapper = session.getMapper(LessonRuleMapper.class);
            LocalDateTime now = LocalDateTime.now();

            LessonRule candidate = rule("port already in use", "ENV", "PORT_IN_USE", "llm", now);
            mapper.insert(candidate);
            assertEquals(Integer.valueOf(0), latest(mapper, candidate.getId()).getStatus(), "首次沉淀是候选");

            // 同 pattern 再沉淀一次 → 转正
            mapper.incrementHit(candidate.getId(), "ENV", "PORT_IN_USE", now);
            assertEquals(Integer.valueOf(1), latest(mapper, candidate.getId()).getStatus(), "沉淀 2 次应转正");

            // 另造一个「候选 + 未命中」的规则，应被容量淘汰
            LessonRule unused = rule("connection reset", "NETWORK", "ECONNRESET", "llm", now);
            mapper.insert(unused);
            // 再造一个「候选 + 已命中」的规则，不应被淘汰
            LessonRule used = rule("timeout waiting", "NETWORK", "ETIMEDOUT", "llm", now);
            mapper.insert(used);
            mapper.incrementMatchHit(used.getId(), now);

            int evicted = mapper.deleteUnusedCandidates(10);
            assertEquals(1, evicted, "只应淘汰「候选 + 从未命中 + 非人工」的那条");
            assertTrue(mapper.selectByPattern("connection reset").isEmpty());
            assertTrue(mapper.selectByPattern("port already in use").isPresent(), "转正规则不能被淘汰");
            assertTrue(mapper.selectByPattern("timeout waiting").isPresent(), "被使用过的候选不能被淘汰");

            assertEquals(2L, mapper.count());
            assertEquals(1L, mapper.countActive());
            assertEquals(1L, mapper.countCandidates());
            assertEquals(1L, mapper.sumMatchHits());
        }
    }

    @Test
    @DisplayName("lesson_norm_cache：读写 / 过期清理 / 容量裁剪")
    void normCacheReadWriteAndEviction() {
        try (SqlSession session = factory.openSession(true)) {
            LessonNormCacheMapper mapper = session.getMapper(LessonNormCacheMapper.class);
            LocalDateTime past = LocalDateTime.now().minusDays(30);

            LessonNormCache cache = new LessonNormCache();
            cache.setCacheKey("key-1");
            cache.setErrorCategory("COMPILE");
            cache.setErrorCode("NCDF");
            cache.setToolName("command");
            cache.setRootCause("缺依赖");
            cache.setSolution("补依赖");
            cache.setCreatedAt(past);
            cache.setUpdatedAt(past);
            mapper.insert(cache);

            assertTrue(mapper.selectByKey("key-1").isPresent());
            assertEquals(1L, mapper.count());

            // 内容更新（同时刷新最后命中时间）
            cache.setErrorCode("NCDF-v2");
            cache.setUpdatedAt(LocalDateTime.now());
            mapper.update(cache);
            assertEquals("NCDF-v2", mapper.selectByKey("key-1").orElseThrow().getErrorCode());

            // 过期清理：比阈值更早的才删（刚才已更新，所以不会被删）
            assertEquals(0, mapper.deleteExpired(LocalDateTime.now().minusDays(7)));

            // 容量裁剪：删掉最旧的那条
            mapper.insert(cacheWithKey("key-2", past.minusDays(1)));
            assertEquals(1, mapper.deleteOldest(1));
            assertFalse(mapper.selectByKey("key-2").isPresent(), "最旧的应被裁掉");
        }
    }

    // ==================== 辅助 ====================

    private Lesson lesson(String projectKey, String symptom, int status) {
        Lesson lesson = new Lesson();
        lesson.setProjectKey(projectKey);
        lesson.setToolName("command");
        lesson.setErrorCategory("ENV");
        lesson.setErrorCode("PORT_IN_USE");
        lesson.setErrorSignature("sig-" + projectKey + "-" + symptom);
        lesson.setSymptom(symptom);
        lesson.setRootCause("端口被占用");
        lesson.setSolution("换端口或结束占用进程");
        lesson.setKeywords("端口 占用");
        lesson.setStatus(status);
        lesson.setSource("auto");
        lesson.setHitCount(0);
        lesson.setSuccessCount(0);
        lesson.setFailCount(0);
        lesson.setType("FAILURE");
        lesson.setCreatedAt(LocalDateTime.now());
        lesson.setUpdatedAt(LocalDateTime.now());
        return lesson;
    }

    private LessonRule rule(String pattern, String category, String code, String source, LocalDateTime at) {
        LessonRule rule = new LessonRule();
        rule.setTextPattern(pattern);
        rule.setErrorCategory(category);
        rule.setErrorCode(code);
        rule.setHitCount(1);
        rule.setMatchHitCount(0);
        rule.setSource(source);
        rule.setStatus(0);
        rule.setCreatedAt(at);
        rule.setUpdatedAt(at);
        return rule;
    }

    private LessonRule latest(LessonRuleMapper mapper, Long id) {
        return mapper.selectAll().stream().filter(r -> r.getId().equals(id)).findFirst().orElseThrow();
    }

    private LessonNormCache cacheWithKey(String key, LocalDateTime at) {
        LessonNormCache cache = new LessonNormCache();
        cache.setCacheKey(key);
        cache.setErrorCategory("ENV");
        cache.setErrorCode("ENV");
        cache.setToolName("command");
        cache.setCreatedAt(at);
        cache.setUpdatedAt(at);
        return cache;
    }
}