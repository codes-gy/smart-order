package com.gy.smartorder.order

import com.gy.smartorder.store.Store
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.annotation.LastModifiedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener
import java.time.LocalDateTime

/**
 * 주문 상태 라이프사이클(PRD 4.4): PENDING -> ACCEPTED -> PREPARING -> READY -> PICKED_UP (또는 CANCELLED).
 * 프론트 `order.types.ts`의 OrderStatus 값과 1:1로 맞춘다 (이전에는 PREPARING이 없고 COMPLETED였음).
 * 결제할 금액이 있는 주문은 PAYMENT_PENDING에서 시작해, 결제가 승인되면 PENDING이 되고 매장에 보인다(docs/adr/0017).
 */
enum class OrderStatus {
    PAYMENT_PENDING, // 결제 대기 (매장에 보이지 않음)
    EXPIRED,    // 결제 시간이 지나 만료
    PENDING,    // 주문 접수 대기
    ACCEPTED,   // 주문 수락
    PREPARING,  // 조리 중
    READY,      // 조리 완료 (픽업 대기)
    PICKED_UP,  // 픽업 완료
    CANCELLED;  // 주문 취소

    /**
     * 허용된 다음 상태. 한 단계씩만 앞으로 가고, 취소는 조리가 끝나기 전(PENDING/ACCEPTED/PREPARING)까지만 된다.
     * PICKED_UP, CANCELLED, EXPIRED는 끝 상태라 어디로도 못 간다. 되돌리기를 막아야 픽업 완료 적립이 반복되지 않는다.
     */
    fun canTransitionTo(next: OrderStatus): Boolean = next in allowedNext()

    private fun allowedNext(): Set<OrderStatus> = when (this) {
        PAYMENT_PENDING -> setOf(PENDING, CANCELLED, EXPIRED)
        PENDING -> setOf(ACCEPTED, CANCELLED)
        ACCEPTED -> setOf(PREPARING, CANCELLED)
        PREPARING -> setOf(READY, CANCELLED)
        READY -> setOf(PICKED_UP)
        PICKED_UP, CANCELLED, EXPIRED -> emptySet()
    }
}

/** 주문이 취소된 이유. 이 열이 생기기 전에 취소된 주문은 null이다. */
enum class CancelReason {
    CUSTOMER,     // 고객이 결제 전에 취소
    STORE,        // 매장이 거절하거나 취소
    NOT_ACCEPTED, // 매장이 기한 안에 받지 않아 자동 취소
}

/** 포장 방식. 프론트 `cart.types.ts`의 PackagingType과 값을 맞춘다. */
enum class PackagingType {
    TAKE_OUT,
    DINE_IN,
}

@Entity
@Table(
    name = "orders",
    indexes = [
        Index(name = "idx_orders_store_status", columnList = "store_id, status"),
        Index(name = "idx_orders_created_at", columnList = "created_at"),
        Index(name = "idx_orders_member_id", columnList = "member_id, id"),
    ]
)
@EntityListeners(AuditingEntityListener::class)
class Order(

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0L,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "store_id", nullable = false)
    var store: Store,

    /** 주문한 회원 ID. JWT 인증 principal(`@AuthenticationPrincipal`)에서 그대로 가져온다. */
    @Column(name = "member_id", nullable = false)
    var memberId: Long,

    @Column(nullable = false)
    var totalPrice: Int = 0,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: OrderStatus = OrderStatus.PENDING,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var packagingType: PackagingType = PackagingType.TAKE_OUT,

    /** 적용한 쿠폰 ID. 실제 할인 반영/소비 처리는 `OrderService.createOrder()`가 `CouponService.redeem()`으로 한다. */
    @Column(name = "coupon_id")
    var couponId: Long? = null,

    /** 적립(스탬프) 사용 여부. true면 `OrderService.createOrder()`가 `MemberService.redeemStamp()`로 소비하고 할인액을 totalPrice에 반영한다. */
    @Column(nullable = false)
    var useStamp: Boolean = false,

    /**
     * 클라이언트가 생성한 멱등성 키(X-Idempotency-Key). 유니크 제약으로 동시에 같은 키로
     * 재요청이 들어와도 주문이 두 번 생성되지 않도록 DB 레벨에서 보장한다.
     */
    @Column(name = "idempotency_key", nullable = false, unique = true, length = 100)
    var idempotencyKey: String,

    /**
     * 주문을 만든 요청 내용의 지문([fingerprint]). 같은 키로 다른 내용이 오면 거절하는 데 쓴다.
     * 이 열이 생기기 전에 만들어진 주문은 null이고, 그때는 비교하지 않는다.
     */
    @Column(name = "request_fingerprint", length = 64, updatable = false)
    var requestFingerprint: String? = null,

    /**
     * 결제 기한. 결제를 기다리는 주문에만 넣고 결제가 승인되면 비운다. 그래서 값이 있으면 한 번도 결제되지 않은
     * 주문(대기, 만료, 결제 전 취소)이고 매장에는 보이지 않는다. 0원 주문과 이 열이 생기기 전 주문은 처음부터 null이다.
     */
    @Column(name = "payment_expires_at")
    var paymentExpiresAt: LocalDateTime? = null,

    /**
     * 매장이 주문을 받아야 하는 기한(docs/adr/0019). 매장에 보이기 시작할 때 넣고, PENDING인 동안만 뜻이 있다.
     * 이 열이 생기기 전 주문은 null이고 자동으로 취소되지 않는다.
     */
    @Column(name = "accept_expires_at")
    var acceptExpiresAt: LocalDateTime? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "cancel_reason", length = 20)
    var cancelReason: CancelReason? = null,

    @OneToMany(mappedBy = "order", cascade = [CascadeType.ALL], orphanRemoval = true)
    var orderItems: MutableList<OrderItem> = mutableListOf(),

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
) {
    fun addOrderItem(orderItem: OrderItem) {
        orderItems.add(orderItem)
        orderItem.order = this
    }

    /** 매장이 보고 처리할 수 있는 주문인지. */
    val isVisibleToStore: Boolean
        get() = paymentExpiresAt == null

    fun awaitPayment(until: LocalDateTime) {
        status = OrderStatus.PAYMENT_PENDING
        paymentExpiresAt = until
    }

    /** 매장에 접수를 맡긴다. [acceptUntil]까지 받지 않으면 자동으로 취소된다. */
    fun placeToStore(acceptUntil: LocalDateTime) {
        status = OrderStatus.PENDING
        paymentExpiresAt = null
        acceptExpiresAt = acceptUntil
    }

    fun cancel(reason: CancelReason) {
        status = OrderStatus.CANCELLED
        cancelReason = reason
    }

    fun updateStatus(status: OrderStatus) {
        this.status = status
    }
}
