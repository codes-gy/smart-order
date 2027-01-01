package com.gy.smartorder.common

import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 이 서버에 붙은 SSE 구독을 번호(주문, 매장)별로 모아 둔다.
 *
 * 더하기와 빼기를 모두 compute 안에서 한다. 빈 목록인지 보고 지우는 사이에 새 구독이 들어오면 그 구독까지 지워진다
 * (docs/troubleshooting/sse-subscription-lost-on-reconnect.md).
 */
class SseSubscriptions(private val name: String) {

    companion object {
        private val log = LoggerFactory.getLogger(SseSubscriptions::class.java)

        /** 이 시간이 지나면 서버가 먼저 연결을 끊는다. 클라이언트의 재연결 로직이 다시 붙는다. */
        private const val EMITTER_TIMEOUT_MS = 10 * 60 * 1000L
    }

    /** [lock]은 첫 이벤트를 보내기 전에 다른 이벤트가 먼저 나가지 않게 한다. */
    private class Subscription(val emitter: SseEmitter) {
        val lock = ReentrantLock()
    }

    private val subscriptionsByKey = ConcurrentHashMap<Long, CopyOnWriteArrayList<Subscription>>()

    /**
     * 구독을 등록하고, 그다음에 [firstEvent]를 만들어 보낸다. 먼저 읽고 등록하면 그 사이의 변경을 이 구독자가 받지 못한다.
     * 만드는 동안 온 이벤트는 첫 이벤트 뒤에 나간다. null이면 연결됐다는 것만 알리려고 ping을 보낸다.
     * 만들다가 예외가 나면(없는 주문, 권한 없음) 구독을 지우고 그대로 던진다.
     */
    fun subscribe(key: Long, firstEvent: () -> Any?): SseEmitter {
        val emitter = SseEmitter(EMITTER_TIMEOUT_MS)
        val subscription = Subscription(emitter)

        emitter.onCompletion { remove(key, emitter) }
        emitter.onTimeout {
            remove(key, emitter)
            emitter.complete()
        }
        emitter.onError { remove(key, emitter) }

        subscription.lock.withLock {
            subscriptionsByKey.compute(key) { _, current -> (current ?: CopyOnWriteArrayList()).apply { add(subscription) } }
            val event = try {
                firstEvent()
            } catch (ex: Exception) {
                remove(key, emitter)
                throw ex
            }
            if (event == null) send(key, emitter, "ping", "ping") else sendMessage(key, emitter, event)
        }

        return emitter
    }

    /** [key]를 구독 중인 모든 클라이언트에 보낸다. */
    fun publish(key: Long, event: Any) {
        subscriptionsByKey[key]?.forEach { it.lock.withLock { sendMessage(key, it.emitter, event) } }
    }

    fun ping() {
        subscriptionsByKey.forEach { (key, subscriptions) -> subscriptions.forEach { send(key, it.emitter, "ping", "ping") } }
    }

    /** 모든 구독을 닫는다. 클라이언트는 연결이 끊긴 것으로 보고 다시 붙는다. */
    fun closeAll() {
        subscriptionsByKey.keys.forEach { key -> subscriptionsByKey.remove(key)?.forEach { it.emitter.complete() } }
    }

    private fun sendMessage(key: Long, emitter: SseEmitter, event: Any) = send(key, emitter, "message", event)

    private fun send(key: Long, emitter: SseEmitter, eventName: String, data: Any) {
        try {
            val event = SseEmitter.event().name(eventName)
            emitter.send(if (data is String) event.data(data) else event.data(data, MediaType.APPLICATION_JSON))
        } catch (ex: Exception) {
            log.debug("{} {} SSE 전송 실패, 구독 해제: {}", name, key, ex.message)
            emitter.completeWithError(ex)
            remove(key, emitter)
        }
    }

    internal fun remove(key: Long, emitter: SseEmitter) {
        subscriptionsByKey.computeIfPresent(key) { _, subscriptions ->
            subscriptions.removeIf { it.emitter === emitter }
            subscriptions.takeUnless { it.isEmpty() }
        }
    }

    internal fun contains(key: Long, emitter: SseEmitter): Boolean =
        subscriptionsByKey[key]?.any { it.emitter === emitter } == true

    internal fun count(key: Long): Int = subscriptionsByKey[key]?.size ?: 0
}
