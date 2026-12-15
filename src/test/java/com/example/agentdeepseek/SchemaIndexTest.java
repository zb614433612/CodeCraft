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

            /*
              工具结果结构化状态列（2026-12-07）：历史会话回放依赖它，缺失时前端会静默
              回退文本推断（不报错、只降级），所以必须在这里锁死。
              同样受 continue-on-error 威胁：ALTER 写错不会报错，只会让列不存在。
             */
            checkColumn(conn, "conversation_message", "tool_status");
            checkColumn(conn, "conversation_message", "tool_error_code");

            /*
              批次 18：启动期 DDL 已从 Java 代码 / P2P Mapper XML 归并到 schema.sql，
              这里把合并后的关键表/列锁死，防后续改动误删（continue-on-error 会静默吃掉错误）。
             */
            checkTable(conn, "p2p_known_peer");
            checkColumn(conn, "agent_task", "agent_config_id");
            checkColumn(conn, "agent_task", "task_no");
            checkColumn(conn, "agent_task", "input");
            checkColumn(conn, "agent_task", "result");
            checkColumn(conn, "agent_task", "progress");
            checkColumn(conn, "agent_task", "work_dir");
            checkColumn(conn, "agent_task", "priority");
            checkColumn(conn, "agent_task", "retry_count");
            checkColumn(conn, "agent_task", "max_retry");
            checkColumn(conn, "agent_task", "started_at");
            checkColumn(conn, "agent_task", "finished_at");
            checkColumn(conn, "schedule_task", "agent_config_id");
            checkColumn(conn, "schedule_task", "reuse_conversation");
            checkColumn(conn, "schedule_task", "permission_level");
            checkColumn(conn, "schedule_task", "max_iterations");
            checkColumn(conn, "agent_config", "temperature");
            checkColumn(conn, "agent_config", "provider_id");
            checkColumn(conn, "agent_config", "provider_code");
            checkColumn(conn, "agent_config", "character_profile");
            checkColumn(conn, "llm_provider", "extra_config");
            checkColumn(conn, "skill", "agent_config_id");
            checkColumn(conn, "conversation", "agent_config_id");
            checkColumn(conn, "conversation", "work_dir");
            checkColumn(conn, "p2p_agent_authorization", "agent_name");
            checkColumn(conn, "p2p_chat_message", "transfer_id");
            checkColumn(conn, "p2p_known_peer", "public_key");
            checkColumn(conn, "p2p_known_peer", "trusted");
            checkColumn(conn, "p2p_known_peer", "permissions");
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

    /** 断言表存在（INFORMATION_SCHEMA.TABLES，兼容大小写） */
    private static void checkTable(Connection conn, String tableName) {
        try (var ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = ?")) {
            ps.setString(1, tableName.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                int count = rs.getInt(1);
                if (count > 0) {
                    passed++;
                    System.out.println("[PASS] 表存在: " + tableName);
                } else {
                    failed++;
                    System.out.println("[FAIL] 表缺失: " + tableName
                            + "（schema.sql 的建表语句可能写错，或被 continue-on-error 吞掉了）");
                }
            }
        } catch (Exception e) {
            failed++;
            System.out.println("[FAIL] 检查表异常: " + tableName + " -> " + e.getMessage());
        }
    }

    /**
     * 断言列存在（INFORMATION_SCHEMA.COLUMNS）。
     *
     * <p>列缺失与索引缺失同属「静默退化」：schema.sql 开了 continue-on-error，
     * 一条 ALTER TABLE ... ADD COLUMN 写错会被吞掉，表现为「写入不报错，但读出来永远是 null」——
     * 比直接报错更难排查。</p>
     */
    private static void checkColumn(Connection conn, String tableName, String columnName) {
        try (var ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ?")) {
            ps.setString(1, tableName.toUpperCase());
            ps.setString(2, columnName.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                int count = rs.getInt(1);
                if (count > 0) {
                    passed++;
                    System.out.println("[PASS] 列存在: " + tableName + "." + columnName);
                } else {
                    failed++;
                    System.out.println("[FAIL] 列缺失: " + tableName + "." + columnName
                            + "（schema.sql 的建表/ALTER 可能写错，或被 continue-on-error 吞掉了）");
                }
            }
        } catch (Exception e) {
            failed++;
            System.out.println("[FAIL] 检查列异常: " + tableName + "." + columnName + " -> " + e.getMessage());
        }
    }
}
