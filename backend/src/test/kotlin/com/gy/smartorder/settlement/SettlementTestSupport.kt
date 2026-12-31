package com.gy.smartorder.settlement

import com.gy.smartorder.order.Order
import com.gy.smartorder.order.OrderRepository
import com.gy.smartorder.payment.Payment
import com.gy.smartorder.payment.PaymentRepository
import com.gy.smartorder.payment.PaymentStatus
import com.gy.smartorder.payment.PaymentTransactionType
import com.gy.smartorder.payment.PaymentTransactions
import com.gy.smartorder.payment.PgTransaction
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import jakarta.persistence.EntityManager
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** 우리 DB와 따로 노는 PG 장부. 두 기록이 어긋난 상황을 만들려면 PG가 우리 DB를 읽으면 안 된다. */
class PgLedger : PaymentTransactions {
    private val days = ConcurrentHashMap<LocalDate, MutableList<PgTransaction>>()
    val calls = CopyOnWriteArrayList<Pair<LocalDate, String?>>()

    /** 목록을 돌려주기 직전에 부른다. 예외를 던지면 PG 장애가 된다. */
    @Volatile
    var beforeList: (after: String?) -> Unit = {}

    fun add(date: LocalDate, tx: PgTransaction) {
        days.computeIfAbsent(date) { CopyOnWriteArrayList() } += tx
    }

    fun reset() {
        days.clear()
        calls.clear()
        beforeList = {}
    }

    override fun list(date: LocalDate, after: String?, limit: Int): List<PgTransaction> {
        calls += date to after
        beforeList(after)
        val all = days[date].orEmpty()
        return all.drop(if (after == null) 0 else all.indexOfFirst { it.transactionKey == after } + 1).take(limit)
    }
}

class SettlementFixture(
    private val storeRepository: StoreRepository,
    private val orderRepository: OrderRepository,
    private val paymentRepository: PaymentRepository,
    private val jdbc: JdbcTemplate,
    private val entityManager: EntityManager,
    private val tx: TransactionTemplate,
    val pg: PgLedger,
) {
    private val sequence = AtomicLong(System.nanoTime())
    private val kst = ZoneId.of("Asia/Seoul")

    /** 같은 DB를 쓰는 다른 테스트의 결제가 섞이지 않게 정산과 배치 기록, 결제를 비운다. */
    fun reset() {
        pg.reset()
        listOf(
            "settlement_item", "reconciliation_issue", "store_settlement", "settlement_day", "payment",
            "batch_step_execution_context", "batch_job_execution_context", "batch_step_execution",
            "batch_job_execution_params", "batch_job_execution", "batch_job_instance",
        ).forEach { jdbc.update("delete from $it") }
    }

    fun store(): Store = storeRepository.save(
        Store(
            name = "정산점", address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
            businessNumber = "ST-${sequence.incrementAndGet()}", latitude = 37.5, longitude = 127.0,
            openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
        ),
    )

    /** 우리 DB에만 있는 승인 기록. [at]은 한국 시각이다. */
    fun ourPayment(store: Store, amount: Int, at: LocalDateTime): Payment {
        val key = "st-${sequence.incrementAndGet()}"
        val order = orderRepository.save(Order(store = store, memberId = 1L, totalPrice = amount, idempotencyKey = key))
        val payment = paymentRepository.save(Payment(order = order, paymentKey = key, amount = amount))
        // approvedAt은 저장할 때 지금 시각으로 채워지므로(감사 열) 따로 바꾼다.
        tx.executeWithoutResult {
            entityManager.createQuery("update Payment p set p.approvedAt = :at where p.id = :id")
                .setParameter("at", server(at)).setParameter("id", payment.id).executeUpdate()
        }
        return payment
    }

    fun ourRefund(payment: Payment, at: LocalDateTime) {
        val saved = paymentRepository.findById(payment.id).get()
        saved.status = PaymentStatus.REFUNDED
        saved.refundedAt = server(at)
        paymentRepository.save(saved)
    }

    fun pgSale(date: LocalDate, payment: Payment, amount: Int = payment.amount) = pg(date, payment.paymentKey, PaymentTransactionType.SALE, amount)

    fun pgRefund(date: LocalDate, payment: Payment, amount: Int = payment.amount) =
        pg(date, payment.paymentKey, PaymentTransactionType.REFUND, amount)

    fun pg(date: LocalDate, paymentKey: String, type: PaymentTransactionType, amount: Int) =
        pg.add(date, PgTransaction("tx-${sequence.incrementAndGet()}", paymentKey, type, amount))

    /** 두 기록이 맞는 승인. */
    fun sale(store: Store, amount: Int, date: LocalDate): Payment =
        ourPayment(store, amount, date.atTime(12, 0)).also { pgSale(date, it) }

    /** DB에는 서버 시간대의 시각이 들어간다(LocalDateTime.now()). CI는 UTC다. */
    private fun server(at: LocalDateTime): LocalDateTime =
        at.atZone(kst).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
}

@TestConfiguration
class SettlementTestConfig {
    @Bean
    @Primary
    fun pgLedger() = PgLedger()

    @Bean
    fun settlementFixture(
        storeRepository: StoreRepository,
        orderRepository: OrderRepository,
        paymentRepository: PaymentRepository,
        jdbc: JdbcTemplate,
        entityManager: EntityManager,
        tx: TransactionTemplate,
        pg: PgLedger,
    ) = SettlementFixture(storeRepository, orderRepository, paymentRepository, jdbc, entityManager, tx, pg)
}
