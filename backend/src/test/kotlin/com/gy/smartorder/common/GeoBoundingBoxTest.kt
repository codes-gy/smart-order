package com.gy.smartorder.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.random.Random

class GeoBoundingBoxTest {

    @Test
    fun `반경 안의 모든 점은 상자 안에 있다(무작위 10만 점)`() {
        val random = Random(42)
        repeat(100_000) {
            val lat = random.nextDouble(-85.0, 85.0)
            val lng = random.nextDouble(-180.0, 180.0)
            val radius = listOf(500.0, 3_000.0, 50_000.0, 1_000_000.0)[it % 4]
            val box = GeoUtils.boundingBox(lat, lng, radius)
            // 중심에서 반경의 0~100% 거리에 있는 임의의 점
            val pLat = (lat + random.nextDouble(-1.0, 1.0) * Math.toDegrees(radius / 6_371_000.0)).coerceIn(-90.0, 90.0)
            var pLng = lng + random.nextDouble(-1.0, 1.0) * 20.0 * Math.toDegrees(radius / 6_371_000.0)
            if (pLng > 180) pLng -= 360
            if (pLng < -180) pLng += 360
            if (GeoUtils.haversineMeters(lat, lng, pLat, pLng) <= radius) {
                assertThat(box.contains(pLat, pLng)).describedAs("center=($lat,$lng) r=$radius p=($pLat,$pLng) box=$box").isTrue()
            }
        }
    }

    @Test
    fun `서울 근처 3km 상자는 위도·경도 모두 좁게 제한한다`() {
        val box = GeoUtils.boundingBox(37.5, 127.0, 3_000.0)

        assertThat(box.maxLat - box.minLat).isBetween(0.05, 0.06)
        assertThat(box.maxLng - box.minLng).isBetween(0.06, 0.08)
    }

    @Test
    fun `극에 닿거나 날짜변경선을 넘으면 경도를 제한하지 않는다`() {
        val nearPole = GeoUtils.boundingBox(89.9, 10.0, 50_000.0)
        val dateLine = GeoUtils.boundingBox(0.0, 179.99, 50_000.0)

        assertThat(nearPole.minLng to nearPole.maxLng).isEqualTo(-180.0 to 180.0)
        assertThat(dateLine.minLng to dateLine.maxLng).isEqualTo(-180.0 to 180.0)
    }

    @Test
    fun `반경이 지구 반 바퀴를 넘으면 전체를 덮는다`() {
        val box = GeoUtils.boundingBox(37.5, 127.0, 21_000_000.0)

        assertThat(box).isEqualTo(GeoUtils.BoundingBox(-90.0, 90.0, -180.0, 180.0))
    }
}
