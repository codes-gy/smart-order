package com.gy.smartorder.store

import com.gy.smartorder.common.GeoUtils
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.time.LocalTime

/**
 * 거리순 매장 목록을 끝까지 넘겨 보면, DB에 있는 모든 매장이 빠짐·중복 없이 거리순으로 나와야 한다.
 * 가까운 곳부터 반경을 넓혀 가는(bounding box) 검색이 먼 매장이나 페이지 경계를 놓치지 않는지 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
class StoreDistanceSearchTest @Autowired constructor(
    private val storeService: StoreService,
    private val storeRepository: StoreRepository,
) {
    private fun store(name: String, lat: Double, lng: Double) = storeRepository.save(
        Store(
            name = name,
            address = "주소",
            phone = "02-0000-0000",
            status = StoreStatus.OPEN,
            businessNumber = "DS-${System.nanoTime()}",
            latitude = lat,
            longitude = lng,
            openTime = LocalTime.of(9, 0),
            closeTime = LocalTime.of(22, 0),
        ),
    )

    @Test
    fun `가까운 매장부터 지구 반대편 매장까지 모든 매장이 빠짐·중복 없이 거리순으로 나온다`() {
        val lat = 37.4979
        val lng = 127.0276
        listOf(
            0.0001 to 0.0, 0.0 to 0.0001, 0.005 to 0.005, 0.02 to -0.03, 0.3 to 0.2, -0.5 to 0.9,
            2.0 to 2.0, 10.0 to -20.0, -60.0 to 50.0, -37.4979 to -52.9724, // 대척점 근처
        ).forEachIndexed { i, (dLat, dLng) -> store("거리$i", lat + dLat, lng + dLng) }
        store("같은 거리 A", lat + 0.01, lng)
        store("같은 거리 B", lat + 0.01, lng)

        val seen = mutableListOf<Pair<Long, Long>>()
        var cursor: String? = null
        do {
            val page = storeService.getStores(lat, lng, cursor, 3)
            seen += page.result.map { it.id.toLong() to it.distanceMeters }
            cursor = page.meta.nextCursor
        } while (page.meta.hasNext)

        val expected = storeRepository.findAll()
            .map { it.id to GeoUtils.haversineMeters(lat, lng, it.latitude, it.longitude) }
            .sortedWith(compareBy({ it.second }, { it.first }))
        assertThat(seen.map { it.first }).doesNotHaveDuplicates()
        assertThat(seen.map { it.first }).containsExactlyElementsOf(expected.map { it.first })
    }
}
