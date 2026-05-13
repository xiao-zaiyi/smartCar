package com.august.smartcar

import com.august.smartcar.network.SmartCarClient

object SmartCarSession {
    val client: SmartCarClient by lazy { SmartCarClient() }
}
