package com.august.smartcar

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.august.smartcar.network.SmartCarClient
import com.august.smartcar.ui.SmartCarApp
import com.august.smartcar.ui.theme.SmartCarTheme

class MainActivity : ComponentActivity() {
    private val smartCarClient = SmartCarClient()
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            SmartCarTheme {
                Surface(
                    modifier = Modifier.fillMaxSize()
                ) {
                    SmartCarApp(client = smartCarClient)
                }
            }
        }
    }

    override fun onDestroy() {
        smartCarClient.close()
        super.onDestroy()
    }
}
