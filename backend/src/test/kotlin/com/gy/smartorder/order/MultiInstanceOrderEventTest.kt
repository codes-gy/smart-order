package com.gy.smartorder.order

import com.gy.smartorder.SmartOrderApplication
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalTime
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 서버 두 대(A, B)를 같은 JVM에 띄우고 Redis 하나를 공유하게 한 뒤, A에 SSE로 구독한 고객이
 * B로 들어간 상태 변경을 받는지 본다. 실제 Redis가 필요해서 `SMARTORDER_IT_REDIS_PORT`가 있을 때만 돈다.
 *   docker run -d --name so-it-redis -p 25179:6379 redis:7-alpine
 *   SMARTORDER_IT_REDIS_PORT=25179 ./gradlew test --tests '*MultiInstanceOrderEventTest'
 */
@EnabledIfEnvironmentVariable(named = "SMARTORDER_IT_REDIS_PORT", matches = "[0-9]+")
class MultiInstanceOrderEventTest {

    private val redisPort = System.getenv("SMARTORDER_IT_REDIS_PORT")
    private val http = HttpClient.newHttpClient()

    private fun start(relay: String, ddl: String): ConfigurableApplicationContext =
        SpringApplicationBuilder(SmartOrderApplication::class.java)
            .profiles("test")
            // 명령줄 인자로 넘겨야 application-test.yaml 값보다 우선한다(properties()는 기본값이라 덮인다).
            .run(
                "--server.port=0",
                "--spring.datasource.url=jdbc:h2:mem:multi-instance;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "--spring.jpa.hibernate.ddl-auto=$ddl",
                "--spring.data.redis.port=$redisPort",
                "--order.events.relay=$relay",
            )

    private fun port(ctx: ConfigurableApplicationContext) = (ctx as WebServerApplicationContext).webServer!!.port

    private fun scenario(relay: String, asStore: Boolean = false): List<String> {
        val a = start(relay, "create")
        val b = start(relay, "none")
        try {
            val store = a.getBean(StoreRepository::class.java).save(
                Store(
                    name = "다중 서버점", address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
                    businessNumber = "MI-${System.nanoTime()}", latitude = 37.5, longitude = 127.0,
                    openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
                ),
            )
            val order = a.getBean(OrderRepository::class.java)
                .save(Order(store = store, memberId = 501L, idempotencyKey = "mi-${System.nanoTime()}"))
            val jwt = a.getBean(JwtTokenProvider::class.java)
            val memberToken = jwt.generateAccessToken(501L, "USER")
            val storeToken = jwt.generateAccessToken(store.id, JwtTokenProvider.ROLE_STORE_ADMIN)

            // 1) 고객(또는 매장)은 A에 SSE로 붙는다.
            val path = if (asStore) "/orders/store/${store.id}/events" else "/orders/${order.id}/events"
            val dataLines = LinkedBlockingQueue<String>()
            val sse = http.sendAsync(
                HttpRequest.newBuilder(URI("http://localhost:${port(a)}$path"))
                    .header("Authorization", "Bearer ${if (asStore) storeToken else memberToken}").header("Accept", "text/event-stream").GET().build(),
                HttpResponse.BodyHandlers.ofLines(),
            )
            val reader = thread(isDaemon = true) {
                runCatching { sse.get(10, TimeUnit.SECONDS).body().forEach { if (it.startsWith("data:")) dataLines.add(it) } }
            }
            // 첫 이벤트(고객은 현재 상태 PENDING, 매장은 ping)가 오면 구독이 등록된 것이다.
            assertThat(dataLines.poll(10, TimeUnit.SECONDS)).contains(if (asStore) "ping" else "PENDING")

            // 2) 매장은 B로 상태를 바꾼다.
            val patch = http.send(
                HttpRequest.newBuilder(URI("http://localhost:${port(b)}/orders/${order.id}/status"))
                    .header("Authorization", "Bearer $storeToken").header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("""{"status":"ACCEPTED"}""")).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertThat(patch.statusCode()).isEqualTo(200)

            // 3) A의 구독자가 받은 이벤트를 모은다(중복 전달 여부도 보려고 잠깐 더 기다린다).
            val received = mutableListOf<String>()
            dataLines.poll(5, TimeUnit.SECONDS)?.let { received += it }
            Thread.sleep(1000)
            dataLines.drainTo(received)
            sse.cancel(true)
            reader.interrupt()
            return received
        } finally {
            b.close()
            a.close()
        }
    }

    @Test
    fun `Redis 전달을 쓰면 다른 서버로 들어간 상태 변경이 이 서버 구독자에게 한 번 간다`() {
        val received = scenario(relay = "redis")

        assertThat(received.filter { it.contains("ACCEPTED") }).hasSize(1)
    }

    @Test
    fun `매장 구독도 다른 서버로 들어간 상태 변경을 한 번 받는다`() {
        val received = scenario(relay = "redis", asStore = true)

        assertThat(received.filter { it.contains("ACCEPTED") }).hasSize(1)
    }

    @Test
    fun `로컬 전달만 쓰면 다른 서버로 들어간 상태 변경은 이 서버 구독자에게 가지 않는다`() {
        val received = scenario(relay = "local")

        assertThat(received.filter { it.contains("ACCEPTED") }).isEmpty()
    }
}
