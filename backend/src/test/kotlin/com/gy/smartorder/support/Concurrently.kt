package com.gy.smartorder.support

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * [threads]개의 작업을 동시에 출발시키고(시작 래치), 각 작업의 결과(성공 값 또는 예외)를 모아 돌려준다.
 * 동시성 테스트에서 "몇 번 성공했는가"를 세는 데 쓴다.
 */
fun <T> runConcurrently(threads: Int, task: (index: Int) -> T): List<Result<T>> {
    val pool = Executors.newFixedThreadPool(threads)
    val ready = CountDownLatch(threads)
    val start = CountDownLatch(1)
    try {
        val futures = (0 until threads).map { i ->
            pool.submit<Result<T>> {
                ready.countDown()
                start.await()
                runCatching { task(i) }
            }
        }
        ready.await(10, TimeUnit.SECONDS)
        start.countDown()
        return futures.map { it.get(60, TimeUnit.SECONDS) }
    } finally {
        pool.shutdownNow()
    }
}
