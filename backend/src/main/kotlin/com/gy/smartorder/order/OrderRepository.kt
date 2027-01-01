package com.gy.smartorder.order

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

interface OrderRepository : JpaRepository<Order, Long> {
    /**
     * 매장 주문 목록 한 쪽. [beforeId]보다 먼저 만들어진 주문을 최신순으로 읽는다.
     * 결제 기한이 남아 있는(결제되지 않은) 주문은 뺀다([Order.isVisibleToStore]와 같은 기준).
     */
    @Query(
        "select o from Order o where o.store.id = :storeId and o.paymentExpiresAt is null " +
            "and o.status in :statuses and o.id < :beforeId order by o.id desc",
    )
    fun findStorePage(
        @Param("storeId") storeId: Long,
        @Param("statuses") statuses: Collection<OrderStatus>,
        @Param("beforeId") beforeId: Long,
        limit: Limit,
    ): List<Order>

    /** 회원 주문 내역 한 쪽. [beforeId]보다 먼저 만들어진 주문을 최신순으로 읽는다. */
    @Query("select o from Order o where o.memberId = :memberId and o.id < :beforeId order by o.id desc")
    fun findMemberPage(@Param("memberId") memberId: Long, @Param("beforeId") beforeId: Long, limit: Limit): List<Order>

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

    /** 매장이 기한 안에 받지 않은 주문 ID(오래된 순). 취소는 한 건씩 잠그고 상태를 다시 확인한 뒤에 한다. */
    @Query(
        "select o.id from Order o where o.status = com.gy.smartorder.order.OrderStatus.PENDING " +
            "and o.acceptExpiresAt <= :now order by o.acceptExpiresAt",
    )
    fun findOverdueUnacceptedIds(@Param("now") now: LocalDateTime, pageable: Pageable): List<Long>

    fun findFirstByMemberIdAndStatusAndCouponId(memberId: Long, status: OrderStatus, couponId: Long): Order?
    fun findFirstByMemberIdAndStatusAndUseStampTrue(memberId: Long, status: OrderStatus): Order?
}
