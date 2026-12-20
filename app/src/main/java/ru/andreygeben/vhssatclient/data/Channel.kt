package ru.andreygeben.vhssatclient.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class Channel(
    val id: Int,
    val name: String,
    @SerialName("channel_number") val channelNumber: Int,
    @SerialName("source_type") val sourceType: String,
    val running: Boolean,
    @SerialName("on_demand") val onDemand: Boolean = false,
    @SerialName("logo_url") val logoUrl: String? = null,
    @SerialName("hls_enabled") val hlsEnabled: Int,
    @SerialName("epg_now") val epgNow: String? = null,
    @SerialName("epg_next") val epgNext: String? = null,
    @SerialName("uptime_human") val uptimeHuman: String? = null,
    @SerialName("started_at_local") val startedAtLocal: String? = null,
    val error: String? = null,
    @SerialName("genre") val genre: String = "",
    /** Globus-TV: 1=stream answered, -1=dead/timeout, 0=not checked. Not sent by server API. */
    @Transient val health: Int = 0,
    @Transient val standaloneMode: Boolean = false,
    @Transient val healthDetail: String? = null,
    @Transient val favorite: Boolean = false,
    @Transient val groupTitle: String? = null
)
