package com.enderthor.kremote.extension

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.hammerhead.karooext.models.RideState
import timber.log.Timber

class KarooRideReceiver(private val onRideStateChanged: (Boolean) -> Unit) : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            ACTION_RIDE_START -> {
                Timber.d("Ride started")
                onRideStateChanged(true)
            }
            ACTION_RIDE_STOP -> {
                Timber.d("Ride stopped")
                onRideStateChanged(false)
            }
        }
    }

    companion object {
        private const val ACTION_RIDE_START = "io.hammerhead.intent.action.RIDE_APP_OPENED"
        private const val ACTION_RIDE_STOP = "io.hammerhead.hx.intent.action.RIDE_STOP"

        fun getIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                addAction(ACTION_RIDE_START)
                addAction(ACTION_RIDE_STOP)
            }
        }
    }
}

/**
 * Nuevo valor de "en ruta" según el SDK, o null si no debe cambiar. Idle sólo cuenta al
 * TERMINAR una ruta: antes de grabar también es Idle y ahí manda RIDE_APP_OPENED.
 */
internal fun ridingUpdate(state: RideState, wasActive: Boolean): Boolean? = when {
    state !is RideState.Idle -> true
    wasActive -> false
    else -> null
}
