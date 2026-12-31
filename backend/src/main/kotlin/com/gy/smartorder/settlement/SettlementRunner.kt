package com.gy.smartorder.settlement

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.batch.core.BatchStatus
import org.springframework.batch.core.job.Job
import org.springframework.batch.core.job.parameters.JobParameters
import org.springframework.batch.core.job.parameters.JobParametersBuilder
import org.springframework.batch.core.launch.JobOperator
import org.springframework.batch.core.repository.JobRepository
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 아직 마감하지 않은 날을 오래된 순서로 정산한다. 여러 서버에서 함께 불러도 된다. */
@Component
class SettlementRunner(
    private val job: Job,
    private val jobOperator: JobOperator,
    private val jobRepository: JobRepository,
    private val days: SettlementDayRepository,
    private val transactions: TransactionTemplate,
    issues: ReconciliationIssueRepository,
    meterRegistry: MeterRegistry,
    @Value("\${settlement.stale-after}") private val staleAfter: Duration,
) {
    companion object {
        private val log = LoggerFactory.getLogger(SettlementRunner::class.java)
    }

    private val closedCounter = meterRegistry.counter("smartorder.settlement.runs", "result", "closed")
    private val failedCounter = meterRegistry.counter("smartorder.settlement.runs", "result", "failed")

    init {
        Gauge.builder("smartorder.settlement.open.issues", issues) { it.countByResolvedAtIsNull().toDouble() }
            .description("PG 기록과 맞지 않아 정산에서 빠진 거래").register(meterRegistry)
    }

    /**
     * [from]부터 [until]까지 가운데 마지막으로 마감한 다음 날부터 차례로 정산하고, 이번에 마감한 날을 돌려준다.
     * 환불은 원래 승인이 먼저 정산돼 있어야 뺄 수 있으므로, 한 날이 끝나지 않으면 다음 날로 넘어가지 않는다.
     */
    fun closeDue(from: LocalDate, until: LocalDate): List<LocalDate> {
        val start = maxOf(from, days.findLastClosedDate()?.plusDays(1) ?: from)
        return generateSequence(start) { it.plusDays(1) }.takeWhile { it <= until }.takeWhile { close(it) }.toList()
    }

    private fun close(date: LocalDate): Boolean {
        val parameters = JobParametersBuilder().addLocalDate(SettlementJobConfig.BUSINESS_DATE, date).toJobParameters()
        return try {
            if (isRunningElsewhere(parameters)) return false
            allowRestart(parameters)
            transactions.executeWithoutResult { days.createIfAbsent(date) }
            val execution = jobOperator.start(job, parameters)
            val closed = execution.status == BatchStatus.COMPLETED
            if (closed) {
                closedCounter.increment()
                log.info("settlement closed date={}", date)
            } else {
                failedCounter.increment()
                log.error("settlement failed date={} status={}", date, execution.status, execution.allFailureExceptions.firstOrNull())
            }
            closed
        } catch (ex: Exception) {
            // 다른 서버와 겹쳐 시작하면 배치 기록의 제약이나 중복 실행 검사에 걸려 여기로 온다. 다음 주기에 다시 본다.
            log.warn("settlement not started date={} reason={}", date, ex.toString())
            false
        }
    }

    /**
     * 실행 중인 배치가 있으면 true. [staleAfter] 동안 진행 기록이 없으면 서버가 죽은 것으로 보고 실패로 바꿔 이어받는다.
     * 멈췄다 살아난 옛 실행은 바뀐 실행 기록의 버전에 걸려 그 묶음을 커밋하지 못한다.
     */
    private fun isRunningElsewhere(parameters: JobParameters): Boolean {
        val last = jobRepository.getLastJobExecution(SettlementJobConfig.JOB_NAME, parameters) ?: return false
        if (!last.isRunning) return false
        val lastSign = (last.stepExecutions.map { it.lastUpdated } + last.lastUpdated + last.createTime).filterNotNull().max()
        if (lastSign.isAfter(LocalDateTime.now().minus(staleAfter))) return true
        log.warn("settlement execution looks dead, recovering executionId={} lastSign={}", last.id, lastSign)
        jobOperator.recover(last)
        return false
    }

    /**
     * Spring Batch는 커밋 결과를 알 수 없는 실행(UNKNOWN)이 하나라도 있으면 다시 시작하지 않는다. 멈췄다 살아난 옛 실행도 이렇게 끝난다.
     * 여기서는 정산일 행 잠금과 유니크 제약이 같은 거래를 한 번만 반영하므로 실패로 바꿔 이어서 돌린다.
     */
    private fun allowRestart(parameters: JobParameters) {
        val instance = jobRepository.getJobInstance(SettlementJobConfig.JOB_NAME, parameters) ?: return
        jobRepository.getJobExecutions(instance).forEach { execution ->
            execution.stepExecutions.filter { it.status == BatchStatus.UNKNOWN }.forEach {
                it.setStatus(BatchStatus.FAILED)
                jobRepository.update(it)
            }
            if (execution.status == BatchStatus.UNKNOWN) {
                execution.setStatus(BatchStatus.FAILED)
                jobRepository.update(execution)
            }
        }
    }
}

/**
 * 매일 새벽 4시부터 10분마다 어제까지 마감됐는지 본다. 실패하거나 서버가 꺼져 있던 날도 다음 주기에 이어서 처리한다.
 * 정산은 오래 걸릴 수 있어 따로 둔 스레드에서 돌린다. 예약 작업 스레드는 하나뿐이라 붙잡으면 SSE 신호와 주문 만료가 멈춘다.
 */
@Component
class SettlementScheduler(
    private val runner: SettlementRunner,
    @Value("\${settlement.start-date:}") startDate: String,
) : DisposableBean {
    private val startDate: LocalDate? = startDate.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
    private val running = AtomicBoolean()
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "settlement").apply { isDaemon = true } }

    @Scheduled(cron = "0 */10 4-23 * * *", zone = "Asia/Seoul")
    fun tick() {
        val from = startDate ?: return
        if (!running.compareAndSet(false, true)) return
        executor.execute {
            try {
                runner.closeDue(from, LocalDate.now(SettlementService.KST).minusDays(1))
            } finally {
                running.set(false)
            }
        }
    }

    override fun destroy() {
        executor.shutdown()
    }
}
