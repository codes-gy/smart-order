package com.gy.smartorder.settlement

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SettlementSchedulerTest {
    private val runner: SettlementRunner = mock(SettlementRunner::class.java)
    private val from = LocalDate.of(2026, 12, 1)
    private val yesterday get() = LocalDate.now(SettlementService.KST).minusDays(1)

    @Test
    fun `시작일이 없으면 정산하지 않는다`() {
        SettlementScheduler(runner, "").tick()

        verifyNoInteractions(runner)
    }

    @Test
    fun `정산이 끝나기를 기다리지 않고, 도는 동안에는 겹쳐 시작하지 않는다`() {
        val finish = CountDownLatch(1)
        val started = CountDownLatch(1)
        given(runner.closeDue(from, yesterday)).willAnswer {
            started.countDown()
            finish.await(10, TimeUnit.SECONDS)
            emptyList<LocalDate>()
        }
        val scheduler = SettlementScheduler(runner, "2026-12-01")

        scheduler.tick() // 기다린다면 여기서 돌아오지 않는다
        assertThat(finish.count).isEqualTo(1)
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
        scheduler.tick()
        verify(runner, times(1)).closeDue(from, yesterday)

        finish.countDown()
        Thread.sleep(200)
        scheduler.tick()
        verify(runner, timeout(5_000).times(2)).closeDue(from, yesterday)
        scheduler.destroy()
    }
}
