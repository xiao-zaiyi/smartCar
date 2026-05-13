package com.august.smartcar

import android.content.Context
import android.content.Intent
import com.august.smartcar.model.CarLocation
import org.json.JSONObject
import java.io.File

object SmartCarSnapshotStore {
    private const val SNAPSHOT_FILE = "smartcar_location_snapshot.json"
    const val ACTION_LOCATION_UPDATED = "com.august.smartcar.LOCATION_UPDATED"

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

        runCatching {
            context.sendBroadcast(
                Intent(ACTION_LOCATION_UPDATED)
                    .setPackage(context.packageName)
                    .putExtra("source", location.source)
                    .putExtra("valid", location.valid)
                    .putExtra("latitude", location.latitude)
                    .putExtra("longitude", location.longitude)
                    .putExtra("altitude_m", location.altitudeM)
                    .putExtra("speed_mps", location.speedMps)
                    .putExtra("heading_deg", location.headingDeg)
                    .putExtra("satellites", location.satellites ?: -1)
            )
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

    fun loadLocationFromIntent(intent: Intent): CarLocation {
        return CarLocation(
            source = intent.getStringExtra("source").orEmpty().ifBlank { "ATK1218-BD" },
            valid = intent.getBooleanExtra("valid", false),
            latitude = intent.getDoubleExtra("latitude", Double.NaN).takeUnless { it.isNaN() },
            longitude = intent.getDoubleExtra("longitude", Double.NaN).takeUnless { it.isNaN() },
            altitudeM = intent.getDoubleExtra("altitude_m", Double.NaN).takeUnless { it.isNaN() },
            speedMps = intent.getDoubleExtra("speed_mps", Double.NaN).takeUnless { it.isNaN() },
            headingDeg = intent.getDoubleExtra("heading_deg", Double.NaN).takeUnless { it.isNaN() },
            satellites = intent.getIntExtra("satellites", -1).takeIf { it >= 0 }
        )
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
