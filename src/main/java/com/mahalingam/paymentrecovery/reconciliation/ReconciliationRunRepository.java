package com.mahalingam.paymentrecovery.reconciliation;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationRunRepository {

    private final JdbcClient jdbc;

    public ReconciliationRunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A normal run takes seconds, so one that is RUNNING for more than 10 minutes has crashed. */
    public int failCrashedRuns() {
        return jdbc.sql("""
                UPDATE reconciliation_runs
                SET status = 'FAILED', finished_at = now(), last_error = 'Still RUNNING after 10 minutes'
                WHERE status = 'RUNNING' AND started_at < now() - interval '10 minutes'
                """)
                .update();
    }

    /** Adds our RUNNING row and returns its id. Empty if another run is RUNNING: the unique index stops us. */
    public Optional<Long> start() {
        return jdbc.sql("""
                INSERT INTO reconciliation_runs DEFAULT VALUES
                ON CONFLICT (status) WHERE status = 'RUNNING' DO NOTHING
                RETURNING id
                """)
                .query(Long.class)
                .optional();
    }

    public Optional<RunSummary> findLast() {
        return jdbc.sql("""
                SELECT status, orders_checked, orders_recovered, orders_expired, last_error
                FROM reconciliation_runs
                ORDER BY id DESC
                LIMIT 1
                """)
                .query(RunSummary.class)
                .optional();
    }

    /** Changes nothing if this run was already marked FAILED because it took too long. */
    void finish(long runId, RunStatus status, RunCounts counts, String error) {
        jdbc.sql("""
                UPDATE reconciliation_runs
                SET status = ?, orders_checked = ?, orders_recovered = ?, orders_expired = ?,
                    last_error = ?, finished_at = now()
                WHERE id = ? AND status = 'RUNNING'
                """)
                .params(status.name(), counts.checked, counts.recovered, counts.expired, error, runId)
                .update();
    }
}
