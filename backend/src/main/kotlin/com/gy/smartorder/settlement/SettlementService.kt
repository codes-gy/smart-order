package com.gy.smartorder.settlement

import com.gy.smartorder.payment.PaymentRepository
import com.gy.smartorder.payment.PaymentStatus
import com.gy.smartorder.payment.PaymentTransactionType
import com.gy.smartorder.payment.PgTransaction
import com.gy.smartorder.payment.SettlementPayment
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.Limit
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 하루 정산의 규칙(docs/adr/0018). 배치의 각 단계가 부른다.
 * 쓰는 메서드는 모두 그날의 [SettlementDay] 행을 먼저 잠근다. 배치가 겹쳐 돌아도 한 줄로 서고, 마감한 날에는 아무것도 더하지 못한다.
 */
@Service
@Transactional
class SettlementService(
    private val payments: PaymentRepository,
    private val items: SettlementItemRepository,
    private val issues: ReconciliationIssueRepository,
    private val settlements: StoreSettlementRepository,
    private val days: SettlementDayRepository,
    private val jdbc: JdbcTemplate,
    @Value("\${settlement.fee-basis-points}") private val feeBasisPoints: Long,
) {
    companion object {
        val KST: ZoneId = ZoneId.of("Asia/Seoul")
        private const val PAGE_SIZE = 500
    }

    /** PG 거래를 우리 결제와 맞춰 본다. 맞으면 정산 내역에 넣고, 아니면 이유를 남긴다. 이미 넣은 거래는 건너뛴다. */
    fun match(date: LocalDate, transactions: List<PgTransaction>) {
        lockOpenDay(date)
        val ours = payments.findForSettlement(transactions.map { it.paymentKey }.toSet()).associateBy { it.paymentKey }
        val settled = items.findByPaymentIdIn(ours.values.map { it.id }).associateBy { it.paymentId to it.type }.toMutableMap()
        val known = issues.findByIssueKeyIn(transactions.flatMap { listOf(it.issueKey(), oursKey(it.type, it.paymentKey)) })
            .associateBy { it.issueKey }.toMutableMap()
        val matched = mutableListOf<SettlementItem>()

        for (tx in transactions) {
            val payment = ours[tx.paymentKey]
            val existing = payment?.let { settled[it.id to tx.type] }
            if (existing?.pgTransactionKey == tx.transactionKey) continue

            val sale = payment?.let { settled[it.id to PaymentTransactionType.SALE] }
            val reason = mismatch(tx, payment, existing, sale)
            if (payment == null || reason != null) {
                record(date, tx, payment, reason!!, known)
                continue
            }
            val item = when (tx.type) {
                PaymentTransactionType.SALE -> item(date, tx, payment, tx.amount.toLong(), tx.amount * feeBasisPoints / 10_000)
                // 수수료율이 바뀌었어도 승인 때 뗀 만큼만 돌려준다.
                PaymentTransactionType.REFUND -> item(date, tx, payment, -tx.amount.toLong(), -sale!!.fee)
            }
            settled[payment.id to tx.type] = item
            matched += item
            listOfNotNull(known[tx.issueKey()], known[oursKey(tx.type, tx.paymentKey)])
                .filter { it.resolvedAt == null }.forEach { it.resolvedAt = LocalDateTime.now() }
        }
        insert(matched)
    }

    /** id가 IDENTITY면 JPA는 한 줄씩 왕복하며 넣는다. 하루 거래가 모두 지나는 곳이라 묶어서 보낸다. */
    private fun insert(matched: List<SettlementItem>) {
        jdbc.batchUpdate(
            "insert into settlement_item (business_date, store_id, payment_id, type, amount, fee, pg_transaction_key) values (?, ?, ?, ?, ?, ?, ?)",
            matched.map { arrayOf<Any>(it.businessDate, it.storeId, it.paymentId, it.type.name, it.amount, it.fee, it.pgTransactionKey) },
        )
    }

    private fun mismatch(tx: PgTransaction, payment: SettlementPayment?, existing: SettlementItem?, sale: SettlementItem?): IssueReason? {
        val refund = tx.type == PaymentTransactionType.REFUND
        return when {
            payment == null -> IssueReason.ONLY_IN_PG
            existing != null -> IssueReason.DUPLICATE_IN_PG
            refund && payment.status != PaymentStatus.REFUNDED -> IssueReason.ONLY_IN_PG
            tx.amount != payment.amount -> IssueReason.AMOUNT_MISMATCH
            refund && sale == null -> IssueReason.SALE_NOT_SETTLED
            else -> null
        }
    }

    private fun record(
        date: LocalDate, tx: PgTransaction, payment: SettlementPayment?, reason: IssueReason, known: MutableMap<String, ReconciliationIssue>,
    ) {
        val issue = known.getOrPut(tx.issueKey()) {
            issues.save(
                ReconciliationIssue(
                    issueKey = tx.issueKey(), businessDate = date, type = tx.type, paymentKey = tx.paymentKey,
                    reason = reason, pgTransactionKey = tx.transactionKey, pgAmount = tx.amount,
                ),
            )
        }
        issue.reason = reason
        issue.ourAmount = payment?.amount
    }

    private fun item(date: LocalDate, tx: PgTransaction, payment: SettlementPayment, amount: Long, fee: Long) = SettlementItem(
        businessDate = date, storeId = payment.storeId, paymentId = payment.id, type = tx.type,
        amount = amount, fee = fee, pgTransactionKey = tx.transactionKey,
    )

    /** 아직 맞지 않는 PG 거래를 [afterId] 다음부터 한 쪽 다시 맞춰 본다. 마지막으로 본 id를 돌려주고, 더 없으면 null이다. */
    fun recheckOpenIssues(date: LocalDate, afterId: Long): Long? {
        val page = issues.findByResolvedAtIsNullAndPgTransactionKeyIsNotNullAndIdGreaterThanOrderById(afterId, Limit.of(PAGE_SIZE))
        if (page.isEmpty()) return null
        match(date, page.map { PgTransaction(it.pgTransactionKey!!, it.paymentKey, it.type, it.pgAmount!!) })
        return page.last().id
    }

    /** 그날 우리가 기록한 승인과 환불 가운데 PG 내역에 없던 것을 한 쪽 남긴다. 남긴 건수를 돌려준다. */
    fun recordMissingInPg(date: LocalDate): Int {
        lockOpenDay(date)
        val (from, to) = serverTime(date) to serverTime(date.plusDays(1))
        val limit = Limit.of(PAGE_SIZE)
        val missing = payments.findUnmatchedSales(from, to, limit).map { PaymentTransactionType.SALE to it } +
            payments.findUnmatchedRefunds(from, to, limit).map { PaymentTransactionType.REFUND to it }
        issues.saveAll(
            missing.map { (type, payment) ->
                ReconciliationIssue(
                    issueKey = oursKey(type, payment.paymentKey), businessDate = date, type = type,
                    paymentKey = payment.paymentKey, reason = IssueReason.ONLY_IN_OURS, ourAmount = payment.amount,
                )
            },
        )
        return missing.size
    }

    /** 매장별 합계를 만들고 하루를 마감한다. 한 트랜잭션이라 일부 매장만 정산된 상태는 남지 않는다. */
    fun close(date: LocalDate): Int {
        val day = lockOpenDay(date)
        val stores = settlements.createFromItems(date, PaymentTransactionType.SALE)
        day.closedAt = LocalDateTime.now()
        return stores
    }

    private fun lockOpenDay(date: LocalDate): SettlementDay {
        val day = checkNotNull(days.findForUpdate(date)) { "정산일이 준비되지 않았어요. date=$date" }
        check(day.closedAt == null) { "이미 마감한 날이에요. date=$date" }
        return day
    }

    /** 결제 시각은 서버 시간대의 LocalDateTime으로 저장된다. 한국 시각 자정을 그 시간대로 바꿔 비교한다. */
    private fun serverTime(date: LocalDate): LocalDateTime =
        date.atStartOfDay(KST).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()

    private fun PgTransaction.issueKey() = "pg:$transactionKey"
    private fun oursKey(type: PaymentTransactionType, paymentKey: String) = "ours:$type:$paymentKey"
}
