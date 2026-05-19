package com.august.smartcar

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.august.smartcar.model.CarLocation
import java.util.Locale

class MapActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!activityAlive || isFinishing || isDestroyed) return
            refreshMapSnapshot()
            mainHandler.postDelayed(this, 1000L)
        }
    }
    private var lastFocusMode = FOCUS_AUTO
    private lateinit var mapView: MapView
    private var map: AMap? = null
    private var activityAlive = false
    private lateinit var phoneLocationText: TextView
    private lateinit var carLocationText: TextView
    private lateinit var routePlanText: TextView

    private var latestPhoneLocation: LatLng? = null
    private var latestCarLocation: CarLocation = CarLocation()
    private var plannedRouteActive = false
    private var shouldRecenterCamera = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_map)

        MapsInitializer.setTextureDestroyedRender(true)
        mapView = findViewById(R.id.mapView)
        phoneLocationText = findViewById(R.id.phoneLocationText)
        carLocationText = findViewById(R.id.carLocationText)
        routePlanText = findViewById(R.id.routePlanText)

        val savedKey = resolveAmapApiKey(this)
        initAmapSdk(this, savedKey)

        mapView.onCreate(savedInstanceState)
        map = mapView.map?.apply {
            uiSettings.isZoomControlsEnabled = false
            uiSettings.isCompassEnabled = false
            uiSettings.isRotateGesturesEnabled = true
            uiSettings.isTiltGesturesEnabled = false
        }

        findViewById<Button>(R.id.backButton).setOnClickListener {
            safeFinish()
        }
        findViewById<Button>(R.id.focusPhoneButton).setOnClickListener {
            lastFocusMode = FOCUS_PHONE
            shouldRecenterCamera = true
            focusMapIfNeeded()
        }
        findViewById<Button>(R.id.focusCarButton).setOnClickListener {
            lastFocusMode = FOCUS_CAR
            shouldRecenterCamera = true
            focusMapIfNeeded()
        }
        findViewById<Button>(R.id.focusAllButton).setOnClickListener {
            lastFocusMode = FOCUS_AUTO
            shouldRecenterCamera = true
            focusMapIfNeeded()
        }
        findViewById<Button>(R.id.planRouteButton).setOnClickListener {
            plannedRouteActive = true
            renderMap()
        }
        findViewById<Button>(R.id.refreshMapButton).setOnClickListener {
            plannedRouteActive = false
            refreshMapSnapshot()
        }

        ensureLocationPermission()
    }

    override fun onResume() {
        super.onResume()
        activityAlive = true
        mapView.onResume()
        mainHandler.post(refreshRunnable)
    }

    override fun onPause() {
        activityAlive = false
        mainHandler.removeCallbacksAndMessages(null)
        mapView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        activityAlive = false
        mainHandler.removeCallbacksAndMessages(null)
        map = null
        mapView.onDestroy()
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    private fun refreshMapSnapshot() {
        if (!activityAlive || isFinishing || isDestroyed) return
        latestCarLocation = SmartCarSnapshotStore.loadLocation(this)
        latestPhoneLocation = resolvePhoneLocation()
        renderMap()
    }

    private fun renderMap() {
        if (!activityAlive || isFinishing || isDestroyed) return
        val activeMap = map ?: return
        val phoneLatLng = latestPhoneLocation
        val carLatLng = latestCarLocation.toLatLng()
        val routePoints = buildPlannedRoute(phoneLatLng, carLatLng)

        activeMap.clear()
        phoneLatLng?.let {
            activeMap.addMarker(
                MarkerOptions()
                    .position(it)
                    .title("手机")
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))
            )
        }
        carLatLng?.let {
            activeMap.addMarker(
                MarkerOptions()
                    .position(it)
                    .title("小车")
                    .snippet(latestCarLocation.source)
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_ORANGE))
            )
        }
        if (plannedRouteActive && routePoints.size >= 2) {
            activeMap.addPolyline(
                PolylineOptions()
                    .addAll(routePoints)
                    .width(12f)
                    .color(android.graphics.Color.argb(210, 64, 210, 255))
            )
            routePlanText.text = "路径规划：已生成 ${routePoints.size - 1} 段路线"
        } else if (phoneLatLng != null && carLatLng != null) {
            activeMap.addPolyline(
                PolylineOptions()
                    .add(phoneLatLng, carLatLng)
                    .width(10f)
                    .color(android.graphics.Color.argb(140, 240, 184, 75))
            )
            routePlanText.text = "路径规划：待规划"
        } else {
            routePlanText.text = "路径规划：缺少手机或小车位置"
        }

        phoneLocationText.text = "手机：${phoneLatLng.toDisplayText()}"
        carLocationText.text = latestCarLocation.toDisplaySummary(carLatLng)
        focusMapIfNeeded()
    }

    private fun focusMapIfNeeded() {
        if (!shouldRecenterCamera) return
        focusMap()
        shouldRecenterCamera = false
    }

    private fun focusMap() {
        val activeMap = map ?: return
        val phoneLatLng = latestPhoneLocation
        val carLatLng = latestCarLocation.toLatLng()

        if (lastFocusMode == FOCUS_AUTO && phoneLatLng != null && carLatLng != null) {
            val center = LatLng(
                (phoneLatLng.latitude + carLatLng.latitude) / 2.0,
                (phoneLatLng.longitude + carLatLng.longitude) / 2.0
            )
            activeMap.moveCamera(CameraUpdateFactory.newLatLngZoom(center, 14f))
            return
        }

        val focusPoint = when (lastFocusMode) {
            FOCUS_PHONE -> phoneLatLng ?: carLatLng
            FOCUS_CAR -> carLatLng ?: phoneLatLng
            else -> carLatLng ?: phoneLatLng
        } ?: return

        activeMap.moveCamera(CameraUpdateFactory.newLatLngZoom(focusPoint, 16f))
    }

    private fun ensureLocationPermission() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!fineGranted && !coarseGranted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                1001
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolvePhoneLocation(): LatLng? {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) return null

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (runCatching { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (runCatching { locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }

        val lastKnown = providers
            .mapNotNull { provider ->
                runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
            }
            .maxByOrNull(Location::getTime)

        return lastKnown?.let { LatLng(it.latitude, it.longitude) }
    }

    private fun CarLocation.toLatLng(): LatLng? {
        val lat = latitude ?: return null
        val lng = longitude ?: return null
        if (!valid) return null
        return LatLng(lat, lng)
    }

    private fun buildPlannedRoute(phoneLatLng: LatLng?, carLatLng: LatLng?): List<LatLng> {
        if (phoneLatLng == null || carLatLng == null) return emptyList()
        return listOf(
            carLatLng,
            LatLng(carLatLng.latitude, phoneLatLng.longitude),
            phoneLatLng
        )
    }

    private fun LatLng?.toDisplayText(): String {
        if (this == null) return "--"
        return String.format(Locale.getDefault(), "%.6f, %.6f", latitude, longitude)
    }

    private fun CarLocation.toDisplaySummary(carLatLng: LatLng?): String {
        val altitudeText = altitudeM?.let { String.format(Locale.getDefault(), "%.1f m", it) } ?: "--"
        val speedText = speedMps?.let { String.format(Locale.getDefault(), "%.2f m/s", it) } ?: "--"
        val headingText = headingDeg?.let { String.format(Locale.getDefault(), "%.1f°", it) } ?: "--"
        val satellitesText = satellites?.toString() ?: "--"
        return buildString {
            append("小车：")
            append(carLatLng.toDisplayText())
            append("  来源 ")
            append(source)
            append("  海拔 ")
            append(altitudeText)
            append("  卫星 ")
            append(satellitesText)
            append("  速度 ")
            append(speedText)
            append("  航向 ")
            append(headingText)
        }
    }

    private fun safeFinish() {
        activityAlive = false
        mainHandler.removeCallbacksAndMessages(null)
        finish()
    }

    companion object {
        private const val FOCUS_AUTO = 0
        private const val FOCUS_PHONE = 1
        private const val FOCUS_CAR = 2
    }
}
