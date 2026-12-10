package com.gy.smartorder.order

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface OrderRepository : JpaRepository<Order, Long> {
    fun findByStoreIdOrderByCreatedAtDesc(storeId: Long): List<Order>
    fun findByStoreIdAndStatusOrderByCreatedAtDesc(storeId: Long, status: OrderStatus): List<Order>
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
}
