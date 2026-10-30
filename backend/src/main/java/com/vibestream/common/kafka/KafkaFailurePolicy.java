package com.vibestream.common.kafka;

import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.RetriableException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionTimedOutException;

import javax.net.ssl.SSLException;
import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/** 按处理阶段判断异常；未知异常停止，不能默认当成可跳过的坏消息。 */
@Component
public class KafkaFailurePolicy {

    public enum Action {
        RETRY_FOREVER,
        RETRY_THEN_DLT,
        STOP
    }

    public record Decision(Action action, String reason) {
    }

    public Decision classify(Throwable failure) {
        return classifyChain(failure, false);
    }

    public Decision classifyDltFailure(Throwable failure) {
        return classifyChain(failure, true);
    }

    private Decision classifyChain(Throwable failure, boolean sendingDlt) {
        if (failure == null) {
            return new Decision(Action.STOP, "缺少异常信息");
        }
        var pending = new ArrayDeque<Throwable>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(failure);
        Decision selected = null;

        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            if (current.getCause() != null) {
                pending.addLast(current.getCause());
            }
            if (current instanceof SQLException sql && sql.getNextException() != null) {
                pending.addLast(sql.getNextException());
            }

            Decision decision = permanentFailure(current);
            if (decision == null) {
                decision = sendingDlt ? classifySend(current) : classifyBusiness(current);
            }
            if (decision == null) {
                continue; // Spring/MyBatis 的包装异常，继续看底层原因。
            }
            if (decision.action() == Action.STOP) {
                return decision;
            }
            // 即使外层是超时，也不能覆盖底层的密码、权限或 SQL 错误。
            if (selected == null || decision.action() == Action.RETRY_FOREVER) {
                selected = decision;
            }
        }
        return selected != null ? selected
                : new Decision(Action.STOP, "未识别的异常，需要人工排查");
    }

    private Decision classifyBusiness(Throwable failure) {
        if (failure instanceof InvalidMessageException) {
            return new Decision(Action.RETRY_THEN_DLT, "消息内容不符合要求");
        }
        if (failure instanceof SQLException sql) {
            return classifySql(sql);
        }
        if (failure instanceof TransactionTimedOutException) {
            return new Decision(Action.RETRY_THEN_DLT, "数据库事务处理超时");
        }
        if (failure instanceof ConnectException || failure instanceof NoRouteToHostException
                || failure instanceof SocketException || failure instanceof SocketTimeoutException
                || failure instanceof EOFException) {
            return new Decision(Action.RETRY_FOREVER, "数据库连接暂时不可用");
        }
        return null;
    }

    private Decision classifySql(SQLException exception) {
        int code = exception.getErrorCode();
        String state = exception.getSQLState();
        if (code == 1213 || code == 1205) {
            return new Decision(Action.RETRY_THEN_DLT, "数据库锁冲突，错误码：" + code);
        }
        if (code == 1040 || code == 1203) {
            return new Decision(Action.RETRY_FOREVER, "数据库连接数达到上限");
        }
        if (code != 0) {
            return new Decision(Action.STOP, "MySQL 错误未列入重试范围，错误码：" + code);
        }
        if (state != null && (state.startsWith("28") || state.startsWith("42"))) {
            return new Decision(Action.STOP, "数据库权限或 SQL 配置错误：" + state);
        }
        if (exception instanceof SQLTimeoutException) {
            return new Decision(Action.RETRY_THEN_DLT, "数据库语句执行超时");
        }
        if (exception instanceof SQLTransientConnectionException
                || "08S01".equals(state) || "08001".equals(state)
                || "08003".equals(state) || "08006".equals(state)) {
            return new Decision(Action.RETRY_FOREVER, "数据库连接不可用或连接池等待超时");
        }
        if (state == null || state.isBlank() || "HY000".equals(state)) {
            return null;
        }
        return new Decision(Action.STOP, "SQLState 未列入重试范围：" + state);
    }

    private Decision classifySend(Throwable failure) {
        if (failure instanceof RetriableException || failure instanceof TimeoutException) {
            return new Decision(Action.RETRY_FOREVER, "死信发送暂时失败或等待确认超时");
        }
        if (failure instanceof KafkaException) {
            // 普通 KafkaException 也可能只是包装；具体不可重试异常则停止。
            if (failure.getClass() == KafkaException.class && failure.getCause() != null) {
                return null;
            }
            return new Decision(Action.STOP,
                    "死信发送发生不可重试的 Kafka 异常：" + failure.getClass().getSimpleName());
        }
        return null;
    }

    private Decision permanentFailure(Throwable failure) {
        if (failure instanceof SSLException || failure instanceof CertificateException
                || failure instanceof UnknownHostException) {
            return new Decision(Action.STOP, "证书、TLS 或主机名配置异常");
        }
        if (failure instanceof InterruptedException) {
            return new Decision(Action.STOP, "处理线程被中断");
        }
        if (failure instanceof NullPointerException || failure instanceof ClassCastException
                || failure instanceof IllegalArgumentException || failure instanceof IllegalStateException
                || failure instanceof IndexOutOfBoundsException || failure instanceof ArithmeticException
                || failure instanceof Error) {
            return new Decision(Action.STOP,
                    "程序或运行环境异常：" + failure.getClass().getSimpleName());
        }
        return null;
    }
}
