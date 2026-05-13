package com.august.smartcar

import android.content.Context
import com.august.smartcar.model.CarLocation
import org.json.JSONObject
import java.io.File

object SmartCarSnapshotStore {
    private const val SNAPSHOT_FILE = "smartcar_location_snapshot.json"

    fun saveLocation(context: Context, location: CarLocation) {
        val file = snapshotFile(context)
        val payload = JSONObject()
            .put("source", location.source)
            .put("valid", location.valid)
            .put("latitude", location.latitude)
            .put("longitude", location.longitude)
            .put("altitude_m", location.altitudeM)
            .put("speed_mps", location.speedMps)
            .put("heading_deg", location.headingDeg)
            .put("satellites", location.satellites)

        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(payload.toString(), Charsets.UTF_8)
        }
    }

    fun loadLocation(context: Context): CarLocation {
        val file = snapshotFile(context)
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return CarLocation()
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return CarLocation()

        return CarLocation(
            source = json.optString("source", "ATK1218-BD"),
            valid = json.optBoolean("valid", false),
            latitude = json.optNumberOrNull("latitude"),
            longitude = json.optNumberOrNull("longitude"),
            altitudeM = json.optNumberOrNull("altitude_m"),
            speedMps = json.optNumberOrNull("speed_mps"),
            headingDeg = json.optNumberOrNull("heading_deg"),
            satellites = json.optIntOrNull("satellites")
        )
    }

    private fun snapshotFile(context: Context): File {
        return File(context.noBackupFilesDir, SNAPSHOT_FILE)
    }
}

private fun JSONObject.optNumberOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    return optDouble(key)
}

private fun JSONObject.optIntOrNull(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key)
}
