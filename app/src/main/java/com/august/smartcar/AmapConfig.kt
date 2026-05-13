package com.august.smartcar

import android.content.Context
import com.amap.api.maps.MapsInitializer

private const val AMAP_PREFS = "amap_config"
private const val AMAP_KEY_FIELD = "amap_api_key"

fun resolveAmapApiKey(context: Context): String {
    val savedKey = context
        .getSharedPreferences(AMAP_PREFS, Context.MODE_PRIVATE)
        .getString(AMAP_KEY_FIELD, "")
        .orEmpty()
        .trim()

    return if (savedKey.isNotBlank()) savedKey else BuildConfig.AMAP_API_KEY.trim()
}

fun saveAmapApiKey(context: Context, apiKey: String) {
    context.getSharedPreferences(AMAP_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(AMAP_KEY_FIELD, apiKey.trim())
        .apply()
}

fun initAmapSdk(context: Context, apiKey: String = resolveAmapApiKey(context)) {
    val key = apiKey.trim()
    if (key.isBlank()) return

    runCatching {
        MapsInitializer.updatePrivacyShow(context, true, true)
        MapsInitializer.updatePrivacyAgree(context, true)
        MapsInitializer.setApiKey(key)
        MapsInitializer.initialize(context.applicationContext)
    }
}
