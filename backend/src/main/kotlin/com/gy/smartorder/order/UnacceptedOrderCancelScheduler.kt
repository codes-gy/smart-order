package com.gy.smartorder.order

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.LocalDateTime

/**
 * 매장이 기한 안에 받지 않은 주문을 주기적으로 취소한다(docs/adr/0019). 여러 서버에서 함께 돌아도 된다.
 * 같은 주문을 집어도 [OrderService.cancelUnacceptedOrder]가 행을 잠그고 상태를 다시 확인해 한 서버만 처리한다.
 */
@Component
class UnacceptedOrderCancelScheduler(
    private val orderService: OrderService,
    private val orderRepository: OrderRepository,
    @Value("\${order.accept.cancel-enabled:true}") private val enabled: Boolean,
) {
    companion object {
        private val log = LoggerFactory.getLogger(UnacceptedOrderCancelScheduler::class.java)
        private const val BATCH_SIZE = 100
    }

    @Scheduled(fixedDelayString = "\${order.accept.cancel-interval-ms:10000}")
    fun scheduledCancel() {
        if (enabled) cancelOverdue()
    }

    /** 한 번에 [BATCH_SIZE]건까지 주문마다 다른 트랜잭션으로 취소하고, 이 서버가 취소한 건수를 돌려준다. */
    fun cancelOverdue(now: LocalDateTime = LocalDateTime.now()): Int {
        val cancelled = orderRepository.findOverdueUnacceptedIds(now, PageRequest.of(0, BATCH_SIZE)).count { orderId ->
            try {
                orderService.cancelUnacceptedOrder(orderId, now)
            } catch (ex: Exception) {
                // 한 주문의 실패가 나머지를 막지 않게 한다. 상태가 그대로라 다음 주기에 다시 시도한다.
                log.error("매장이 받지 않은 주문 취소 실패 orderId={}", orderId, ex)
                false
            }
        }
        if (cancelled > 0) log.warn("cancelled unaccepted orders count={}", cancelled)
        return cancelled
    }
}
