package dev.ledgerline.reconciliation.adapter.batch;

import dev.ledgerline.observability.HandOver;
import dev.ledgerline.reconciliation.adapter.batch.DayWork.Posted;
import dev.ledgerline.reconciliation.application.ItemStore.Answer;
import dev.ledgerline.reconciliation.application.Payments.Unresolved;
import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.Candidates;
import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.reconciliation.domain.LinePosition;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.SettlementFormat;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.ChunkOrientedStepBuilder;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.file.FlatFileItemReader;
import org.springframework.batch.infrastructure.item.file.builder.FlatFileItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The reconciliation job (ADR-0025): one run per tenant and settlement day.
 *
 * <p>Two kinds of chunk steps. Those that only use our database run in its transactions: a chunk's
 * work and how far it got are saved together. Those that call other services have no transaction
 * open while they wait. They may do a chunk again after a crash, so everything they do can be
 * repeated without a second effect.
 */
@Configuration(proxyBeanMethods = false)
class ReconciliationJobConfiguration {

    static final String JOB = "reconciliation";
    private static final String IMPORT = "importLines";
    /** In the job's execution context: the downloaded file. */
    private static final String FILE = "file";
    /** How many postings are sent before their results are saved. */
    private static final int POSTINGS = 50;

    private final JobRepository repository;
    private final PlatformTransactionManager database;
    private final int chunkSize;
    private final int inquiries;
    private final RetryPolicy retry;

    ReconciliationJobConfiguration(
            JobRepository repository,
            PlatformTransactionManager database,
            @Value("${reconciliation.chunk-size}") int chunkSize,
            @Value("${reconciliation.inquiries}") int inquiries,
            @Value("${reconciliation.retry.attempts}") int attempts,
            @Value("${reconciliation.retry.first-pause}") Duration firstPause) {
        this.repository = repository;
        this.database = database;
        this.chunkSize = chunkSize;
        this.inquiries = inquiries;
        this.retry = RetryPolicy.builder()
                .includes(Unavailable.class)
                .maxRetries(attempts - 1L)
                .delay(firstPause)
                .multiplier(2)
                .build();
    }

    @Bean
    Job reconciliationJob(
            DayWork work,
            FlatFileItemReader<SettlementLine> lines,
            CursorReader<LedgerTransaction, UUID> recorded,
            CursorReader<SettlementLine, LinePosition> linesWithoutBook,
            CursorReader<BookItem, UUID> onUsWithoutLine,
            CursorReader<Candidates, MatchKey> candidates,
            CursorReader<Posting, UUID> pending,
            CursorReader<Unresolved, UUID> unresolved) {
        return new JobBuilder(JOB, repository)
                .listener(deletesTheFile())
                .start(fetchFile(work))
                .next(inDatabase(this.<SettlementLine, SettlementLine>chunks(IMPORT, chunkSize))
                        .reader(lines)
                        .writer(chunk -> work.addLines(chunk.getItems()))
                        .build())
                .next(withCalls(this.<LedgerTransaction, LedgerTransaction>chunks("loadBooks", chunkSize))
                        .reader(recorded)
                        .writer(chunk -> work.addBooks(chunk.getItems()))
                        .build())
                .next(withCalls(this.<SettlementLine, Answer>chunks("askAboutLines", inquiries))
                        .reader(linesWithoutBook)
                        .processor(work::askAbout)
                        .writer(chunk -> work.saveAnswers(chunk.getItems()))
                        .taskExecutor(manyAtOnce())
                        .build())
                .next(withCalls(this.<BookItem, BookItem>chunks("askAboutBooks", inquiries))
                        .reader(onUsWithoutLine)
                        .processor(work::onlyIfNoPayment)
                        .writer(chunk -> work.ignore(chunk.getItems()))
                        .taskExecutor(manyAtOnce())
                        .build())
                .next(inDatabase(this.<Candidates, Candidates>chunks("match", chunkSize))
                        .reader(candidates)
                        .writer(chunk -> work.match(chunk.getItems()))
                        .build())
                .next(task("preparePayout", work::preparePayout))
                .next(withCalls(this.<Posting, Posted>chunks("post", POSTINGS))
                        .reader(pending)
                        .processor(work::post)
                        .writer(chunk -> work.savePosted(chunk.getItems()))
                        .build())
                .next(withCalls(this.<Unresolved, Unresolved>chunks("tellUnresolved", inquiries))
                        .reader(unresolved)
                        .writer(chunk -> work.tell(chunk.getItems()))
                        .build())
                .next(task("complete", work::complete))
                .build();
    }

