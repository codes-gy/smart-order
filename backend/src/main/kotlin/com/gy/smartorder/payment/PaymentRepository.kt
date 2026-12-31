package com.gy.smartorder.payment

import org.springframework.data.domain.Limit
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

interface PaymentRepository : JpaRepository<Payment, Long> {
    fun findByOrderId(orderId: Long): Payment?

    /** 멱등 처리용: 같은 PG 결제 키로 재요청이 오면 새로 만들지 않고 이 결과를 재사용한다. */
    fun findByPaymentKey(paymentKey: String): Payment?

    /**
     * 환불 작업을 가져간다(조건부 UPDATE). 1이면 이 작업자가 가져간 것이다 — 커밋 직후 시도와 재시도 스케줄러,
     * 여러 서버가 같은 결제를 동시에 PG로 보내지 않게 한다. 진행 중 상태는 [leaseUntil]까지 임대이고,
     * 그 사이 서버가 죽으면 임대가 끝난 뒤 다시 가져갈 수 있다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "update Payment p set p.status = :inProgress, p.refundAttempts = p.refundAttempts + 1, " +
            "p.nextRefundAttemptAt = :leaseUntil " +
            "where p.id = :id and p.status in :claimable and p.nextRefundAttemptAt <= :now",
    )
    fun claimForRefund(
        @Param("id") id: Long,
        @Param("claimable") claimable: Collection<PaymentStatus>,
        @Param("inProgress") inProgress: PaymentStatus,
        @Param("now") now: LocalDateTime,
        @Param("leaseUntil") leaseUntil: LocalDateTime,
    ): Int

    /** 지금 시도할 수 있는 환불 결제 ID(오래 기다린 순). */
    @Query(
        "select p.id from Payment p where p.status in :claimable and p.nextRefundAttemptAt <= :now " +
            "order by p.nextRefundAttemptAt",
    )
    fun findDueRefundIds(
        @Param("claimable") claimable: Collection<PaymentStatus>,
        @Param("now") now: LocalDateTime,
        pageable: Pageable,
    ): List<Long>

    /** 정산에서 PG 거래와 맞춰 볼 우리 결제. */
    @Query("$SETTLEMENT_PAYMENT where p.paymentKey in :paymentKeys")
    fun findForSettlement(@Param("paymentKeys") paymentKeys: Collection<String>): List<SettlementPayment>

    /** 기간 안에 승인했는데 정산에 들어가지도, 어긋난 거래로 남지도 않은 결제. 곧 PG 내역에 없던 것이다. */
    @Query(
        "$SETTLEMENT_PAYMENT where p.approvedAt >= :from and p.approvedAt < :to " +
            "and not exists (select 1 from SettlementItem i where i.paymentId = p.id and i.type = 'SALE') " +
            "and not exists (select 1 from ReconciliationIssue r where r.paymentKey = p.paymentKey and r.type = 'SALE') order by p.id",
    )
    fun findUnmatchedSales(@Param("from") from: LocalDateTime, @Param("to") to: LocalDateTime, limit: Limit): List<SettlementPayment>

    /** 위와 같되 환불. */
    @Query(
        "$SETTLEMENT_PAYMENT where p.refundedAt >= :from and p.refundedAt < :to " +
            "and not exists (select 1 from SettlementItem i where i.paymentId = p.id and i.type = 'REFUND') " +
            "and not exists (select 1 from ReconciliationIssue r where r.paymentKey = p.paymentKey and r.type = 'REFUND') order by p.id",
    )
    fun findUnmatchedRefunds(@Param("from") from: LocalDateTime, @Param("to") to: LocalDateTime, limit: Limit): List<SettlementPayment>

    fun findByApprovedAtGreaterThanEqualAndApprovedAtLessThan(from: LocalDateTime, to: LocalDateTime): List<Payment>
    fun findByRefundedAtGreaterThanEqualAndRefundedAtLessThan(from: LocalDateTime, to: LocalDateTime): List<Payment>
}

data class SettlementPayment(val id: Long, val paymentKey: String, val amount: Int, val status: PaymentStatus, val storeId: Long)

private const val SETTLEMENT_PAYMENT =
    "select new com.gy.smartorder.payment.SettlementPayment(p.id, p.paymentKey, p.amount, p.status, p.order.store.id) from Payment p"
