package com.gy.smartorder.support

import com.gy.smartorder.order.OrderDto
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/** HTTP 응답에 연결되기 전의 emitter는 보낸 이벤트를 모아 둔다. 그중 주문 이벤트만 보낸 순서대로 읽는다. */
fun SseEmitter.sentOrderEvents(): List<OrderDto.OrderTrackingEvent> {
    val field = SseEmitter::class.java.superclass.getDeclaredField("earlySendAttempts").apply { isAccessible = true }
    return (field.get(this) as Collection<*>)
        .map { it!!.javaClass.getDeclaredMethod("getData").apply { isAccessible = true }.invoke(it) }
        .filterIsInstance<OrderDto.OrderTrackingEvent>()
}
