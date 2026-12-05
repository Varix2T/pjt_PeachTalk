package com.peachfive.peachtalk.proactive;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.aopalliance.intercept.MethodInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * Covers both Boot's command-line runner and the schedulers.
 * The current JobOperator is synchronous: the session lock spans launch, tasklets,
 * commits, after-commit callbacks and final metadata update, not just job creation.
 * All Batch instances must use this guard; stop legacy binaries before rollout.
 */
@Component
public class BatchExecutionGuard implements BeanPostProcessor {
    private static final Logger log = LoggerFactory.getLogger(BatchExecutionGuard.class);
    private static final String LOCK = "1347703880, 174";
    private final ObjectProvider<DataSource> dataSources;

    public BatchExecutionGuard(ObjectProvider<DataSource> dataSources) {
        this.dataSources = dataSources;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof JobOperator)) return bean;
        ProxyFactory proxy = new ProxyFactory(bean);
        proxy.addAdvice((MethodInterceptor) invocation -> {
            String name = invocation.getMethod().getName();
            if (!name.startsWith("start") && !name.equals("restart")) return invocation.proceed();
            try (Connection connection = dataSources.getObject().getConnection()) {
                boolean acquired;
                try (var statement = connection.createStatement();
                     var result = statement.executeQuery("SELECT pg_try_advisory_lock(" + LOCK + ")")) {
                    result.next();
                    acquired = result.getBoolean(1);
                }
                if (!acquired) throw new IllegalStateException("BATCH_EXECUTION_BUSY: another Batch job owns the database lock");
                try {
                    recoverInterruptedExecutions(connection);
                    return invocation.proceed();
                } finally {
                    // Returning a pooled connection alone would NOT release a session lock.
                    try (var statement = connection.createStatement()) {
                        statement.execute("SELECT pg_advisory_unlock(" + LOCK + ")");
                    } catch (SQLException unlockFailure) {
                        connection.abort(Runnable::run);
                        throw unlockFailure;
                    }
                }
            }
        });
        return proxy.getProxy();
    }

    private void recoverInterruptedExecutions(Connection connection) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (var statement = connection.createStatement()) {
            // The exclusive lock proves no cooperating launcher is still executing.
            // Limit repair to this module's jobs; never edit business plan/message rows.
            // characterEventSendJob: 캐릭터 이벤트 메시지 발송 (S15P31C109-418)
            String interrupted = """
                    SELECT e.job_execution_id FROM batch.batch_job_execution e
                    JOIN batch.batch_job_instance i USING (job_instance_id)
                    WHERE i.job_name IN ('proactiveSendJob', 'proactiveScanJob', 'characterEventSendJob')
                      AND e.status IN ('STARTING', 'STARTED', 'STOPPING')
                    """;
            statement.executeUpdate("""
                    UPDATE batch.batch_step_execution SET status='FAILED', exit_code='FAILED',
                      exit_message='Recovered interrupted Batch execution under exclusive database lock',
                      end_time=CURRENT_TIMESTAMP, last_updated=CURRENT_TIMESTAMP, version=version+1
                    WHERE status IN ('STARTING', 'STARTED', 'STOPPING') AND job_execution_id IN (
                    """ + interrupted + ")");
            int count = statement.executeUpdate("""
                    UPDATE batch.batch_job_execution SET status='FAILED', exit_code='FAILED',
                      exit_message='Recovered interrupted Batch execution under exclusive database lock',
                      end_time=CURRENT_TIMESTAMP, last_updated=CURRENT_TIMESTAMP, version=version+1
                    WHERE job_execution_id IN (
                    """ + interrupted + ")");
            connection.commit();
            if (count > 0) log.warn("Recovered {} interrupted Batch executions as FAILED; committed business data preserved", count);
        } catch (SQLException error) {
            connection.rollback();
            throw error;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }
}
