package com.gy.smartorder.settlement

import com.gy.smartorder.payment.PaymentTransactions
import com.gy.smartorder.payment.PgTransaction
import org.springframework.batch.core.configuration.annotation.StepScope
import org.springframework.batch.core.job.Job
import org.springframework.batch.core.job.builder.JobBuilder
import org.springframework.batch.core.repository.JobRepository
import org.springframework.batch.core.scope.context.ChunkContext
import org.springframework.batch.core.step.Step
import org.springframework.batch.core.step.builder.StepBuilder
import org.springframework.batch.infrastructure.item.Chunk
import org.springframework.batch.infrastructure.item.ExecutionContext
import org.springframework.batch.infrastructure.item.ItemStreamReader
import org.springframework.batch.infrastructure.item.ItemWriter
import org.springframework.batch.infrastructure.repeat.RepeatStatus
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import java.time.LocalDate

/**
 * 하루 정산 배치(docs/adr/0018). 정산일 하나가 실행 하나이고, 중단되면 끝난 단계는 건너뛰고 멈춘 곳부터 이어 간다.
 * PG 거래 맞추기, 전에 어긋난 거래 다시 맞추기, PG에 없는 우리 기록 찾기, 매장별 합계와 마감 순서다.
 */
@Configuration
class SettlementJobConfig(
    private val jobRepository: JobRepository,
    private val transactionManager: PlatformTransactionManager,
    private val service: SettlementService,
) {
    companion object {
        const val JOB_NAME = "dailySettlement"
        const val BUSINESS_DATE = "businessDate"
        private const val LAST_ISSUE_ID = "lastIssueId"
    }

    @Bean
    fun dailySettlementJob(
        reader: PgTransactionReader,
        writer: PgTransactionWriter,
        @Value("\${settlement.chunk-size}") chunkSize: Int,
    ): Job = JobBuilder(JOB_NAME, jobRepository)
        .start(
            StepBuilder("matchPgTransactions", jobRepository)
                .chunk<PgTransaction, PgTransaction>(chunkSize)
                .transactionManager(transactionManager)
                .reader(reader)
                .writer(writer)
                .build(),
        )
        .next(
            tasklet("recheckOpenIssues") { date, context ->
                val state = context.stepContext.stepExecution.executionContext
                val last = service.recheckOpenIssues(date, state.getLong(LAST_ISSUE_ID, 0))
                last?.let { state.putLong(LAST_ISSUE_ID, it) }
                last != null
            },
        )
        .next(tasklet("recordMissingInPg") { date, _ -> service.recordMissingInPg(date) > 0 })
        .next(
            tasklet("closeDay") { date, _ ->
                service.close(date)
                false
            },
        )
        .build()

    /** [work]가 true를 돌려주는 동안 되풀이한다. 한 번마다 트랜잭션 하나다. */
    private fun tasklet(name: String, work: (LocalDate, ChunkContext) -> Boolean): Step =
        StepBuilder(name, jobRepository)
            .tasklet({ _, context ->
                val date = context.stepContext.jobParameters[BUSINESS_DATE] as LocalDate
                if (work(date, context)) RepeatStatus.CONTINUABLE else RepeatStatus.FINISHED
            }, transactionManager)
            .build()
}

/** PG 거래를 한 쪽씩 읽는다. 커밋한 마지막 거래 키를 배치 기록에 남겨, 다시 시작하면 그다음부터 읽는다. */
@Component
@StepScope
class PgTransactionReader(
    private val transactions: PaymentTransactions,
    @Value("#{jobParameters['businessDate']}") private val date: LocalDate,
    @Value("\${settlement.chunk-size}") private val pageSize: Int,
) : ItemStreamReader<PgTransaction> {
    private var page = ArrayDeque<PgTransaction>()
    private var lastKey: String? = null
    private var lastPage = false

    override fun open(executionContext: ExecutionContext) {
        lastKey = if (executionContext.containsKey(LAST_KEY)) executionContext.getString(LAST_KEY) else null
    }

    override fun read(): PgTransaction? {
        if (page.isEmpty() && !lastPage) {
            page = ArrayDeque(transactions.list(date, lastKey, pageSize))
            lastPage = page.size < pageSize
        }
        return page.removeFirstOrNull()?.also { lastKey = it.transactionKey }
    }

    override fun update(executionContext: ExecutionContext) {
        lastKey?.let { executionContext.putString(LAST_KEY, it) }
    }

    private companion object {
        const val LAST_KEY = "lastPgTransactionKey"
    }
}

@Component
@StepScope
class PgTransactionWriter(
    private val service: SettlementService,
    @Value("#{jobParameters['businessDate']}") private val date: LocalDate,
) : ItemWriter<PgTransaction> {
    override fun write(chunk: Chunk<out PgTransaction>) = service.match(date, chunk.items)
}
