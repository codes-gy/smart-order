package com.gy.smartorder.common

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 두 좌표 간 직선 거리를 하버사인 공식으로 계산한다.
 * 프론트엔드 mock(`src/utils/geo.ts`)과 동일한 지구 반지름 상수·공식을 사용해
 * 실제 API로 전환돼도 거리 계산 결과가 어긋나지 않도록 맞춘다.
 */
object GeoUtils {
    const val EARTH_RADIUS_METERS = 6_371_000.0

    fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val radLat1 = Math.toRadians(lat1)
        val radLat2 = Math.toRadians(lat2)

        val sinDLat = sin(dLat / 2)
        val sinDLng = sin(dLng / 2)
        val h = sinDLat * sinDLat + cos(radLat1) * cos(radLat2) * sinDLng * sinDLng

        return EARTH_RADIUS_METERS * 2 * atan2(sqrt(h), sqrt(1 - h))
    }

    /** 위경도 사각형. 경계 포함. */
    data class BoundingBox(val minLat: Double, val maxLat: Double, val minLng: Double, val maxLng: Double) {
        fun contains(lat: Double, lng: Double): Boolean = lat in minLat..maxLat && lng in minLng..maxLng
    }

    private val WHOLE_EARTH = BoundingBox(-90.0, 90.0, -180.0, 180.0)

    /**
     * 중심에서 [radiusMeters] 안의 모든 점을 담는 가장 작은 위경도 사각형(보수적 — 반경 밖 점도 일부 들어온다).
     * 경도 폭은 asin(sin(r/R) / cos(위도))(구면에서 정확한 최대 경도 차).
     * 극에 닿거나 날짜변경선(±180°)을 넘으면 경도는 제한하지 않는다 — 놓치지 않는 쪽을 택한다.
     */
    fun boundingBox(lat: Double, lng: Double, radiusMeters: Double): BoundingBox {
        val angular = radiusMeters / EARTH_RADIUS_METERS
        if (angular >= Math.PI) return WHOLE_EARTH
        val latDelta = Math.toDegrees(angular)
        val minLat = lat - latDelta
        val maxLat = lat + latDelta
        if (minLat <= -90.0 || maxLat >= 90.0) {
            return BoundingBox(maxOf(minLat, -90.0), minOf(maxLat, 90.0), -180.0, 180.0)
        }
        val ratio = sin(angular) / cos(Math.toRadians(lat))
        if (ratio >= 1.0) return BoundingBox(minLat, maxLat, -180.0, 180.0)
        val lngDelta = Math.toDegrees(asin(ratio))
        val minLng = lng - lngDelta
        val maxLng = lng + lngDelta
        if (minLng < -180.0 || maxLng > 180.0) return BoundingBox(minLat, maxLat, -180.0, 180.0)
        return BoundingBox(minLat, maxLat, minLng, maxLng)
    }
}
