package com.gy.smartorder.payment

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
}
