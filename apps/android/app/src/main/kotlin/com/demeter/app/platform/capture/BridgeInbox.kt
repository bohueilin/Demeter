package com.demeter.app.platform.capture

import com.demeter.app.DemeterApp

/** Reads signed snapshots a paired Mac bridge delivers into the granted bridge folder. */
object BridgeInbox {

    const val SOURCE = "BRIDGE"

    data class Result(
        val windowsUpdated: Int = 0,
        val pairingWaiting: Boolean = false,
        val rejected: String? = null,
        val grantLost: Boolean = false,
    ) {
        fun describe(): String? = when {
            grantLost -> "Bridge folder access was lost"
            rejected != null -> "Bridge snapshot rejected"
            windowsUpdated > 0 -> "$windowsUpdated window${if (windowsUpdated == 1) "" else "s"} updated from your Mac"
            else -> null
        }
    }

    suspend fun scan(app: DemeterApp, settings: CaptureSettings): Result = Result()
}
