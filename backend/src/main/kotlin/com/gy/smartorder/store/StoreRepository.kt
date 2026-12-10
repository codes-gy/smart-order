package com.gy.smartorder.store

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface StoreRepository : JpaRepository<Store, Long> {
    // 사업자번호 확인
    fun existsByBusinessNumber(busNumber: String): Boolean

    /**
     * 거리순 매장 한 페이지. 각 행은 [id, distanceMeters].
     * 1) 위경도 사각형(`idx_store_lat_lng (latitude, longitude)` 인덱스로 거른다)
     * 2) 그 안에서 하버사인 거리(GeoUtils와 같은 지구 반지름)를 계산해 반경 [radius] 이하만 남기고
     * 3) keyset (lastDistance, lastId) 뒤부터 거리·id 순으로 [limit]행.
     * 사각형이 원을 완전히 덮으므로 "반경 이하"인 행은 하나도 빠지지 않는다. 첫 페이지는 lastDistance = -1.
     * H2(MODE=PostgreSQL, local/test)와 PostgreSQL(prod) 양쪽에서 동작하는 함수만 쓴다(docs/adr/0013).
     */
    @Query(
        value = """
            SELECT t.id, t.distance FROM ($DISTANCE_SUBQUERY) t
            WHERE t.distance <= :radius
              AND (t.distance > :lastDistance OR (t.distance = :lastDistance AND t.id > :lastId))
            ORDER BY t.distance, t.id
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findNearestWithin(
        @Param("lat") lat: Double,
        @Param("lng") lng: Double,
        @Param("minLat") minLat: Double,
        @Param("maxLat") maxLat: Double,
        @Param("minLng") minLng: Double,
        @Param("maxLng") maxLng: Double,
        @Param("radius") radius: Double,
        @Param("lastDistance") lastDistance: Double,
        @Param("lastId") lastId: Long,
        @Param("limit") limit: Int,
    ): List<Array<Any>>

    companion object {
        // LEAST(1.0, ...)는 부동소수점 오차로 ASIN 인자가 1을 살짝 넘는 경우를 막는다.
        // 결과를 DOUBLE PRECISION으로 고정한다 — H2는 6371000.0 같은 리터럴과 곱하면 더 정밀한 숫자 타입이 되어,
        // 커서로 돌려받은 Double 값과 같은 행을 다시 비교할 때 미세하게 달라져 중복이 생긴다.
        const val DISTANCE_SUBQUERY = """
            SELECT s.id AS id,
                   CAST(2 * 6371000.0 * ASIN(LEAST(1.0, SQRT(
                       POWER(SIN(RADIANS(s.latitude - :lat) / 2), 2)
                       + COS(RADIANS(:lat)) * COS(RADIANS(s.latitude)) * POWER(SIN(RADIANS(s.longitude - :lng) / 2), 2)
                   ))) AS DOUBLE PRECISION) AS distance
            FROM store s
            WHERE s.latitude BETWEEN :minLat AND :maxLat
              AND s.longitude BETWEEN :minLng AND :maxLng
        """
    }
}
