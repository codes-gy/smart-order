package com.gy.smartorder.order

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class OrderEventPublisherTest {

    private val publisher = OrderEventPublisher()

    private fun event(status: OrderStatus) = OrderDto.OrderTrackingEvent("1", status, LocalDateTime.now(), "")

    /** 연결되기 전의 emitter는 보낸 이벤트를 모아 둔다. 그 안에서 상태가 나온 순서를 읽는다. */
    private fun sentStatuses(emitter: SseEmitter): List<OrderStatus> {
        val field = emitter.javaClass.superclass.getDeclaredField("earlySendAttempts").apply { isAccessible = true }
        return (field.get(emitter) as Collection<*>)
            .map { it!!.javaClass.getDeclaredMethod("getData").apply { isAccessible = true }.invoke(it) }
            .filterIsInstance<OrderDto.OrderTrackingEvent>().map { it.status }
    }

    @Test
    fun `마지막 구독이 끊기는 순간 같은 주문을 다시 구독해도 새 구독이 사라지지 않는다`() {
        val rounds = 300_000
        val barrier = CyclicBarrier(2)
        val old = arrayOfNulls<SseEmitter>(1)
        val initial = event(OrderStatus.PENDING)
        var lost = 0

        val closer = thread {
            repeat(rounds) {
                barrier.await()
                publisher.remove(1L, old[0]!!)
                barrier.await()
            }
        }
        repeat(rounds) {
            old[0] = publisher.subscribe(1L) { initial }
            barrier.await()
            val fresh = publisher.subscribe(1L) { initial }
            barrier.await()
            if (!publisher.isSubscribed(1L, fresh)) lost++
            publisher.remove(1L, fresh)
        }
        closer.join()

        assertThat(lost).isZero()
    }

    @Test
    fun `현재 상태를 읽는 동안 바뀐 상태도 빠지지 않고 읽은 상태보다 나중에 나간다`() {
        val reading = CountDownLatch(1)
        val finishReading = CountDownLatch(1)
        val subscription = CompletableFuture.supplyAsync {
            publisher.subscribe(1L) {
                reading.countDown()
                finishReading.await(5, TimeUnit.SECONDS)
                event(OrderStatus.PENDING)
            }
        }
        reading.await(5, TimeUnit.SECONDS)
        // 옛 상태를 읽은 뒤, 첫 이벤트를 보내기 전에 매장이 주문을 받았다.
        val publishing = CompletableFuture.runAsync { publisher.publish(1L, event(OrderStatus.ACCEPTED)) }
        Thread.sleep(200)
        finishReading.countDown()

        val emitter = subscription.get(5, TimeUnit.SECONDS)
        publishing.get(5, TimeUnit.SECONDS)

        assertThat(sentStatuses(emitter)).containsExactly(OrderStatus.PENDING, OrderStatus.ACCEPTED)
    }

    @Test
    fun `현재 상태를 읽지 못하면 구독을 남기지 않는다`() {
        assertThatThrownBy { publisher.subscribe(1L) { throw IllegalStateException("없는 주문") } }
            .isInstanceOf(IllegalStateException::class.java)

        assertThat(publisher.subscriberCount(1L)).isZero()
    }
}
