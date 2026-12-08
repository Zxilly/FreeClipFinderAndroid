package dev.zxilly.freeclipfinder.model

data class Point(val latitude: Double, val longitude: Double)

enum class CoordinateSystem {
    WGS84,
    GCJ02,
    BD09;

    companion object {
        fun fromWire(type: String?) = when (type) {
            "1" -> WGS84
            "2" -> BD09
            else -> GCJ02
        }
    }
}

data class Position(
    val original: Point,
    val system: CoordinateSystem,
    val accuracy: Double?,
    val time: Long?,
    val stale: Boolean,
    val wgs84: Point,
    val gcj02: Point
)
