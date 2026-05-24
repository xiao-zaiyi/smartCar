package com.august.smartcar

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.august.smartcar.model.CarLocation
import com.august.smartcar.model.NavigationState
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class MapActivity : ComponentActivity() {
    private val client get() = SmartCarSession.client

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
    private var mapReleased = false
    private var closing = false
    private lateinit var phoneLocationText: TextView
    private lateinit var carLocationText: TextView
    private lateinit var routePlanText: TextView
    private lateinit var targetPointText: TextView
    private lateinit var navigationStatusText: TextView

    private var latestPhoneLocation: LatLng? = null
    private var latestCarLocation: CarLocation = CarLocation()
    private var latestNavigationState: NavigationState = NavigationState()
    private var selectedTargetPoint: LatLng? = null
    private var plannedRouteActive = false
    private var shouldRecenterCamera = true
    private var locationManager: LocationManager? = null
    private val phoneLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!activityAlive || closing || mapReleased) return
            latestPhoneLocation = LatLng(location.latitude, location.longitude)
            shouldRecenterCamera = true
            renderMap()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_map)

        mapView = findViewById(R.id.mapView)
        phoneLocationText = findViewById(R.id.phoneLocationText)
        carLocationText = findViewById(R.id.carLocationText)
        routePlanText = findViewById(R.id.routePlanText)
        targetPointText = findViewById(R.id.targetPointText)
        navigationStatusText = findViewById(R.id.navigationStatusText)

        val savedKey = resolveAmapApiKey(this)
        initAmapSdk(this, savedKey)

        mapView.onCreate(savedInstanceState)
        map = mapView.map?.apply {
            uiSettings.isZoomControlsEnabled = false
            uiSettings.isCompassEnabled = false
            uiSettings.isRotateGesturesEnabled = true
            uiSettings.isTiltGesturesEnabled = false
            setOnMapLongClickListener { latLng ->
                selectedTargetPoint = latLng
                plannedRouteActive = true
                shouldRecenterCamera = true
                renderMap()
                Toast.makeText(
                    this@MapActivity,
                    "已选择目标点：${latLng.toDisplayText()}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        restoreNavigationTarget()

        findViewById<Button>(R.id.backButton).setOnClickListener {
            safeFinish()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                safeFinish()
            }
        })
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
            refreshMapSnapshot()
        }
        findViewById<Button>(R.id.startNavigationButton).setOnClickListener {
            startNavigation()
        }
        findViewById<Button>(R.id.cancelNavigationButton).setOnClickListener {
            client.cancelNavigation()
            latestNavigationState = latestNavigationState.copy(
                active = false,
                status = "cancelled",
                message = "导航已取消"
            )
            renderMap()
        }

        ensureLocationPermission()
    }

    override fun onResume() {
        super.onResume()
        if (mapReleased || closing) return
        activityAlive = true
        mapView.onResume()
        registerPhoneLocationUpdates()
        mainHandler.post(refreshRunnable)
    }

    override fun onPause() {
        activityAlive = false
        mainHandler.removeCallbacksAndMessages(null)
        unregisterPhoneLocationUpdates()
        if (!mapReleased) {
            runCatching { mapView.onPause() }
        }
        super.onPause()
    }

    override fun onDestroy() {
        releaseMap()
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (!mapReleased) {
            mapView.onLowMemory()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!mapReleased) {
            mapView.onSaveInstanceState(outState)
        }
    }

    private fun refreshMapSnapshot() {
        if (!activityAlive || isFinishing || isDestroyed) return
        latestCarLocation = SmartCarSnapshotStore.loadLocation(this)
        latestPhoneLocation = resolvePhoneLocation()
        latestNavigationState = client.uiState.value.navigation

        if (selectedTargetPoint == null && latestNavigationState.active) {
            selectedTargetPoint = latestNavigationState.toTargetLatLng()
        }
        renderMap()
    }

    private fun renderMap() {
        if (!activityAlive || isFinishing || isDestroyed) return
        val activeMap = map ?: return
        val phoneLatLng = latestPhoneLocation
        val carLatLng = latestCarLocation.toLatLng()
        val targetLatLng = selectedTargetPoint ?: latestNavigationState.toTargetLatLng()
        val routePoints = buildPlannedRoute(carLatLng, targetLatLng)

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

        targetLatLng?.let {
            activeMap.addMarker(
                MarkerOptions()
                    .position(it)
                    .title("目标点")
                    .snippet("长按地图重新选择")
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_GREEN))
            )
        }

        if (plannedRouteActive && routePoints.size >= 2) {
            activeMap.addPolyline(
                PolylineOptions()
                    .addAll(routePoints)
                    .width(12f)
                    .color(android.graphics.Color.argb(210, 64, 210, 255))
            )
            routePlanText.text = "路径规划：已生成起点到目标点的直线路径"
        } else if (phoneLatLng != null && carLatLng != null) {
            activeMap.addPolyline(
                PolylineOptions()
                    .add(phoneLatLng, carLatLng)
                    .width(10f)
                    .color(android.graphics.Color.argb(140, 240, 184, 75))
            )
            routePlanText.text = "路径规划：待规划，长按地图选择目标点"
        } else {
            routePlanText.text = "路径规划：缺少小车定位或目标点"
        }

        phoneLocationText.text = "手机：${phoneLatLng.toDisplayText()}"
        carLocationText.text = latestCarLocation.toDisplaySummary(carLatLng)
        targetPointText.text = "目标点：${targetLatLng.toDisplayText()}"
        navigationStatusText.text = buildNavigationStatusText(targetLatLng)
        focusMapIfNeeded()
    }

    private fun buildNavigationStatusText(targetLatLng: LatLng?): String {
        val distanceText = latestNavigationState.distanceM
            ?.let { String.format(Locale.getDefault(), "%.1f m", it) }
            ?: "--"
        val bearingText = latestNavigationState.bearingDeg
            ?.let { String.format(Locale.getDefault(), "%.1f°", it) }
            ?: "--"
        val targetText = targetLatLng.toDisplayText()
        return "导航状态：${latestNavigationState.message}  目标 $targetText  距离 $distanceText  方位 $bearingText"
    }

    private fun restoreNavigationTarget() {
        val state = client.uiState.value.navigation
        latestNavigationState = state
        selectedTargetPoint = state.toTargetLatLng()
    }

    private fun startNavigation() {
        val target = selectedTargetPoint
        if (target == null) {
            Toast.makeText(this, "请先长按地图选择目标点", Toast.LENGTH_SHORT).show()
            return
        }
        if (!latestCarLocation.valid || latestCarLocation.latitude == null || latestCarLocation.longitude == null) {
            Toast.makeText(this, "小车当前位置无效，无法开始导航", Toast.LENGTH_SHORT).show()
            return
        }

        plannedRouteActive = true
        client.sendNavigationTarget(target.latitude, target.longitude)
        latestNavigationState = latestNavigationState.copy(
            active = true,
            status = "pending",
            message = "导航目标已发送",
            targetLatitude = target.latitude,
            targetLongitude = target.longitude,
            distanceM = distanceMeters(latestCarLocation.toLatLng(), target),
            bearingDeg = bearingBetween(latestCarLocation.toLatLng(), target)
        )
        renderMap()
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
        val targetLatLng = selectedTargetPoint ?: latestNavigationState.toTargetLatLng()

        if (lastFocusMode == FOCUS_AUTO) {
            val focusPoints = listOfNotNull(phoneLatLng, carLatLng, targetLatLng)
            if (focusPoints.isNotEmpty()) {
                val center = LatLng(
                    focusPoints.map { it.latitude }.average(),
                    focusPoints.map { it.longitude }.average()
                )
                activeMap.moveCamera(CameraUpdateFactory.newLatLngZoom(center, 15f))
                return
            }
        }

        val focusPoint = when (lastFocusMode) {
            FOCUS_PHONE -> phoneLatLng ?: carLatLng ?: targetLatLng
            FOCUS_CAR -> carLatLng ?: targetLatLng ?: phoneLatLng
            else -> targetLatLng ?: carLatLng ?: phoneLatLng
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
                LOCATION_PERMISSION_REQUEST_CODE
            )
        } else {
            registerPhoneLocationUpdates()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != LOCATION_PERMISSION_REQUEST_CODE) return
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            registerPhoneLocationUpdates()
            refreshMapSnapshot()
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerPhoneLocationUpdates() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) return

        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = manager
        val providers = buildList {
            if (runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }

        providers.forEach { provider ->
            runCatching {
                manager.requestLocationUpdates(provider, 1000L, 0.5f, phoneLocationListener, Looper.getMainLooper())
            }
        }
    }

    private fun unregisterPhoneLocationUpdates() {
        locationManager?.let { manager ->
            runCatching { manager.removeUpdates(phoneLocationListener) }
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

    private fun NavigationState.toTargetLatLng(): LatLng? {
        val lat = targetLatitude ?: return null
        val lng = targetLongitude ?: return null
        return LatLng(lat, lng)
    }

    private fun buildPlannedRoute(carLatLng: LatLng?, targetLatLng: LatLng?): List<LatLng> {
        if (carLatLng == null || targetLatLng == null) return emptyList()
        return listOf(carLatLng, targetLatLng)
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
        if (closing) return
        closing = true
        releaseMap()
        finish()
    }

    private fun releaseMap() {
        if (mapReleased) return
        mapReleased = true
        activityAlive = false
        mainHandler.removeCallbacksAndMessages(null)
        unregisterPhoneLocationUpdates()
        map = null
        if (::mapView.isInitialized) {
            runCatching { mapView.onPause() }
            runCatching { mapView.onDestroy() }
        }
    }

    companion object {
        private const val FOCUS_AUTO = 0
        private const val FOCUS_PHONE = 1
        private const val FOCUS_CAR = 2
        private const val LOCATION_PERMISSION_REQUEST_CODE = 1001

        private fun distanceMeters(from: LatLng?, to: LatLng?): Double? {
            if (from == null || to == null) return null
            val result = FloatArray(1)
            Location.distanceBetween(
                from.latitude,
                from.longitude,
                to.latitude,
                to.longitude,
                result
            )
            return result[0].toDouble()
        }

        private fun bearingBetween(from: LatLng?, to: LatLng?): Double? {
            if (from == null || to == null) return null
            val fromLat = Math.toRadians(from.latitude)
            val fromLng = Math.toRadians(from.longitude)
            val toLat = Math.toRadians(to.latitude)
            val toLng = Math.toRadians(to.longitude)
            val deltaLng = toLng - fromLng

            val y = sin(deltaLng) * cos(toLat)
            val x = cos(fromLat) * sin(toLat) - sin(fromLat) * cos(toLat) * cos(deltaLng)
            val bearing = Math.toDegrees(atan2(y, x))
            return (bearing + 360.0) % 360.0
        }
    }
}
