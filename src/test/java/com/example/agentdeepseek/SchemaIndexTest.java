package com.example.agentdeepseek;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;

/**
 * schema.sql 关键索引存在性自检（main 方法式，非 JUnit）。
 *
 * <p><b>为什么需要它</b>：应用启动执行 schema.sql 时开了 continue-on-error（H2 与 MySQL
 * 的语法差异只能靠容忍），所以一条 CREATE INDEX 写错、表名拼错、或重构时被人顺手删掉，
 * 都不会有任何报错 —— 只表现为「查询慢慢变慢」。这类退化没有人会发现，因此用本测试
 * 把「必须存在的索引」锁死；新增热点索引时在这里补一行即可纳入回归。</p>
 *
 * <p>当前覆盖 2026-12-06 全量审查补的三处：</p>
 * <ol>
 *   <li>{@code conversation_message(conversation_id, turn_id)} —— 按轮查询 / 删除 / 重新生成裁剪</li>
 *   <li>{@code file_asset(provider_code)} —— 云端文件清单比对（全表扫 → 索引查）</li>
 *   <li>{@code schedule_task(execute_time)} —— 每 30 秒一次的定时任务扫描排序</li>
 * </ol>
 *
 * <p>运行：{@code java -cp target/classes;target/test-classes ... com.example.agentdeepseek.SchemaIndexTest}
 * （或 {@code node scripts/run-selfchecks.cjs SchemaIndex}）</p>
 */
public class SchemaIndexTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("===== schema.sql 关键索引自检 =====\n");

        String url = "jdbc:h2:mem:schemaIndexTest;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(url, "sa", "")) {
            runSchema(conn);

            checkIndex(conn, "idx_conversation_turn");
            checkIndex(conn, "idx_file_asset_provider");
            checkIndex(conn, "idx_task_execute_time");
        }

        System.out.println("\n===== 结果：" + passed + " 通过, " + failed + " 失败 =====");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 全量执行 schema.sql（复刻应用启动的 sql.init：continue-on-error 容错） */
    private static void runSchema(Connection conn) {
        ClassPathResource resource = new ClassPathResource("schema.sql");
        ScriptUtils.executeSqlScript(conn, new EncodedResource(resource, StandardCharsets.UTF_8),
                true, true, "--", ";", "/*", "*/");
    }

    /**
     * 断言索引存在。
     *
     * <p>H2 在 DATABASE_TO_UPPER=false 时保留标识符原样，但 INFORMATION_SCHEMA 的
     * INDEX_NAME 在不同版本/模式下大小写不一致，所以两边都转大写比较。</p>
     */
    private static void checkIndex(Connection conn, String indexName) {
        try (var ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE UPPER(INDEX_NAME) = ?")) {
            ps.setString(1, indexName.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                int count = rs.getInt(1);
                if (count > 0) {
                    passed++;
                    System.out.println("[PASS] 索引存在: " + indexName);
                } else {
                    failed++;
                    System.out.println("[FAIL] 索引缺失: " + indexName
                            + "（schema.sql 的 CREATE INDEX 可能写错，或被 continue-on-error 吞掉了）");
                }
            }
        } catch (Exception e) {
            failed++;
            System.out.println("[FAIL] 检查索引异常: " + indexName + " -> " + e.getMessage());
        }
    }
}
