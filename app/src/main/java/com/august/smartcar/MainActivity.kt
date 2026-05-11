package com.august.smartcar

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager as AndroidBluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.august.smartcar.bluetooth.BluetoothManager
import com.august.smartcar.ui.SmartLampScreen
import com.august.smartcar.ui.theme.SmartCarTheme

class MainActivity : ComponentActivity() {
    private lateinit var bluetoothManager: BluetoothManager
    private var bluetoothAdapter: BluetoothAdapter? = null
    
    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            // 所有权限都被授予，可以初始化蓝牙管理器
            Toast.makeText(this, "蓝牙权限已授予", Toast.LENGTH_SHORT).show()
            initBluetoothManager()
            reloadUI()
        } else {
            // 有些权限被拒绝
            Toast.makeText(this, "需要蓝牙权限才能使用此功能", Toast.LENGTH_LONG).show()
        }
    }
    
    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            // 蓝牙已开启
            Toast.makeText(this, "蓝牙已开启", Toast.LENGTH_SHORT).show()
            reloadUI()
        } else {
            // 用户拒绝开启蓝牙
            Toast.makeText(this, "需要开启蓝牙才能使用此功能", Toast.LENGTH_LONG).show()
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        
        // 获取蓝牙适配器
        val bluetoothService = getSystemService(BLUETOOTH_SERVICE) as AndroidBluetoothManager
        bluetoothAdapter = bluetoothService.adapter
        
        // 检查设备是否支持蓝牙
        if (bluetoothAdapter == null) {
            Toast.makeText(this, "此设备不支持蓝牙", Toast.LENGTH_LONG).show()
        } else {
            // 请求蓝牙权限
            requestBluetoothPermissions()
        }
        
        setContent {
            SmartCarTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (::bluetoothManager.isInitialized) {
                        SmartLampScreen(bluetoothManager = bluetoothManager)
                    } else {
                        // 显示一个简单的加载界面
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = androidx.compose.ui.Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
    }
    
    private fun initBluetoothManager() {
        if (!::bluetoothManager.isInitialized) {
            bluetoothManager = BluetoothManager(this)
        }
    }
    
    private fun reloadUI() {
        // 重新加载UI
        setContent {
            SmartCarTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SmartLampScreen(bluetoothManager = bluetoothManager)
                }
            }
        }
    }
    
    private fun requestBluetoothPermissions() {
        // 检查蓝牙是否已开启
        if (bluetoothAdapter?.isEnabled == false) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            enableBluetoothLauncher.launch(enableBtIntent)
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val permissions = arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
            
            val permissionsToRequest = permissions.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }.toTypedArray()
            
            if (permissionsToRequest.isNotEmpty()) {
                bluetoothPermissionLauncher.launch(permissionsToRequest)
            } else {
                // 已有所有权限
                initBluetoothManager()
            }
        } else {
            val permissions = arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN
            )
            
            val permissionsToRequest = permissions.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }.toTypedArray()
            
            if (permissionsToRequest.isNotEmpty()) {
                bluetoothPermissionLauncher.launch(permissionsToRequest)
            } else {
                // 已有所有权限
                initBluetoothManager()
            }
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        if (::bluetoothManager.isInitialized) {
            bluetoothManager.disconnect()
        }
    }
}
