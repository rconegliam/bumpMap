package com.rconegliam.bumpmap.report

import com.google.gson.annotations.SerializedName
import java.text.NumberFormat

internal data class MunicipalReport(
    val city: ReportCity,
    val cities: List<ReportCity>,
    val summary: MunicipalSummary,
    val segments: List<RankedSegment>,
    val streets: List<RankedStreet>,
    val bounds: List<Double>? = null,
)

internal data class ReportCity(val id: String, val name: String)

internal data class MunicipalSummary(
    val km: Double,
    val passages: Long,
    val potholes: Long,
    @SerializedName("speed_bumps") val speedBumps: Long,
    @SerializedName("last_update") val lastUpdate: String?,
    val quality: Map<String, Long>,
) {
    fun speedBumpsPerKm(number: NumberFormat): String {
        if (km <= 0) return "—"
        val rate = speedBumps / km
        val minimum = 0.01
        return if (rate > 0 && rate < minimum) "< ${number.format(minimum)}" else number.format(rate)
    }
}

internal data class RankedSegment(
    val name: String,
    val penalty: Long,
    val quality: String,
    val passages: Long,
    val potholes: Long,
    @SerializedName("speed_bumps") val speedBumps: Long,
    val latitude: Double,
    val longitude: Double,
)

internal data class RankedStreet(
    val name: String,
    val penalty: Double,
    val segments: Long,
    val potholes: Long,
    @SerializedName("speed_bumps") val speedBumps: Long,
    val bounds: List<Double>? = null,
)
