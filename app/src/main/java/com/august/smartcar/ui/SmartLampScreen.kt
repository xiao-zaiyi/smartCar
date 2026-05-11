package com.august.smartcar.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.app.ActivityCompat
import com.august.smartcar.bluetooth.BluetoothManager
import kotlinx.coroutines.launch

@SuppressLint("MissingPermission")
@Composable
fun SmartLampScreen(
    bluetoothManager: BluetoothManager
) {
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    
    var lampPower by remember { mutableStateOf(false) }
    var brightnessLevel by remember { mutableIntStateOf(2) } // 1-4
    var selectedMode by remember { mutableStateOf("手动") } // 手动 or 自动
    var timerMinutes by remember { mutableIntStateOf(15) } // 1-60
    
    var showDevicesList by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var pairedDevices by remember { mutableStateOf<List<BluetoothDevice>>(emptyList()) }
    
    val connectionState by bluetoothManager.connectionState.collectAsState()
    val connectedDevice by bluetoothManager.connectedDevice.collectAsState()
    val connectionError by bluetoothManager.connectionError.collectAsState()
    
    LaunchedEffect(connectionError) {
        connectionError?.let { error ->
            if (error.isNotEmpty()) {
                Toast.makeText(context, "连接错误: $error", Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ActivityCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                pairedDevices = bluetoothManager.getPairedDevices()
            } else {
                Toast.makeText(context, "请授予蓝牙权限以使用此功能", Toast.LENGTH_LONG).show()
            }
        } else {
            pairedDevices = bluetoothManager.getPairedDevices()
        }
    }
    
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            // Title
            Text(
                text = "智能台灯",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.primary
            )
            
            // Bluetooth section
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "蓝牙设备",
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    
                    Button(
                        onClick = { showDevicesList = !showDevicesList },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Text(
                            text = when(connectionState) {
                                BluetoothManager.ConnectionState.CONNECTED -> "已连接"
                                BluetoothManager.ConnectionState.CONNECTING -> "连接中..."
                                BluetoothManager.ConnectionState.DISCONNECTED -> "连接"
                            },
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                
                if (connectionState == BluetoothManager.ConnectionState.CONNECTED && connectedDevice != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "当前设备: ${connectedDevice?.name ?: "未知设备"}",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        
                        TextButton(
                            onClick = {
                                coroutineScope.launch {
                                    bluetoothManager.disconnect()
                                }
                            }
                        ) {
                            Text(
                                text = "断开",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
                
                AnimatedVisibility(
                    visible = showDevicesList,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        items(pairedDevices) { device ->
                            DeviceItem(
                                device = device,
                                isConnected = device.address == connectedDevice?.address,
                                onDeviceClick = {
                                    coroutineScope.launch {
                                        if (bluetoothManager.connectToDevice(device)) {
                                            showDevicesList = false
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
            
            // Mode selection
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = "模式选择",
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ModeButton(
                            text = "手动",
                            isSelected = selectedMode == "手动",
                            onClick = {
                                selectedMode = "手动"
                                coroutineScope.launch {
                                    bluetoothManager.sendATCommand("A")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        
                        ModeButton(
                            text = "自动",
                            isSelected = selectedMode == "自动",
                            onClick = {
                                selectedMode = "自动"
                                coroutineScope.launch {
                                    bluetoothManager.sendATCommand("B")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            
            // Timer settings
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "久坐时间",
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    
                    Button(
                        onClick = { showTimerDialog = true },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
                    ) {
                        Text(
                            text = "$timerMinutes 分钟",
                            color = MaterialTheme.colorScheme.onSecondary
                        )
                    }
                }
            }
            
            // Brightness control
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = "亮度调节",
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BrightnessButton(
                            text = "一档",
                            isSelected = brightnessLevel == 1,
                            onClick = {
                                brightnessLevel = 1
                                coroutineScope.launch {
                                    bluetoothManager.sendATCommand("o")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        
                        BrightnessButton(
                            text = "二档",
                            isSelected = brightnessLevel == 2,
                            onClick = {
                                brightnessLevel = 2
                                coroutineScope.launch {
                                    bluetoothManager.sendATCommand("t")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        
                        BrightnessButton(
                            text = "三档",
                            isSelected = brightnessLevel == 3,
                            onClick = {
                                brightnessLevel = 3
                                coroutineScope.launch {
                                    bluetoothManager.sendATCommand("h")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        
                        BrightnessButton(
                            text = "四档",
                            isSelected = brightnessLevel == 4,
                            onClick = {
                                brightnessLevel = 4
                                coroutineScope.launch {
                                    bluetoothManager.sendATCommand("f")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            
            Spacer(modifier = Modifier.weight(1f))
            
            // Power controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Button(
                    onClick = {
                        lampPower = true
                        coroutineScope.launch {
                            bluetoothManager.sendATCommand("n")
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    ),
                    contentPadding = PaddingValues(vertical = 16.dp)
                ) {
                    Text("开", fontSize = 18.sp)
                }
                
                Button(
                    onClick = {
                        lampPower = false
                        coroutineScope.launch {
                            bluetoothManager.sendATCommand("g")
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    contentPadding = PaddingValues(vertical = 16.dp)
                ) {
                    Text("关", fontSize = 18.sp)
                }
            }
        }
    }
    
    // Timer Dialog
    if (showTimerDialog) {
        Dialog(onDismissRequest = { showTimerDialog = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxWidth()
                ) {
                    Text(
                        text = "设置提醒时间",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                    
                    Slider(
                        value = timerMinutes.toFloat(),
                        onValueChange = { timerMinutes = it.toInt() },
                        valueRange = 1f..60f,
                        steps = 59,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                    
                    Text(
                        text = "$timerMinutes 分钟",
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp)
                    )
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = { showTimerDialog = false }
                        ) {
                            Text("取消")
                        }
                        
                        Button(
                            onClick = {
                                showTimerDialog = false
                                coroutineScope.launch {
                                    // 发送久坐时间(1-60)，直接发送对应的数字字符
                                    bluetoothManager.sendATCommand("$timerMinutes")
                                }
                            }
                        ) {
                            Text("确定")
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun DeviceItem(
    device: BluetoothDevice,
    isConnected: Boolean,
    onDeviceClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable { onDeviceClick() },
        color = if (isConnected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = device.name ?: "未知设备",
                color = if (isConnected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
            )
            
            if (isConnected) {
                Text(
                    text = "已连接",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 14.sp
                )
            }
        }
    }
}

@Composable
fun ModeButton(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(8.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize()
        ) {
            Text(
                text = text,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
}

@Composable
fun BrightnessButton(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(8.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize()
        ) {
            Text(
                text = text,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
} 
