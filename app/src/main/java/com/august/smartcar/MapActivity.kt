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
import com.august.smartcar.model.CarTelemetry
import java.util.Locale
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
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
    private var latestTelemetry: CarTelemetry = CarTelemetry()
    private var latestNavigationState: NavigationState = NavigationState()
    private var selectedTargetPoint: LatLng? = null
    private var plannedRouteActive = false
    private var shouldRecenterCamera = true
    private var locationManager: LocationManager? = null
    private val phoneLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!activityAlive || closing || mapReleased) return
            latestPhoneLocation = applyPhoneLocationCalibration(
                LatLng(location.latitude, location.longitude)
            )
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
        latestPhoneLocation = resolvePhoneLocation()?.let(::applyPhoneLocationCalibration)
        latestTelemetry = client.uiState.value.telemetry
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
        val routePoints =
            buildPlannedRoute(carLatLng, targetLatLng, latestTelemetry, latestCarLocation)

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
            routePlanText.text = if (routePoints.size > 2) {
                "路径规划：局部 A* 已生成 ${routePoints.size - 1} 段路径"
            } else {
                "路径规划：局部 A* 已生成直达路径"
            }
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
            if (runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(
                    false
                )
            ) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(
                    false
                )
            ) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }

        providers.forEach { provider ->
            runCatching {
                manager.requestLocationUpdates(
                    provider,
                    1000L,
                    0.5f,
                    phoneLocationListener,
                    Looper.getMainLooper()
                )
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

        val locationManager =
            getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (runCatching { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(
                    false
                )
            ) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (runCatching { locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(
                    false
                )
            ) {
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
        return LatLng(lat + CAR_LOCATION_LAT_OFFSET, lng + CAR_LOCATION_LNG_OFFSET)
    }

    private fun NavigationState.toTargetLatLng(): LatLng? {
        val lat = targetLatitude ?: return null
        val lng = targetLongitude ?: return null
        return LatLng(lat, lng)
    }

    private fun buildPlannedRoute(
        carLatLng: LatLng?,
        targetLatLng: LatLng?,
        telemetry: CarTelemetry,
        carLocation: CarLocation
    ): List<LatLng> {
        if (carLatLng == null || targetLatLng == null) return emptyList()
        return runAStarRoute(carLatLng, targetLatLng, telemetry, carLocation)
    }

    private fun LatLng?.toDisplayText(): String {
        if (this == null) return "--"
        return String.format(Locale.getDefault(), "%.6f, %.6f", latitude, longitude)
    }

    private fun CarLocation.toDisplaySummary(carLatLng: LatLng?): String {
        val altitudeText =
            altitudeM?.let { String.format(Locale.getDefault(), "%.1f m", it) } ?: "--"
        val speedText = speedMps?.let { String.format(Locale.getDefault(), "%.2f m/s", it) } ?: "--"
        val headingText =
            headingDeg?.let { String.format(Locale.getDefault(), "%.1f°", it) } ?: "--"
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

        // 手机定位固定校准量，按”实际坐标 - 手机上报坐标”计算。
        // 在现有基础上继续做固定偏移校准。
        private const val PHONE_LOCATION_LAT_OFFSET = -0.001466
        private const val PHONE_LOCATION_LNG_OFFSET = 0.004612

        // 小车定位固定校准量，按”实际坐标 - 小车上报坐标”计算。
        // TODO: 根据实际测量数据填写校准偏移值。
        private const val CAR_LOCATION_LAT_OFFSET = -0.001466
        private const val CAR_LOCATION_LNG_OFFSET = 0.004612
        private const val A_STAR_GRID_SIZE = 25
        private const val A_STAR_METERS_PER_CELL = 1.5
        private const val A_STAR_MAX_EXPANSIONS = 2500

        private fun applyPhoneLocationCalibration(raw: LatLng): LatLng {
            return LatLng(
                raw.latitude + PHONE_LOCATION_LAT_OFFSET,
                raw.longitude + PHONE_LOCATION_LNG_OFFSET
            )
        }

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

        private fun runAStarRoute(
            start: LatLng,
            goal: LatLng,
            telemetry: CarTelemetry,
            carLocation: CarLocation
        ): List<LatLng> {
            val latScale = 111320.0
            val lngScale = 111320.0 * kotlin.math.abs(cos(Math.toRadians(start.latitude)))
                .coerceAtLeast(0.000001)
            val goalX =
                ((goal.longitude - start.longitude) * lngScale / A_STAR_METERS_PER_CELL).roundToInt()
            val goalY =
                ((goal.latitude - start.latitude) * latScale / A_STAR_METERS_PER_CELL).roundToInt()
            if (abs(goalX) > A_STAR_GRID_SIZE || abs(goalY) > A_STAR_GRID_SIZE) {
                return listOf(start, goal)
            }

            val blocked = buildObstacleCells(telemetry, carLocation)
            val startNode = GridNode(0, 0)
            val goalNode = GridNode(goalX, goalY)
            val frontier = PriorityQueue(compareBy<SearchNode> { it.fScore }.thenBy { it.gScore })
            val cameFrom = mutableMapOf<GridNode, GridNode>()
            val gScore = mutableMapOf(startNode to 0.0)
            frontier.add(SearchNode(startNode, 0.0, heuristic(startNode, goalNode)))
            var expansions = 0

            while (frontier.isNotEmpty() && expansions < A_STAR_MAX_EXPANSIONS) {
                expansions++
                val current = frontier.poll().node
                if (current == goalNode) {
                    return reconstructPath(cameFrom, current).map { node ->
                        LatLng(
                            start.latitude + (node.y * A_STAR_METERS_PER_CELL) / latScale,
                            start.longitude + (node.x * A_STAR_METERS_PER_CELL) / lngScale
                        )
                    }
                }

                neighborsOf(current).forEach { (neighbor, stepCost) ->
                    if (neighbor in blocked) return@forEach
                    if (abs(neighbor.x) > A_STAR_GRID_SIZE || abs(neighbor.y) > A_STAR_GRID_SIZE) return@forEach

                    val tentativeG = (gScore[current] ?: Double.POSITIVE_INFINITY) + stepCost
                    if (tentativeG < (gScore[neighbor] ?: Double.POSITIVE_INFINITY)) {
                        cameFrom[neighbor] = current
                        gScore[neighbor] = tentativeG
                        frontier.add(
                            SearchNode(
                                neighbor,
                                tentativeG,
                                tentativeG + heuristic(neighbor, goalNode)
                            )
                        )
                    }
                }
            }

            return listOf(start, goal)
        }

        private fun buildObstacleCells(
            telemetry: CarTelemetry,
            carLocation: CarLocation
        ): Set<GridNode> {
            val blocked = mutableSetOf<GridNode>()
            val headingDeg = carLocation.headingDeg ?: 0.0
            val headingRad = Math.toRadians(headingDeg)
            val forwardX = sin(headingRad)
            val forwardY = cos(headingRad)
            val rightX = cos(headingRad)
            val rightY = -sin(headingRad)

            fun addObstacle(
                centerForwardMeters: Double,
                centerRightMeters: Double,
                radiusCells: Int
            ) {
                val centerX =
                    ((forwardX * centerForwardMeters + rightX * centerRightMeters) / A_STAR_METERS_PER_CELL).roundToInt()
                val centerY =
                    ((forwardY * centerForwardMeters + rightY * centerRightMeters) / A_STAR_METERS_PER_CELL).roundToInt()
                for (dx in -radiusCells..radiusCells) {
                    for (dy in -radiusCells..radiusCells) {
                        if (dx * dx + dy * dy <= radiusCells * radiusCells) {
                            blocked.add(GridNode(centerX + dx, centerY + dy))
                        }
                    }
                }
            }

            val distance = telemetry.distanceCm?.toDouble()?.div(100.0)
            if (distance != null && distance > 0.0 && distance <= 4.0) {
                addObstacle(distance, 0.0, 2)
            }
            if (telemetry.irLeftBlocked) {
                addObstacle(1.2, -0.9, 2)
            }
            if (telemetry.irRightBlocked) {
                addObstacle(1.2, 0.9, 2)
            }

            return blocked
        }

        private fun neighborsOf(node: GridNode): List<Pair<GridNode, Double>> {
            return listOf(
                GridNode(node.x + 1, node.y) to 1.0,
                GridNode(node.x - 1, node.y) to 1.0,
                GridNode(node.x, node.y + 1) to 1.0,
                GridNode(node.x, node.y - 1) to 1.0,
                GridNode(node.x + 1, node.y + 1) to 1.414,
                GridNode(node.x + 1, node.y - 1) to 1.414,
                GridNode(node.x - 1, node.y + 1) to 1.414,
                GridNode(node.x - 1, node.y - 1) to 1.414,
            )
        }

        private fun heuristic(from: GridNode, to: GridNode): Double {
            val dx = (from.x - to.x).toDouble()
            val dy = (from.y - to.y).toDouble()
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }

        private fun reconstructPath(
            cameFrom: Map<GridNode, GridNode>,
            end: GridNode
        ): List<GridNode> {
            val path = mutableListOf(end)
            var current = end
            while (true) {
                val previous = cameFrom[current] ?: break
                current = previous
                path += current
            }
            return path.asReversed()
        }
    }
}

private data class GridNode(val x: Int, val y: Int)

private data class SearchNode(
    val node: GridNode,
    val gScore: Double,
    val fScore: Double
)
