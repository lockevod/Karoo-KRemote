package com.enderthor.kremote.extension

import com.dsi.ant.plugins.antplus.pcc.controls.defines.GenericCommandNumber
import com.enderthor.kremote.data.AntRemoteKey
import com.enderthor.kremote.data.KeyLookup
import com.enderthor.kremote.data.PressType
import com.enderthor.kremote.data.RemoteDevice
import com.enderthor.kremote.data.getLabelString
import com.enderthor.kremote.data.KarooKey
import com.enderthor.kremote.hal.BuzzerClient
import com.enderthor.kremote.hal.BuzzerClient.Companion.toBuzzerTones
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.TurnScreenOn
import io.hammerhead.karooext.models.ZoomPage
import android.content.Context
import android.content.Intent
import com.enderthor.kremote.data.KDOUBLE_PACKAGE
import com.enderthor.kremote.utils.DebugLogger
import timber.log.Timber
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel

class KarooAction(
    private val karooSystem: KarooSystemService,
    private val context: Context,
    private val isServiceConnected: () -> Boolean,
    private val isRiding: () -> Boolean,
    private val onlyWhileRiding: () -> Boolean,
    private val isForcedScreenOn: () -> Boolean,
    private val activeDevice: () -> RemoteDevice?,
    private val keyLookup: () -> KeyLookup = { KeyLookup.EMPTY },
    private val bypassMute: () -> Boolean = { false },
    private val buzzerClient: BuzzerClient? = null
) {
    // Scope propio para acciones de larga duración (zoom rápido), cancelable correctamente
    private val actionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun cleanup() {
        actionScope.cancel()
    }

    /**
     * Reproduce un beep por EXACTAMENTE un canal — nunca los dos a la vez (el zumbador es un
     * único piezo; disparar SDK + HAL solapa los patrones y suena a ruido):
     *  - bypass HAL si el rider lo activó AND el bind está vivo AND beep() devolvió true,
     *  - SDK PlayBeepPattern (sujeto a mute) en cualquier otro caso.
     * Así el peor caso post-OTA es "suena como antes", nunca silencio.
     */
    private fun playBeep(pattern: PlayBeepPattern) {
        val client = buzzerClient
        val tryBypass = bypassMute() && client != null && client.isReady()
        if (tryBypass && client!!.beep(pattern.tones.toBuzzerTones())) {
            if (DebugLogger.isEnabled()) {
                Timber.d("🔔 [KRemote] Beep vía HAL (bypass mute), result=${client.lastResult}")
            }
            return
        }
        if (DebugLogger.isEnabled() && bypassMute()) {
            Timber.d("🔔 [KRemote] Beep vía SDK (fallback; bind=${client?.isReady()}, last=${client?.lastResult})")
        }
        karooSystem.dispatch(pattern)
    }


    fun handleAntCommand(
        commandNumber: GenericCommandNumber,
        pressType: PressType = PressType.SINGLE
    ) {
        val isConnected = isServiceConnected()
        val currentlyRiding = isRiding()
        val onlyDuringRide = onlyWhileRiding()
        val activeDeviceInfo = activeDevice()

        // DETAILED LOGGING OF NAVIGATION STATE
        if (DebugLogger.isEnabled()) {
            DebugLogger.logConnectionEvent(
                deviceNumber = activeDeviceInfo?.antDeviceId ?: 0,
                event = "COMMAND_RECEIVED",
                details = "Command: $commandNumber, PressType: ${pressType.name}, Connected: $isConnected, Riding: $currentlyRiding, OnlyWhileRiding: $onlyDuringRide",
                source = "KarooAction"
            )
            Timber.d("🔍 [KRemote] COMPLETE DIAGNOSTIC:")
            Timber.d("   ├── Service connected: $isConnected")
            Timber.d("   ├── In riding mode: $currentlyRiding")
            Timber.d("   ├── Only during ride: $onlyDuringRide")
            Timber.d("   ├── Active device: ${activeDeviceInfo?.name ?: "NONE"}")
            Timber.d("   └── Command: $commandNumber")
        }

        if (!isConnected) {
            if (DebugLogger.isEnabled()) {
                Timber.w("❌ [KRemote] BLOCKED: Karoo service not connected")
            }
            DebugLogger.logError("EXECUTION_BLOCKED", "Karoo service not connected - command blocked", source = "KarooAction")
            return
        }

        if (!currentlyRiding && onlyDuringRide) {
            if (DebugLogger.isEnabled()) {
                Timber.w("❌ [KRemote] BLOCKED: Not in ride and configured for 'only while riding'")
            }
            DebugLogger.logConnectionEvent(
                deviceNumber = activeDeviceInfo?.antDeviceId ?: 0,
                event = "EXECUTION_BLOCKED_NOT_RIDING",
                details = "Not in ride mode but configured for 'only while riding'",
                source = "KarooAction"
            )
            return
        }

        // LOGGING: Verificar que podemos proceder
        if (DebugLogger.isEnabled()) {
            DebugLogger.logConnectionEvent(
                deviceNumber = activeDeviceInfo?.antDeviceId ?: 0,
                event = "EXECUTION_ALLOWED",
                details = "All conditions met - proceeding with command processing",
                source = "KarooAction"
            )
        }

        try {
            val antRemoteKey = AntRemoteKey.byCommand[commandNumber]
            if (antRemoteKey == null) {
                if (DebugLogger.isEnabled()) {
                    Timber.w("❌ [KRemote] Unrecognized ANT+ command: $commandNumber")
                }
                DebugLogger.logError("MAPPING", "Unrecognized ANT+ command: $commandNumber", source = "KarooAction")
                return
            }

            if (DebugLogger.isEnabled()) {
                DebugLogger.logKeyEvent(
                    deviceNumber = activeDeviceInfo?.antDeviceId ?: 0,
                    command = antRemoteKey.name,
                    pressType = pressType.name,
                    processed = false,
                    source = "KarooAction"
                )
            }

            activeDeviceInfo?.let { device ->
                if (DebugLogger.isEnabled()) {
                    Timber.d("🔍 [KRemote] Looking for mapping: ${antRemoteKey.getLabelString(context)} (${if (pressType == PressType.DOUBLE) "DOUBLE" else "SINGLE"})")
                    DebugLogger.logConnectionEvent(
                        deviceNumber = device.antDeviceId ?: 0,
                        event = "COMMAND_MAPPING_SEARCH",
                        details = "Looking for mapping: ${antRemoteKey.name} (${pressType.name})",
                        source = "KarooAction"
                    )
                }

                // Hot-path: O(1) HashMap lookup via precomputed KeyLookup. Falls back to
                // the device.getKarooKey() linear scan only if the cache is empty (e.g. no
                // active device snapshot yet at startup).
                val karooKey = keyLookup().get(antRemoteKey.gCommand, pressType)
                    ?: device.getKarooKey(antRemoteKey.gCommand, pressType)
                if (karooKey != null) {
                    if (DebugLogger.isEnabled()) {
                        Timber.d("✅ [KRemote] EXECUTING: ${antRemoteKey.getLabelString(context)} → ${karooKey.getLabelString(context)}")
                        DebugLogger.logConnectionEvent(
                            deviceNumber = device.antDeviceId ?: 0,
                            event = "COMMAND_MAPPED_SUCCESS",
                            details = "Mapping found: ${antRemoteKey.name} → ${karooKey.name}",
                            source = "KarooAction"
                        )
                    }
                    executeKarooAction(karooKey)
                    if (DebugLogger.isEnabled()) {
                        DebugLogger.logKeyEvent(
                            deviceNumber = device.antDeviceId ?: 0,
                            command = antRemoteKey.name,
                            pressType = pressType.name,
                            processed = true,
                            source = "KarooAction"
                        )
                    }
                } else {
                    if (DebugLogger.isEnabled()) {
                        Timber.w("❌ [KRemote] NOT MAPPED: No action assigned for ${antRemoteKey.getLabelString(context)} (${if (pressType == PressType.DOUBLE) "DOUBLE" else "SINGLE"})")
                        DebugLogger.logConnectionEvent(
                            deviceNumber = device.antDeviceId ?: 0,
                            event = "COMMAND_NOT_MAPPED",
                            details = "No mapping found for: ${antRemoteKey.name} (${pressType.name}). Available mappings: ${device.learnedCommands.size}",
                            source = "KarooAction"
                        )
                        device.learnedCommands.forEach { cmd ->
                            Timber.d("   └── ${cmd.command.getLabelString(context)} (${cmd.pressType}) → ${cmd.karooKey?.getLabelString(context) ?: "UNASSIGNED"}")
                        }
                    }
                }
            } ?: run {
                if (DebugLogger.isEnabled()) {
                    Timber.w("❌ [KRemote] MISSING DEVICE: No active device configured")
                }
                DebugLogger.logError("MAPPING", "No active device configured for command mapping", source = "KarooAction")
            }
        } catch (e: Exception) {
            Timber.e(e, "💥 [KRemote] ERROR in handleAntCommand")
            DebugLogger.logError("MAPPING", "Error in handleAntCommand for command $commandNumber", e, "KarooAction")
        }
    }
    fun executeKarooAction(karooKey: KarooKey) {
        if (DebugLogger.isEnabled()) {
            Timber.d("executeKarooAction: $karooKey")
            DebugLogger.logConnectionEvent(
                deviceNumber = 0,
                event = "KAROO_ACTION_START",
                details = "Executing Karoo action: ${karooKey.name}",
                source = "KarooAction"
            )
        }

        if (!isServiceConnected()) {
            if (DebugLogger.isEnabled()) {
                Timber.w("Cannot execute action: Karoo service not connected")
            }
            DebugLogger.logError("KAROO_EXECUTION", "Cannot execute action - Karoo service not connected", source = "KarooAction")
            return
        }

        try {
            if(isForcedScreenOn()) {
                if (DebugLogger.isEnabled()) {
                    DebugLogger.logConnectionEvent(0, "SCREEN_ON_FORCED", "Turning screen on before action", "KarooAction")
                }
                karooSystem.dispatch(TurnScreenOn)
            }

            // Handle special fast zoom actions
            when (karooKey) {
                KarooKey.ZOOM_IN_FAST -> {
                    if (DebugLogger.isEnabled()) Timber.d("🔥 [KRemote] EXECUTING FAST ZOOM IN (3x)")
                    actionScope.launch {
                        repeat(3) { i ->
                            karooSystem.dispatch(ZoomPage(true))
                            if (i < 2) delay(150)
                        }
                    }
                }

                KarooKey.ZOOM_OUT_FAST -> {
                    if (DebugLogger.isEnabled()) Timber.d("🔥 [KRemote] EXECUTING FAST ZOOM OUT (3x)")
                    actionScope.launch {
                        repeat(3) { i ->
                            karooSystem.dispatch(ZoomPage(false))
                            if (i < 2) delay(150)
                        }
                    }
                }

                else -> {
                    if (DebugLogger.isEnabled()) {
                        DebugLogger.logConnectionEvent(
                            deviceNumber = 0,
                            event = "KAROO_ACTION_DISPATCHED",
                            details = "Action dispatched to ${if (karooKey.kdoubleAction != null) "KDouble (no confirmation)" else "Karoo system"}: ${karooKey.name}",
                            source = "KarooAction"
                        )
                    }
                    val action = karooKey.action
                    if (action is PlayBeepPattern) {
                        playBeep(action)
                    } else if (action != null) {
                        karooSystem.dispatch(action)
                    } else if (karooKey.kdoubleAction != null) {
                        // Without KDouble installed nobody receives it: nothing happens.
                        context.sendBroadcast(
                            Intent(karooKey.kdoubleAction).setPackage(KDOUBLE_PACKAGE).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                        )
                    }

                    if (DebugLogger.isEnabled()) {
                        DebugLogger.logConnectionEvent(
                            deviceNumber = 0,
                            event = "KAROO_ACTION_SUCCESS",
                            details = "Action executed successfully: ${karooKey.name}",
                            source = "KarooAction"
                        )
                    }
                }
            }

        } catch (e: Exception) {
            Timber.e(e, "Error executing Karoo action: $karooKey")
            DebugLogger.logError("KAROO_EXECUTION", "Error executing Karoo action: ${karooKey.name}", e, "KarooAction")
        }
    }
}