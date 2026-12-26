package dev.ledgerline.reconciliation.adapter.batch;

import dev.ledgerline.reconciliation.application.DayRun;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobExecutionException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.stereotype.Component;

/**
 * Runs the job for a day. To Spring Batch the tenant and the day identify a job instance: starting
 * it again after a failure goes on with the step that didn't finish.
 */
@Component
class BatchDayRun implements DayRun {

    private static final Logger LOG = LoggerFactory.getLogger(BatchDayRun.class);

    private final JobOperator operator;
    private final JobRepository repository;
    private final Job job;

    BatchDayRun(JobOperator operator, JobRepository repository, Job job) {
        this.operator = operator;
        this.repository = repository;
        this.job = job;
    }

    @Override
    public void run(TenantId tenant, LocalDate day) {
        JobParameters parameters = new JobParametersBuilder()
                .addString("tenant", tenant.toString())
                .addLocalDate("day", day)
                .toJobParameters();
        JobExecution last = repository.getLastJobExecution(job.getName(), parameters);
        if (last != null) {
            makeRestartable(last);
        }
        JobExecution execution;
        try {
            execution = operator.start(job, parameters);
        } catch (JobExecutionException e) {
            throw new Failed("the job for " + day + " can't be started: " + e.getMessage(), e);
        }
        if (execution.getStatus() != BatchStatus.COMPLETED) {
            throw failure(execution);
        }
    }

    /**
     * Spring Batch won't restart a run that still says it is running, or one whose last commit may or
     * may not have worked. Both are safe here. We hold the tenant's lock, so whoever ran it is gone.
     * And a chunk's work is either saved together with its position, or can be done twice.
     */
    private void makeRestartable(JobExecution last) {
        if (last.getStatus().isRunning()) {
            LOG.warn("Going on with a run that was cut off: {}", last);
            var _ = operator.recover(last);
        } else if (last.getStatus() == BatchStatus.UNKNOWN) {
            LOG.warn("Going on with a run whose last commit is in doubt: {}", last);
            for (StepExecution step : last.getStepExecutions()) {
                if (step.getStatus() == BatchStatus.UNKNOWN) {
                    step.setStatus(BatchStatus.FAILED);
                    repository.update(step);
                }
            }
            last.setStatus(BatchStatus.FAILED);
            repository.update(last);
        }
    }

    private static Failed failure(JobExecution execution) {
        List<Throwable> causes = execution.getAllFailureExceptions();
        if (causes.isEmpty()) {
            return new Failed("the job ended as " + execution.getStatus(), null);
        }
        // Our own exceptions say what is wrong. Around them is Spring Batch's, below may be the JDK's.
        Throwable told = causes.getFirst();
        for (Throwable cause = told; cause != null; cause = cause.getCause()) {
            if (cause.getClass().getName().startsWith("dev.ledgerline.") || cause.getCause() == null) {
                told = cause;
                break;
            }
        }
        return new Failed(told.getMessage(), causes.getFirst());
    }
}
