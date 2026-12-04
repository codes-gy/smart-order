package com.gy.smartorder.config

import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 엔티티의 @CreatedDate/@LastModifiedDate는 @EnableJpaAuditing이 켜져 있어야 동작한다.
 * 꺼져 있으면 updatedAt이 객체 생성 시각에 머물러, 주문 상태 SSE 이벤트의 updatedAt이 항상 주문 생성 시각으로 나간다.
 */
@SpringBootTest
@ActiveProfiles("test")
class JpaAuditingTest @Autowired constructor(
    private val storeRepository: StoreRepository,
    private val transactionTemplate: TransactionTemplate,
) {

    @Test
    fun `엔티티를 수정하면 updatedAt이 수정 시각으로 갱신된다`() {
        // 엔티티 생성 시각(필드 기본값)과 저장 시각을 떼어 놓는다 — 감사 기능이 꺼져 있으면 기본값이 그대로 남는다.
        val store = Store(
            name = "감사 테스트점",
            address = "서울시 강남구",
            phone = "02-0000-0000",
            status = StoreStatus.OPEN,
            businessNumber = "AUD-${System.nanoTime()}",
            latitude = 37.5,
            longitude = 127.0,
            openTime = LocalTime.of(9, 0),
            closeTime = LocalTime.of(22, 0),
        )
        val constructedAt = store.updatedAt
        Thread.sleep(30)
        val saved = storeRepository.saveAndFlush(store)
        assertThat(saved.createdAt).isAfter(constructedAt)

        Thread.sleep(30)
        val beforeUpdate = LocalDateTime.now()
        transactionTemplate.executeWithoutResult {
            storeRepository.findById(saved.id).get().updateStatus(StoreStatus.PAUSED)
        }

        val reloaded = storeRepository.findById(saved.id).get()
        assertThat(reloaded.updatedAt).isAfterOrEqualTo(beforeUpdate)
        assertThat(reloaded.updatedAt).isAfter(reloaded.createdAt)
    }
}