    private <I, O> ChunkOrientedStepBuilder<I, O> chunks(String name, int size) {
        return new StepBuilder(name, repository).chunk(size);
    }

    private <I, O> ChunkOrientedStepBuilder<I, O> inDatabase(ChunkOrientedStepBuilder<I, O> step) {
        return step.transactionManager(database);
    }

    /** Tries again if another service hiccups. If it stays away the run stops, and goes on at the next one. */
    private <I, O> ChunkOrientedStepBuilder<I, O> withCalls(ChunkOrientedStepBuilder<I, O> step) {
        return step.faultTolerant().retryPolicy(retry);
    }

    private SimpleAsyncTaskExecutor manyAtOnce() {
        SimpleAsyncTaskExecutor threads = new SimpleAsyncTaskExecutor("inquiry-");
        threads.setVirtualThreads(true);
        threads.setTaskDecorator(HandOver.decorator());
        threads.setConcurrencyLimit(inquiries);
        return threads;
    }

    /** The retry policy of a chunk step doesn't exist for a single task, so it is applied here. */
    private Step task(String name, Runnable work) {
        return new StepBuilder(name, repository)
                .tasklet((_, _) -> {
                    new RetryTemplate(retry).invoke(work);
                    return RepeatStatus.FINISHED;
                })
                .build();
    }

    /**
     * The downloaded file isn't kept, so a run that goes on after a failure downloads it again, unless
     * all of it was imported.
     */
    private Step fetchFile(DayWork work) {
        return new StepBuilder("fetchFile", repository)
                .tasklet((_, context) -> {
                    JobExecution job =
                            context.getStepContext().getStepExecution().getJobExecution();
                    StepExecution imported = repository.getLastStepExecution(job.getJobInstance(), IMPORT);
                    if (imported == null || imported.getStatus() != BatchStatus.COMPLETED) {
                        Path file = new RetryTemplate(retry).invoke(work::fetchFile);
                        job.getExecutionContext().putString(FILE, file.toString());
                    }
                    return RepeatStatus.FINISHED;
                })
                .allowStartIfComplete(true)
                .build();
    }

    private static JobExecutionListener deletesTheFile() {
        return new JobExecutionListener() {
            @Override
            public void afterJob(JobExecution job) {
                String file = job.getExecutionContext().getString(FILE, "");
                try {
                    if (!file.isEmpty()) {
                        var _ = Files.deleteIfExists(Path.of(file));
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    @Bean
    @StepScope
    FlatFileItemReader<SettlementLine> lines(
            @Value("#{jobExecutionContext['" + FILE + "']}") String file,
            @Value("#{jobParameters['day']}") LocalDate day) {
        return new FlatFileItemReaderBuilder<SettlementLine>()
                .name("lines")
                .resource(new FileSystemResource(file))
                .encoding(StandardCharsets.UTF_8.name())
                .linesToSkip(1)
                // The last line, which only says how many there are. The whole file was checked before.
                .comments("#END")
                // The file's own numbers start with the header.
                .lineMapper((text, number) -> SettlementFormat.line(day, number - 1, text))
                .build();
    }

    @Bean
    @StepScope
    CursorReader<LedgerTransaction, UUID> recorded(DayWork work) {
        return new CursorReader<>(last -> work.recordedAfter(last, chunkSize), LedgerTransaction::id, UUID::fromString);
    }

    @Bean
    @StepScope
    CursorReader<SettlementLine, LinePosition> linesWithoutBook(DayWork work) {
        return new CursorReader<>(
                last -> work.linesWithoutBookAfter(last, chunkSize), SettlementLine::position, LinePosition::parse);
    }

    @Bean
    @StepScope
    CursorReader<BookItem, UUID> onUsWithoutLine(DayWork work) {
        return new CursorReader<>(
                last -> work.onUsWithoutLineAfter(last, chunkSize), BookItem::transactionId, UUID::fromString);
    }

    @Bean
    @StepScope
    CursorReader<Candidates, MatchKey> candidates(DayWork work) {
        return new CursorReader<>(last -> work.candidatesAfter(last, chunkSize), Candidates::key, MatchKey::new);
    }

    @Bean
    @StepScope
    CursorReader<Posting, UUID> pending(DayWork work) {
        return new CursorReader<>(last -> work.pendingAfter(last, POSTINGS), Posting::id, UUID::fromString);
    }

    @Bean
    @StepScope
    CursorReader<Unresolved, UUID> unresolved(DayWork work) {
        return new CursorReader<>(last -> work.unresolvedAfter(last, chunkSize), Unresolved::id, UUID::fromString);
    }
}
