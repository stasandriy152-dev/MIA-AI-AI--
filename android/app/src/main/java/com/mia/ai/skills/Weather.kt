package com.mia.ai.skills

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Free weather with no key and no location permission: Open-Meteo (forecast + place search) and, when the
 * user named no place and none is saved, a rough position from the internet address (ipwho.is).
 */
class Weather(private val http: OkHttpClient) {
    data class Place(val name: String, val lat: Double, val lon: Double)

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun get(url: String): JsonObject? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", "SofiaAI-Android").build()).execute().use { r ->
                if (!r.isSuccessful) null else json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
            }
        }.getOrNull()
    }

    suspend fun findPlace(name: String): Place? {
        val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("name", name.trim()).addQueryParameter("count", "1")
            .addQueryParameter("language", "uk").addQueryParameter("format", "json").build().toString()
        val first = (get(url)?.get("results") as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val lat = first.num("latitude") ?: return null
        val lon = first.num("longitude") ?: return null
        return Place(first.str("name") ?: name, lat, lon)
    }

    suspend fun placeFromNetwork(): Place? {
        val o = get("https://ipwho.is/?fields=success,city,latitude,longitude") ?: return null
        if ((o["success"] as? JsonPrimitive)?.contentOrNull == "false") return null
        return Place(o.str("city") ?: "your area", o.num("latitude") ?: return null, o.num("longitude") ?: return null)
    }

    /** A short English summary for the voice model (it retells it in Ukrainian), or null when offline. */
    suspend fun forecast(place: Place): String? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${place.lat}&longitude=${place.lon}" +
            "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=auto&forecast_days=2&wind_speed_unit=ms"
        val o = get(url) ?: return null
        val cur = o["current"] as? JsonObject
        val daily = o["daily"] as? JsonObject
        fun day(key: String, i: Int) = ((daily?.get(key) as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.doubleOrNull
        return buildString {
            append("Weather in ${place.name}: ")
            if (cur != null) {
                append("now ${cur.num("temperature_2m")?.let { Math.round(it) }}°C")
                cur.num("apparent_temperature")?.let { append(" (feels like ${Math.round(it)}°C)") }
                cur.num("weather_code")?.let { append(", ${describe(it.toInt())}") }
                cur.num("wind_speed_10m")?.let { append(", wind ${Math.round(it)} m/s") }
                append(". ")
            }
            for ((i, label) in listOf(0 to "Today", 1 to "Tomorrow")) {
                val max = day("temperature_2m_max", i) ?: continue
                append("$label: ${Math.round(day("temperature_2m_min", i) ?: max)}…${Math.round(max)}°C")
                day("weather_code", i)?.let { append(", ${describe(it.toInt())}") }
                day("precipitation_probability_max", i)?.let { append(", chance of rain/snow ${Math.round(it)}%") }
                append(". ")
            }
        }.trim()
    }

    companion object {
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull

        /** WMO weather codes used by Open-Meteo. */
        fun describe(code: Int): String = when (code) {
            0 -> "clear sky"
            1 -> "mainly clear"
            2 -> "partly cloudy"
            3 -> "overcast"
            45, 48 -> "fog"
            51, 53, 55 -> "drizzle"
            56, 57 -> "freezing drizzle"
            61 -> "light rain"
            63 -> "rain"
            65 -> "heavy rain"
            66, 67 -> "freezing rain"
            71 -> "light snow"
            73 -> "snow"
            75 -> "heavy snow"
            77 -> "snow grains"
            80, 81 -> "rain showers"
            82 -> "violent rain showers"
            85, 86 -> "snow showers"
            95 -> "thunderstorm"
            96, 99 -> "thunderstorm with hail"
            else -> "weather code $code"
        }
    }
}
