package com.gy.smartorder.order

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

interface OrderRepository : JpaRepository<Order, Long> {
    /** 매장 주문 큐/내역. 결제 기한이 남아 있는(결제되지 않은) 주문은 뺀다([Order.isVisibleToStore]와 같은 기준). */
    fun findByStoreIdAndPaymentExpiresAtIsNullOrderByCreatedAtDesc(storeId: Long): List<Order>
    fun findByStoreIdAndStatusAndPaymentExpiresAtIsNullOrderByCreatedAtDesc(storeId: Long, status: OrderStatus): List<Order>
    fun findByMemberIdOrderByCreatedAtDesc(memberId: Long): List<Order>

    /** 멱등성 키(X-Idempotency-Key) 조회. 동일 키로 재요청 시 새 주문을 만들지 않고 이 결과를 재사용한다. */
    fun findByIdempotencyKey(idempotencyKey: String): Order?

    /**
     * 상태 변경용 조회. 행 잠금(SELECT ... FOR UPDATE)으로 같은 주문의 동시 상태 변경을 한 줄로 세운다 —
     * 잠그지 않으면 두 요청이 같은 이전 상태를 보고 둘 다 전이에 성공해 스탬프 적립·복원이 중복된다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    fun findByIdForUpdate(@Param("id") id: Long): Order?

    /** 결제 기한이 지난 결제 대기 주문 ID(오래된 순). 실제 만료는 한 건씩 잠그고 상태를 다시 확인한 뒤에 한다. */
    @Query(
        "select o.id from Order o where o.status = com.gy.smartorder.order.OrderStatus.PAYMENT_PENDING " +
            "and o.paymentExpiresAt <= :now order by o.paymentExpiresAt",
    )
    fun findOverdueUnpaidIds(@Param("now") now: LocalDateTime, pageable: Pageable): List<Long>

    fun findFirstByMemberIdAndStatusAndCouponId(memberId: Long, status: OrderStatus, couponId: Long): Order?
    fun findFirstByMemberIdAndStatusAndUseStampTrue(memberId: Long, status: OrderStatus): Order?
}
