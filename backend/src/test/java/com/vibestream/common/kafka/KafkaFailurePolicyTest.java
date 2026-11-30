package com.vibestream.common.kafka;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.TransactionSystemException;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 数据库宕机是瞬态基础设施故障，不能被判成“永久错误 → 停止消费”。 */
class KafkaFailurePolicyTest {

    private final KafkaFailurePolicy policy = new KafkaFailurePolicy();

    private KafkaFailurePolicy.Action action(Throwable failure) {
        return policy.classify(failure).action();
    }

    @Test
    void gracefulMysqlShutdownIsRetriedForever() {
        // 实测：docker compose stop mysql 返回 1053，旧逻辑会永久停掉消费者。
        var shutdown = new SQLException("Server shutdown in progress", "HY000", 1053);
        assertEquals(KafkaFailurePolicy.Action.RETRY_FOREVER, action(shutdown));
    }

    @Test
    void connectionKilledAndInterruptedCodesAreRetriedForever() {
        for (int code : new int[]{1927, 1152, 4031, 1317}) {
            assertEquals(KafkaFailurePolicy.Action.RETRY_FOREVER,
                    action(new SQLException("connection problem", "HY000", code)),
                    "错误码 " + code);
        }
    }

    @Test
    void connectionSqlStateIsRetriedEvenWhenVendorCodePresent() {
        // SQLState 08 类优先于 vendor code，避免被 code != 0 分支误判。
        assertEquals(KafkaFailurePolicy.Action.RETRY_FOREVER,
                action(new SQLException("communications link failure", "08S01", 1234)));
    }

    @Test
    void rollbackFailureWithBareClosedConnectionIsRetriedForever() {
        // 实测：连接断掉时 Spring 抛 “JDBC rollback failed”，
        // 底层是 HikariCP 的裸 SQLException("Connection is closed")。
        var closed = new SQLException("Connection is closed");
        var rollbackFailed = new TransactionSystemException("JDBC rollback failed", closed);
        assertEquals(KafkaFailurePolicy.Action.RETRY_FOREVER, action(rollbackFailed));
    }

    @Test
    void springResourceFailureIsRetriedForever() {
        assertEquals(KafkaFailurePolicy.Action.RETRY_FOREVER,
                action(new DataAccessResourceFailureException("connection unavailable")));
    }

    @Test
    void unknownHostIsRetriedForever() {
        // 实测：停 MySQL 容器后 Docker DNS 解析 'mysql' 失败（UnknownHostException）。
        // 容器/云环境里服务名 DNS 会随依赖重启暂时消失，属于瞬态故障。
        assertEquals(KafkaFailurePolicy.Action.RETRY_FOREVER,
                action(new java.net.UnknownHostException("mysql")));
    }

    @Test
    void certificateErrorStillStops() {
        assertEquals(KafkaFailurePolicy.Action.STOP,
                action(new javax.net.ssl.SSLException("bad certificate")));
    }

    @Test
    void genuinelyPermanentSqlErrorStillStops() {
        // 未知/永久错误仍必须停止，不能默认重试；这里用“数据过长”类错误码举例。
        assertEquals(KafkaFailurePolicy.Action.STOP,
                action(new SQLException("Data too long", "22001", 1406)));
    }

    @Test
    void permissionErrorStillStops() {
        assertEquals(KafkaFailurePolicy.Action.STOP,
                action(new SQLException("Access denied", "42000", 1044)));
    }

    @Test
    void lockConflictStillRetriesThenDlt() {
        assertEquals(KafkaFailurePolicy.Action.RETRY_THEN_DLT,
                action(new SQLException("Deadlock found", "40001", 1213)));
    }
}
