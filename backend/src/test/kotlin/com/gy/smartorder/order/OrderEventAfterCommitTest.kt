package com.gy.smartorder.order

import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.never
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalTime

/**
 * 주문 상태 SSE 이벤트는 상태 변경 트랜잭션이 커밋된 뒤에만 나가야 한다.
 * 커밋 전에 보내면, 이후 커밋이 실패(롤백)해도 고객은 바뀌지 않은 상태를 먼저 받는다.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderEventAfterCommitTest @Autowired constructor(
    private val orderService: OrderService,
    private val orderRepository: OrderRepository,
    private val storeRepository: StoreRepository,
    private val transactionTemplate: TransactionTemplate,
) {
    @MockitoBean
    private lateinit var orderEventPublisher: OrderEventPublisher

    /** Mockito `any()`는 null을 돌려줘 Kotlin non-null 파라미터에서 NPE가 나므로, matcher만 등록하고 더미 값을 돌려준다. */
    private fun anyEvent(): OrderDto.OrderTrackingEvent {
        any(OrderDto.OrderTrackingEvent::class.java)
        return OrderDto.OrderTrackingEvent("0", OrderStatus.PENDING, java.time.LocalDateTime.now(), "")
    }

    private fun newOrder(): Order {
        val store = storeRepository.save(
            Store(
                name = "커밋 테스트점",
                address = "서울시 강남구",
                phone = "02-0000-0000",
                status = StoreStatus.OPEN,
                businessNumber = "AC-${System.nanoTime()}",
                latitude = 37.5,
                longitude = 127.0,
                openTime = LocalTime.of(9, 0),
                closeTime = LocalTime.of(22, 0),
            ),
        )
        return orderRepository.save(Order(store = store, memberId = 1L, idempotencyKey = "after-commit-${System.nanoTime()}"))
    }

    private fun accept(order: Order) =
        orderService.updateOrderStatus(order.id, OrderDto.OrderStatusUpdateRequest(OrderStatus.ACCEPTED), order.store.id)

    @Test
    fun `상태 변경 이벤트는 트랜잭션 커밋 뒤에 나간다`() {
        val order = newOrder()

        transactionTemplate.executeWithoutResult {
            accept(order)
            // 아직 커밋 전이다 — 이 시점에 구독자에게 나가면 안 된다.
            verify(orderEventPublisher, never()).publish(eq(order.id), anyEvent())
        }

        verify(orderEventPublisher, timeout(2000)).publish(eq(order.id), anyEvent())
    }

    @Test
    fun `트랜잭션이 롤백되면 이벤트를 보내지 않는다`() {
        val order = newOrder()

        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                accept(order)
                throw IllegalStateException("커밋 직전 실패")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        Thread.sleep(300)
        verify(orderEventPublisher, never()).publish(eq(order.id), anyEvent())
    }
}
