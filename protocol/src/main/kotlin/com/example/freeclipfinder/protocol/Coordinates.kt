package com.example.freeclipfinder.protocol

import kotlin.math.*

data class Point(val latitude: Double, val longitude: Double)

enum class CoordinateSystem {
  WGS84, GCJ02, BD09;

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
) {
  val wgs84: Point get() = when (system) {
    CoordinateSystem.WGS84 -> original
    CoordinateSystem.GCJ02 -> Coordinates.gcjToWgs(original)
    CoordinateSystem.BD09 -> Coordinates.gcjToWgs(Coordinates.bdToGcj(original))
  }

  val gcj02: Point get() = when (system) {
    CoordinateSystem.WGS84 -> Coordinates.wgsToGcj(original)
    CoordinateSystem.GCJ02 -> original
    CoordinateSystem.BD09 -> Coordinates.bdToGcj(original)
  }
}

object Coordinates {
  private const val a = 6378245.0
  private const val ee = 0.00669342162296594323
  private const val xPI = PI * 3000 / 180

  private fun inside(lat: Double, lng: Double) = lng > 73.66 && lng < 135.05 && lat > 3.86 && lat < 53.55

  fun wgsToGcj(point: Point): Point {
    val (lat, lng) = point
    if (!inside(lat, lng)) return point
    val rad = lat / 180 * PI
    val magic = 1 - ee * sin(rad).pow(2)
    val root = sqrt(magic)
    val dLat = transformLat(lng - 105, lat - 35) * 180 / ((a * (1 - ee)) / (magic * root) * PI)
    val dLng = transformLng(lng - 105, lat - 35) * 180 / (a / root * cos(rad) * PI)
    return Point(lat + dLat, lng + dLng)
  }

  fun gcjToWgs(point: Point): Point {
    if (!inside(point.latitude, point.longitude)) return point
    var candidate = point
    repeat(8) {
      val shifted = wgsToGcj(candidate)
      candidate = Point(candidate.latitude + point.latitude - shifted.latitude,
        candidate.longitude + point.longitude - shifted.longitude)
    }
    return candidate
  }

  fun bdToGcj(point: Point): Point {
    val x = point.longitude - 0.0065
    val y = point.latitude - 0.006
    val z = hypot(x, y) - 0.00002 * sin(y * xPI)
    val theta = atan2(y, x) - 0.000003 * cos(x * xPI)
    return Point(z * sin(theta), z * cos(theta))
  }

  private fun transformLat(x: Double, y: Double) =
    -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x)) +
      (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3 +
      (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 +
      (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3

  private fun transformLng(x: Double, y: Double) =
    300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x)) +
      (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3 +
      (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 +
      (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
}
