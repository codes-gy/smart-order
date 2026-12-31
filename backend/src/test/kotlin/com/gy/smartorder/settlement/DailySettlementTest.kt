package com.gy.smartorder.settlement

import com.gy.smartorder.payment.PaymentTransactionType.REFUND
import com.gy.smartorder.payment.PaymentTransactionType.SALE
import com.gy.smartorder.payment.PgTransaction
import com.gy.smartorder.store.Store
import com.gy.smartorder.support.runConcurrently
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.batch.core.BatchStatus
import org.springframework.batch.core.job.parameters.JobParametersBuilder
import org.springframework.batch.core.repository.JobRepository
import org.springframework.batch.infrastructure.item.ExecutionContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 하루 정산과 결제 대사(docs/adr/0018). PG 장부([PgLedger])와 우리 결제 기록을 따로 만들어 어긋난 상황을 재현한다.
 * 수수료율 3%, 한 번에 처리하는 거래 3건. 환경변수로 PostgreSQL에서도 돌린다.
 */
@SpringBootTest(properties = ["settlement.fee-basis-points=300", "settlement.chunk-size=3"])
@ActiveProfiles("test")
@Import(SettlementTestConfig::class)
class DailySettlementTest @Autowired constructor(
    private val runner: SettlementRunner,
    private val service: SettlementService,
    private val fixture: SettlementFixture,
    private val items: SettlementItemRepository,
    private val issues: ReconciliationIssueRepository,
    private val settlements: StoreSettlementRepository,
    private val days: SettlementDayRepository,
    private val jobRepository: JobRepository,
    private val jdbc: JdbcTemplate,
) {
    private val day = LocalDate.of(2026, 12, 1)
    private val next = day.plusDays(1)

    @BeforeEach
    fun setUp() = fixture.reset()

    private fun close(date: LocalDate) = runner.closeDue(date, date)

    private fun settlement(store: Store, date: LocalDate = day) =
        settlements.findAll().single { it.storeId == store.id && it.businessDate == date }

    /** 배치 기록을 하루 전 것으로 바꿔 서버가 죽은 것처럼 보이게 한다. */
    private fun makeStale() {
        jdbc.update("update batch_job_execution set last_updated = last_updated - interval '1' day, create_time = create_time - interval '1' day")
        jdbc.update("update batch_step_execution set last_updated = last_updated - interval '1' day")
    }

    private fun openIssues() = issues.findAll().filter { it.resolvedAt == null }

    // [정상]

    @Test
    fun `매장별로 승인에서 환불과 수수료를 뺀 금액을 정산한다`() {
        val (a, b) = fixture.store() to fixture.store()
        fixture.sale(a, 10_000, day)
        fixture.sale(a, 4_500, day)
        fixture.sale(a, 5_500, day).also {
            fixture.ourRefund(it, day.atTime(13, 0))
            fixture.pgRefund(day, it)
        }
        fixture.sale(b, 3_000, day)

        assertThat(close(day)).containsExactly(day)

        with(settlement(a)) {
            assertThat(saleCount).isEqualTo(3)
            assertThat(saleAmount).isEqualTo(20_000)
            assertThat(refundCount).isEqualTo(1)
            assertThat(refundAmount).isEqualTo(5_500)
            assertThat(fee).isEqualTo(300 + 135) // 환불한 5,500원의 수수료 165원은 돌려받는다
            assertThat(payoutAmount).isEqualTo(14_500 - 435)
        }
        assertThat(settlement(b).payoutAmount).isEqualTo(2_910)
        assertThat(openIssues()).isEmpty()
    }

    @Test
    fun `지난 날의 승인을 오늘 환불하면 마감한 날은 그대로 두고 오늘 정산에서 뺀다`() {
        val store = fixture.store()
        val payment = fixture.sale(store, 10_000, day)
        close(day)
        fixture.ourRefund(payment, next.atTime(9, 0))
        fixture.pgRefund(next, payment)

        close(next)

        assertThat(settlement(store, day).payoutAmount).isEqualTo(9_700)
        assertThat(settlement(store, next).payoutAmount).isEqualTo(-9_700)
    }

    // [실패] 기록이 어긋남

    @Test
    fun `금액이 다르거나 한쪽에만 있는 거래는 정산하지 않고 이유와 함께 남긴다`() {
        val store = fixture.store()
        fixture.sale(store, 1_000, day)
        val wrongAmount = fixture.ourPayment(store, 2_000, day.atTime(10, 0)).also { fixture.pgSale(day, it, amount = 2_100) }
        val onlyOurs = fixture.ourPayment(store, 3_000, day.atTime(10, 0))
        fixture.pg(day, "pg-only", SALE, 4_000)
        val refundPending = fixture.sale(store, 5_000, day).also { fixture.pgRefund(day, it) }
        val twice = fixture.sale(store, 6_000, day).also { fixture.pgSale(day, it) }

        close(day)

        assertThat(openIssues().map { Triple(it.paymentKey, it.type, it.reason) }).containsExactlyInAnyOrder(
            Triple(wrongAmount.paymentKey, SALE, IssueReason.AMOUNT_MISMATCH),
            Triple(onlyOurs.paymentKey, SALE, IssueReason.ONLY_IN_OURS),
            Triple("pg-only", SALE, IssueReason.ONLY_IN_PG),
            Triple(refundPending.paymentKey, REFUND, IssueReason.ONLY_IN_PG),
            Triple(twice.paymentKey, SALE, IssueReason.DUPLICATE_IN_PG),
        )
        assertThat(settlement(store).saleAmount).isEqualTo(12_000)
        with(openIssues().single { it.reason == IssueReason.AMOUNT_MISMATCH }) {
            assertThat(pgAmount).isEqualTo(2_100)
            assertThat(ourAmount).isEqualTo(2_000)
        }
    }

    @Test
    fun `어긋난 거래가 나중에 맞으면 맞은 날 정산에 한 번만 넣고 해결로 바꾼다`() {
        val store = fixture.store()
        val payment = fixture.sale(store, 10_000, day)
        fixture.pgRefund(day, payment) // PG는 환불했지만 우리 쪽은 아직 실패로 남아 있다
        close(day)
        assertThat(settlement(store).payoutAmount).isEqualTo(9_700)
        fixture.ourRefund(payment, next.atTime(1, 0)) // 재시도가 성공해 환불로 바뀜

        close(next)
        close(next.plusDays(1))

        assertThat(openIssues()).isEmpty()
        assertThat(settlement(store, next).refundAmount).isEqualTo(10_000)
        assertThat(items.findAll().filter { it.type == REFUND }).hasSize(1)
    }

    @Test
    fun `승인이 정산된 적 없는 환불은 매장에서 빼지 않는다`() {
        val store = fixture.store()
        val old = fixture.ourPayment(store, 7_000, day.minusDays(30).atTime(10, 0))
        fixture.ourRefund(old, day.atTime(10, 0))
        fixture.pgRefund(day, old)

        close(day)

        assertThat(openIssues().single().reason).isEqualTo(IssueReason.SALE_NOT_SETTLED)
        assertThat(settlements.findAll()).isEmpty()
    }

    // [실패] 중단과 재실행

    @Test
    fun `중간에 PG가 멈추면 마감하지 않고, 다시 돌리면 멈춘 곳부터 이어서 한 번씩만 반영한다`() {
        val store = fixture.store()
        repeat(8) { fixture.sale(store, 1_000, day) }
        val listed = AtomicInteger()
        fixture.pg.beforeList = { if (listed.incrementAndGet() == 3) error("PG 응답 없음") }

        assertThat(close(day)).isEmpty()
        assertThat(items.count()).isEqualTo(6)
        assertThat(settlements.count()).isZero()
        val lastKey = items.findAll().maxBy { it.id }.pgTransactionKey

        fixture.pg.calls.clear()
        assertThat(close(day)).containsExactly(day)

        assertThat(fixture.pg.calls.first()).isEqualTo(day to lastKey)
        assertThat(settlement(store).saleCount).isEqualTo(8)
        assertThat(settlement(store).saleAmount).isEqualTo(8_000)
    }

    @Test
    fun `마감한 날을 다시 돌려도 PG를 다시 부르거나 금액이 바뀌지 않는다`() {
        val store = fixture.store()
        fixture.sale(store, 1_000, day)
        close(day)
        fixture.pg.calls.clear()

        assertThat(close(day)).isEmpty()

        assertThat(fixture.pg.calls).isEmpty()
        assertThat(settlement(store).saleAmount).isEqualTo(1_000)
    }

    @Test
    fun `서버가 죽어 실행 중으로 남은 배치는 오래되면 이어받고, 최근 것이면 기다린다`() {
        val store = fixture.store()
        fixture.sale(store, 1_000, day)
        val parameters = JobParametersBuilder().addLocalDate("businessDate", day).toJobParameters()
        val instance = jobRepository.createJobInstance(SettlementJobConfig.JOB_NAME, parameters)
        val dead = jobRepository.createJobExecution(instance, parameters, ExecutionContext())
        dead.setStatus(BatchStatus.STARTED)
        dead.setStartTime(LocalDateTime.now())
        jobRepository.update(dead)

        assertThat(close(day)).isEmpty()

        makeStale()
        assertThat(close(day)).containsExactly(day)
        assertThat(settlement(store).saleAmount).isEqualTo(1_000)
    }

    @Test
    fun `멈췄던 배치가 다른 서버의 마감 뒤에 살아나도 마감한 금액은 바뀌지 않는다`() {
        val store = fixture.store()
        repeat(5) { fixture.sale(store, 1_000, day) }
        var closedByOther: List<LocalDate>? = null
        fixture.pg.beforeList = { after ->
            // 첫 묶음을 커밋한 뒤 두 번째 쪽을 기다리는 사이, 다른 서버가 죽은 것으로 보고 이어받아 마감한다.
            if (after != null && closedByOther == null) {
                closedByOther = emptyList()
                closedByOther = CompletableFuture.supplyAsync {
                    makeStale()
                    close(day).also { fixture.sale(store, 9_000, day) } // 살아난 쪽은 새로 생긴 거래까지 읽는다
                }.get(30, TimeUnit.SECONDS)
            }
        }

        assertThat(close(day)).isEmpty()

        assertThat(closedByOther).containsExactly(day)
        assertThat(settlement(store).saleAmount).isEqualTo(5_000)
        assertThat(items.count()).isEqualTo(5)
    }

    @Test
    fun `이어받은 서버까지 실패하고 멈췄던 배치가 살아나도 다음 주기에 마감한다`() {
        val store = fixture.store()
        repeat(5) { fixture.sale(store, 1_000, day) }
        var takeover: List<LocalDate>? = null
        fixture.pg.beforeList = { after ->
            if (after != null && takeover == null) {
                takeover = emptyList()
                fixture.pg.beforeList = { error("PG 응답 없음") }
                takeover = CompletableFuture.supplyAsync {
                    makeStale()
                    close(day)
                }.get(30, TimeUnit.SECONDS)
                fixture.pg.beforeList = {}
            }
        }
        assertThat(close(day)).isEmpty()
        assertThat(takeover).isEmpty()

        assertThat(close(day)).containsExactly(day)

        assertThat(settlement(store).saleAmount).isEqualTo(5_000)
    }

    @Test
    fun `며칠 밀리면 오래된 날부터 차례로 마감하고, 실패한 날에서 멈춘다`() {
        val store = fixture.store()
        val dates = List(3) { day.plusDays(it.toLong()) }
        dates.forEach { fixture.sale(store, 1_000, it) }
        fixture.pg.beforeList = { if (fixture.pg.calls.last().first == dates[1]) error("PG 응답 없음") }

        assertThat(runner.closeDue(day, dates.last())).containsExactly(dates[0])
        fixture.pg.beforeList = {}
        assertThat(runner.closeDue(day, dates.last())).containsExactly(dates[1], dates[2])
    }

    @RepeatedTest(10)
    fun `여러 서버가 같은 날을 동시에 정산해도 거래와 매장 정산은 하나씩만 생긴다`() {
        val stores = List(3) { fixture.store() }
        stores.forEach { s -> repeat(4) { fixture.sale(s, 1_000, day) } }
        fixture.ourPayment(stores[0], 9_000, day.atTime(10, 0))

        val closed = runConcurrently(6) { close(day) }.map { it.getOrThrow() }
        close(day) // 겹쳐 시작하다 모두 물러났으면 다음 주기가 마감한다

        assertThat(closed.count { it.isNotEmpty() }).isLessThanOrEqualTo(1)
        assertThat(items.count()).isEqualTo(12)
        assertThat(settlements.findAll().map { it.saleAmount }).containsExactly(4_000, 4_000, 4_000)
        assertThat(issues.count()).isEqualTo(1)
        assertThat(days.findById(day).get().closedAt).isNotNull()
    }

    @RepeatedTest(10)
    fun `배치 기록의 중복 실행 검사가 뚫려도 같은 거래는 한 번만 반영된다`() {
        val store = fixture.store()
        val transactions = List(4) { fixture.sale(store, 1_000, day) }
            .map { PgTransaction("tx-${it.id}", it.paymentKey, SALE, it.amount) } + PgTransaction("tx-only", "pg-only", SALE, 500)
        jdbc.update("insert into settlement_day (business_date) values (?)", day)

        runConcurrently(6) { service.match(day, transactions) }.forEach { it.getOrThrow() }

        assertThat(items.count()).isEqualTo(4)
        assertThat(issues.count()).isEqualTo(1)
    }

    @Test
    fun `마감한 날에는 정산 내역도 어긋난 거래도 더할 수 없다`() {
        val store = fixture.store()
        close(day)
        val late = fixture.ourPayment(store, 1_000, day.atTime(10, 0))

        assertThatThrownBy { service.match(day, listOf(PgTransaction("late", late.paymentKey, SALE, 1_000))) }
            .isInstanceOf(IllegalStateException::class.java)
        assertThatThrownBy { service.recordMissingInPg(day) }.isInstanceOf(IllegalStateException::class.java)

        assertThat(items.count()).isZero()
        assertThat(issues.count()).isZero()
    }

    // [경계]

    @Test
    fun `거래가 없는 날도 마감하고 매장 정산은 만들지 않는다`() {
        assertThat(close(day)).containsExactly(day)
        assertThat(settlements.count()).isZero()
    }

    @Test
    fun `정산일은 PG 시각을 따른다, 자정 직후에 저장한 승인도 전날 거래로 맞춘다`() {
        val store = fixture.store()
        val payment = fixture.ourPayment(store, 1_000, next.atTime(0, 0, 1))
        fixture.pgSale(day, payment)

        close(day)
        close(next)

        assertThat(settlement(store, day).saleAmount).isEqualTo(1_000)
        assertThat(issues.count()).isZero()
    }

    @Test
    fun `하루의 끝과 시작은 한국 시각 자정이다`() {
        val store = fixture.store()
        val last = fixture.ourPayment(store, 1_000, day.atTime(23, 59, 59))
        fixture.ourPayment(store, 1_000, next.atStartOfDay())
        fixture.ourPayment(store, 1_000, day.minusDays(1).atTime(23, 59, 59))

        close(day)

        assertThat(openIssues().map { it.paymentKey }).containsExactly(last.paymentKey)
    }

    @Test
    fun `하루 합계가 Int 범위를 넘어도 금액이 맞다`() {
        val store = fixture.store()
        repeat(3) { fixture.sale(store, 1_500_000_000, day) }

        close(day)

        assertThat(settlement(store).saleAmount).isEqualTo(4_500_000_000)
        assertThat(settlement(store).fee).isEqualTo(135_000_000)
    }

    @Test
    fun `수수료는 원 미만을 버리고, 환불하면 승인 때 뗀 수수료를 그대로 돌려준다`() {
        val store = fixture.store()
        val payment = fixture.sale(store, 1_999, day) // 59.97원
        fixture.ourRefund(payment, day.atTime(15, 0))
        fixture.pgRefund(day, payment)

        close(day)

        assertThat(items.findAll().map { it.fee }).containsExactlyInAnyOrder(59, -59)
        assertThat(settlement(store).payoutAmount).isZero()
    }
}
