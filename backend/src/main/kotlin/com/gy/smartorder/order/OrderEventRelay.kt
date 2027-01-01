package com.gy.smartorder.order

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * 주문 상태가 바뀌었다는 도메인 이벤트. 상태를 바꾼 트랜잭션 안에서 발행한다.
 * [storeId]는 매장에도 알릴 때만 있다. 결제되지 않은 주문은 매장에 보이지 않으므로 null이다.
 */
data class OrderStatusChangedEvent(
    val orderId: Long,
    val event: OrderDto.OrderTrackingEvent,
    val storeId: Long?,
) {
    companion object {
        fun of(order: Order) = OrderStatusChangedEvent(
            orderId = order.id,
            event = OrderDto.OrderTrackingEvent.from(order),
            storeId = order.store.id.takeIf { order.isVisibleToStore },
        )
    }
}

/**
 * 주문 상태 이벤트를 SSE 구독자가 붙어 있는 서버(들)로 전달하는 방법.
 * - redis(기본): Redis Pub/Sub 채널로 보내, 모든 인스턴스가 받아 자기 구독자에게 내보낸다(여러 서버 배포용).
 * - local: 이 인스턴스의 구독자에게만 바로 내보낸다(테스트·단일 서버용).
 * `order.events.relay` 설정으로 고른다. ADR 0007 참고.
 */
interface OrderEventRelay {
    fun relay(change: OrderStatusChangedEvent)
}

/**
 * 상태 변경 트랜잭션이 **커밋된 뒤에만** 이벤트를 내보낸다. 커밋 전에 보내면 이후 커밋이 실패해도
 * 고객이 바뀌지 않은 상태를 먼저 받는다. 롤백되면 아무것도 보내지 않는다.
 */
@Component
class OrderStatusChangedListener(
    private val orderEventRelay: OrderEventRelay,
    meterRegistry: MeterRegistry,
) {
    // 커밋된 상태 변경만 센다(롤백된 변경은 이 리스너까지 오지 않는다). 상태별로 미리 등록해 0도 보이게 한다.
    private val statusCounters = OrderStatus.entries.associateWith { status ->
        Counter.builder("smartorder.order.status.changes").tag("status", status.name)
            .description("커밋된 주문 상태 변경 수").register(meterRegistry)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStatusChanged(event: OrderStatusChangedEvent) {
        statusCounters[event.event.status]?.increment()
        orderEventRelay.relay(event)
    }
}

@Component
@ConditionalOnProperty(name = ["order.events.relay"], havingValue = "local")
class LocalOrderEventRelay(
    private val orderEventPublisher: OrderEventPublisher,
) : OrderEventRelay {
    override fun relay(change: OrderStatusChangedEvent) {
        orderEventPublisher.deliver(change)
    }
}
