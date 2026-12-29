package com.mahalingam.paymentrecovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

/** The only test with the timer on. DirtiesContext stops the timer before other tests run. */
@SpringBootTest(properties = "app.scheduling.enabled=true")
@ActiveProfiles("test")
@DirtiesContext
class SchedulingConfigTest {

    @Autowired
    ThreadPoolTaskScheduler scheduler;

    @Autowired
    ScheduledTaskHolder scheduledTasks;

    @Test
    void schedulerHasTwoThreads() {
        assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(2);
    }

    @Test
    void workerRunsEveryTwoSeconds() {
        assertThat(scheduledTasks.getScheduledTasks()).anySatisfy(scheduled -> {
            assertThat(scheduled.toString()).contains("WebhookWorker.processWaitingEvents");
            assertThat(((FixedDelayTask) scheduled.getTask()).getIntervalDuration())
                    .isEqualTo(Duration.ofSeconds(2));
        });
    }

    @Test
    void reconciliationJobRunsEvery15Minutes() {
        assertThat(scheduledTasks.getScheduledTasks()).anySatisfy(scheduled -> {
            assertThat(scheduled.toString()).contains("ReconciliationJob.run");
            assertThat(((FixedRateTask) scheduled.getTask()).getIntervalDuration())
                    .isEqualTo(Duration.ofMinutes(15));
        });
    }
}
