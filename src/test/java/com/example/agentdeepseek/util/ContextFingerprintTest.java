package com.example.agentdeepseek.util;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 前缀指纹监控的「合法变更标记」行为测试。
 *
 * <p>锁住两条：① 登记「本次工具集变化是合法的」之后，下一次 tools 段变化按合法变更记 info；
 * ② <b>一次登记只解释一次变更</b>——若登记后紧接着那次比对里 tools 并没变（或本次比对被跳过），
 * 标记必须就地作废，不能留到下一次真正的意外变更上把它误判成合法（那样热改配置就不再告警了）。</p>
 */
class ContextFingerprintTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        // 断裂档案的落盘目录指向临时目录，避免污染项目 logs/
        System.setProperty("LOG_PATH", tempDir.toString());
        logger = (Logger) LoggerFactory.getLogger(ContextFingerprint.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        System.clearProperty("LOG_PATH");
    }

    @Test
    @DisplayName("登记后的下一次 tools 变化按合法变更处理（记 info，不报警）")
    void pendingToolsChangeExplainsNextChange() {
        ContextFingerprint fp = newFingerprint();
        fp.check(1L, 0, "sys-A", "tools-A");          // 首次：只建基线
        fp.markToolsChangeExpected(1L, "工具集重算");

        appender.list.clear();
        fp.check(1L, 1, "sys-A", "tools-B");

        assertTrue(hasMessage(Level.INFO, "工具集合法变更"), "应识别为已知合法变更");
        assertFalse(hasMessage(Level.WARN, "[缓存告警] 工具定义前缀变更"), "合法变更不该报警");
    }

    @Test
    @DisplayName("合法变更标记一次性消费：登记后本次 tools 没变，下一次意外变更仍要报警")
    void pendingToolsChangeIsConsumedOnce() {
        ContextFingerprint fp = newFingerprint();
        fp.check(1L, 0, "sys-A", "tools-A");          // 首次：只建基线
        fp.markToolsChangeExpected(1L, "工具集重算");
        fp.check(1L, 1, "sys-A", "tools-A");          // 本次 tools 没变 —— 标记应就地作废

        appender.list.clear();
        fp.check(1L, 2, "sys-A", "tools-B");          // 意外变更：必须是告警

        assertTrue(hasMessage(Level.WARN, "[缓存告警] 工具定义前缀变更"),
                "残留的合法变更标记不该吞掉意外变更的告警");
        assertFalse(hasMessage(Level.INFO, "工具集合法变更"), "不该被误判为合法变更");
    }

    private ContextFingerprint newFingerprint() {
        return new ContextFingerprint(new PrefixBreakArchive());
    }

    private boolean hasMessage(Level level, String keyword) {
        for (ILoggingEvent event : appender.list) {
            if (event.getLevel() == level && event.getFormattedMessage().contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
