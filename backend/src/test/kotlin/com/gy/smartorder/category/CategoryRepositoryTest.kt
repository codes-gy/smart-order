package com.gy.smartorder.category

import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import java.time.LocalTime

/**
 * Category의 정렬 컬럼 이름 `order`는 SQL 예약어라, 따옴표 없이 쓰면 테이블 생성·INSERT·ORDER BY가 모두 SQL 오류가 난다.
 * (prod 마이그레이션 V1__init.sql은 "order"로 따옴표를 쳐 두었다.) 실제 DB에 저장·정렬 조회가 되는지 본다.
 */
@DataJpaTest
class CategoryRepositoryTest @Autowired constructor(
    private val storeRepository: StoreRepository,
    private val categoryRepository: CategoryRepository,
) {
    @Test
    fun `카테고리를 저장하고 order 순으로 조회한다`() {
        val store = storeRepository.save(
            Store(
                name = "카테고리점", address = "서울시", phone = "02-0000-0000", status = StoreStatus.OPEN,
                businessNumber = "CAT-1", latitude = 37.5, longitude = 127.0,
                openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
            ),
        )
        categoryRepository.save(Category(store = store, name = "디저트", order = 2))
        categoryRepository.save(Category(store = store, name = "커피", order = 1))
        categoryRepository.flush()

        val names = categoryRepository.findByStoreIdOrderByOrderAsc(store.id).map { it.name }

        assertThat(names).containsExactly("커피", "디저트")
    }
}
