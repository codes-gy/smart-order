package com.gy.smartorder.order

import com.gy.smartorder.common.SseSubscriptions
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/**
 * 주문 상태 이벤트를 이 서버의 SSE 구독자에게 내보낸다 (프로젝트 지침 4절 SSE 규약, PRD 4.1).
 *
 * - 주문 구독: 고객이 주문 하나를 추적한다. 재연결 직후에도 현재 상태를 바로 알 수 있도록 첫 이벤트로 보낸다.
 * - 매장 구독: 매장 화면이 그 매장의 주문 변화를 모두 받는다. 목록은 REST로 읽으므로 첫 이벤트는 ping이다.
 * - heartbeat(): 주기적으로 PING을 보내 프록시/로드밸런서의 유휴 커넥션 종료를 막고, 끊어진 연결은 전송 실패 시점에
 *   정리한다. 이름 있는 이벤트(`event: ping`)라 브라우저 EventSource의 기본 onmessage에는 잡히지 않는다.
 */
@Component
class OrderEventPublisher {

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
    }

    private val orders = SseSubscriptions("주문")
    private val stores = SseSubscriptions("매장")

    /** 새 주문 구독을 등록하고 [currentState]로 읽은 현재 주문 상태를 첫 이벤트로 보낸다. */
    fun subscribe(orderId: Long, currentState: () -> OrderDto.OrderTrackingEvent): SseEmitter =
        orders.subscribe(orderId, currentState)

    fun subscribeStore(storeId: Long): SseEmitter = stores.subscribe(storeId) { null }

    /** 주문 상태가 바뀔 때 호출한다. 해당 주문을 구독 중인 모든 클라이언트에 브로드캐스트한다. */
    fun publish(orderId: Long, event: OrderDto.OrderTrackingEvent) = orders.publish(orderId, event)

    fun publishToStore(storeId: Long, event: OrderDto.OrderTrackingEvent) = stores.publish(storeId, event)

    @Scheduled(fixedRate = HEARTBEAT_INTERVAL_MS)
    fun heartbeat() {
        orders.ping()
        stores.ping()
    }

    /**
     * 종료를 시작하면 구독부터 닫는다. 열린 SSE도 처리 중인 요청으로 세기 때문에, 그대로 두면 서버가 정상 종료를
     * 제한 시간(기본 30초)까지 기다린다.
     */
    @EventListener(ContextClosedEvent::class)
    fun closeAll() {
        orders.closeAll()
        stores.closeAll()
    }

    internal fun remove(orderId: Long, emitter: SseEmitter) = orders.remove(orderId, emitter)
    internal fun isSubscribed(orderId: Long, emitter: SseEmitter): Boolean = orders.contains(orderId, emitter)
    internal fun subscriberCount(orderId: Long): Int = orders.count(orderId)
    internal fun storeSubscriberCount(storeId: Long): Int = stores.count(storeId)
}

/** 바뀐 주문을 추적하는 고객과 그 매장 화면에 보낸다. */
fun OrderEventPublisher.deliver(change: OrderStatusChangedEvent) {
    publish(change.orderId, change.event)
    change.storeId?.let { publishToStore(it, change.event) }
}
