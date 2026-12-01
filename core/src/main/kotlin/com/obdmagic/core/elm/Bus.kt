package com.obdmagic.core.elm

import kotlinx.serialization.Serializable

@Serializable
enum class Bus(val label: String) {
    HS_CAN("HS-CAN · 500 kbps · pins 6/14"),
    MS_CAN("MS-CAN · 125 kbps · pins 3/11"),
}
