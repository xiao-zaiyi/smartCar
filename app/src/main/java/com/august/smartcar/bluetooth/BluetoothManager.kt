package com.august.smartcar.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class BluetoothManager(private val context: Context) {
    private val TAG = "BluetoothManager"
    private val bluetoothAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var bluetoothSocket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private var inputStream: InputStream? = null
    
    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()
    
    private val _connectedDevice = MutableStateFlow<BluetoothDevice?>(null)
    val connectedDevice: StateFlow<BluetoothDevice?> = _connectedDevice.asStateFlow()
    
    // 用于连接失败的提示信息
    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError: StateFlow<String?> = _connectionError.asStateFlow()
    
    enum class ConnectionState {
        CONNECTED, DISCONNECTED, CONNECTING
    }
    
    fun isBluetoothSupported(): Boolean {
        return bluetoothAdapter != null
    }
    
    fun isBluetoothEnabled(): Boolean {
        return bluetoothAdapter?.isEnabled == true
    }
    
    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDevice> {
        if (!hasBluetoothPermissions()) {
            Log.e(TAG, "缺少蓝牙权限")
            return emptyList()
        }
        
        val devices = bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
        Log.d(TAG, "已配对的设备: ${devices.size}")
        devices.forEach { 
            Log.d(TAG, "设备: ${it.name}, ${it.address}")
        }
        return devices
    }
    
    fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasConnect = ActivityCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            
            val hasScan = ActivityCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
            
            Log.d(TAG, "权限状态: CONNECT=$hasConnect, SCAN=$hasScan")
            return hasConnect && hasScan
        }
        return true
    }
    
    @SuppressLint("MissingPermission")
    suspend fun connectToDevice(device: BluetoothDevice): Boolean {
        if (!hasBluetoothPermissions()) {
            _connectionError.value = "缺少蓝牙权限"
            return false
        }
        
        // 如果已连接到这个设备，先断开
        if (_connectedDevice.value?.address == device.address && 
            _connectionState.value == ConnectionState.CONNECTED) {
            disconnect()
        }
        
        _connectionState.value = ConnectionState.CONNECTING
        _connectionError.value = null
        
        return withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "尝试连接设备: ${device.name}, ${device.address}")
                
                // 尝试使用串口通信UUID
                val uuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") // Standard SerialPortService ID
                
                try {
                    bluetoothSocket = device.createRfcommSocketToServiceRecord(uuid)
                    Log.d(TAG, "创建Socket成功")
                } catch (e: IOException) {
                    Log.e(TAG, "创建Socket失败: ${e.message}")
                    _connectionError.value = "创建连接失败: ${e.message}"
                    _connectionState.value = ConnectionState.DISCONNECTED
                    return@withContext false
                }
                
                // 确保蓝牙发现过程停止，以免影响连接
                bluetoothAdapter?.cancelDiscovery()
                
                try {
                    Log.d(TAG, "开始连接...")
                    bluetoothSocket?.connect()
                    Log.d(TAG, "连接成功")
                } catch (e: IOException) {
                    Log.e(TAG, "连接失败: ${e.message}")
                    try {
                        bluetoothSocket?.close()
                    } catch (closeEx: IOException) {
                        Log.e(TAG, "关闭Socket失败: ${closeEx.message}")
                    }
                    _connectionError.value = "连接失败: ${e.message}"
                    _connectionState.value = ConnectionState.DISCONNECTED
                    return@withContext false
                }
                
                try {
                    outputStream = bluetoothSocket?.outputStream
                    inputStream = bluetoothSocket?.inputStream
                    
                    if (outputStream == null || inputStream == null) {
                        Log.e(TAG, "获取流失败")
                        _connectionError.value = "获取数据流失败"
                        disconnect()
                        return@withContext false
                    }
                    
                    _connectionState.value = ConnectionState.CONNECTED
                    _connectedDevice.value = device
                    Log.d(TAG, "连接完成，已连接到: ${device.name}")
                    return@withContext true
                } catch (e: IOException) {
                    Log.e(TAG, "设置数据流失败: ${e.message}")
                    _connectionError.value = "初始化数据流失败: ${e.message}"
                    disconnect()
                    return@withContext false
                }
            } catch (e: Exception) {
                Log.e(TAG, "连接过程中发生未预期错误: ${e.message}")
                _connectionError.value = "连接错误: ${e.message}"
                disconnect()
                return@withContext false
            }
        }
    }
    
    fun disconnect() {
        Log.d(TAG, "断开连接")
        try {
            outputStream?.close()
            inputStream?.close()
            bluetoothSocket?.close()
        } catch (e: IOException) {
            Log.e(TAG, "断开连接时出错: ${e.message}")
        } finally {
            outputStream = null
            inputStream = null
            bluetoothSocket = null
            _connectionState.value = ConnectionState.DISCONNECTED
            _connectedDevice.value = null
            _connectionError.value = null
        }
    }
    
    suspend fun sendATCommand(command: String): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED) {
            Log.e(TAG, "发送命令失败: 未连接")
            return false
        }
        
        return withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "发送命令: $command")
                outputStream?.write(command.toByteArray())
                outputStream?.flush()
                true
            } catch (e: IOException) {
                Log.e(TAG, "发送命令错误: ${e.message}")
                disconnect()
                false
            }
        }
    }
    
    suspend fun readResponse(): String? {
        if (_connectionState.value != ConnectionState.CONNECTED) return null
        
        return withContext(Dispatchers.IO) {
            try {
                val buffer = ByteArray(1024)
                val bytes = inputStream?.read(buffer) ?: -1
                if (bytes > 0) {
                    String(buffer, 0, bytes)
                } else {
                    null
                }
            } catch (e: IOException) {
                Log.e(TAG, "读取响应错误: ${e.message}")
                disconnect()
                null
            }
        }
    }
} 
