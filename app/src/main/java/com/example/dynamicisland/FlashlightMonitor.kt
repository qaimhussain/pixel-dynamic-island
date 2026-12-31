package com.example.dynamicisland

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper

/**
 * Monitors flashlight state and brightness via [CameraManager.TorchCallback]
 * (no CAMERA permission needed on Android 13+). Syncs bidirectionally with Quick Settings.
 */
class FlashlightMonitor(context: Context) {

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var registered = false
    private val hasSeenInitialForCamera = mutableSetOf<String>()
    private var activeTorchCameraId: String? = null
    private var isTorchOn = false
    private var lastStrengthLevel = 1
    private var maxStrengthLevel = 1

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            val maxLevel = readMaxStrengthLevel(cameraId)
            val currentLevel = readCurrentStrengthLevel(cameraId, maxLevel, enabled)

            if (hasSeenInitialForCamera.add(cameraId)) {
                // Initial state snapshot on registration: sync silently without a toggle pop.
                if (enabled) {
                    activeTorchCameraId = cameraId
                    isTorchOn = true
                    maxStrengthLevel = maxLevel
                    lastStrengthLevel = currentLevel
                    IslandStateController.setFlashlightState(
                        isOn = true,
                        strengthLevel = currentLevel,
                        maxStrengthLevel = maxLevel,
                        onTurnOff = { turnOff(cameraId) },
                        onToggle = { toggle(cameraId) },
                        onSetStrength = { level -> setStrengthLevel(cameraId, level) },
                        popTransient = false,
                    )
                }
                return
            }

            if (enabled) {
                activeTorchCameraId = cameraId
                isTorchOn = true
                maxStrengthLevel = maxLevel
                lastStrengthLevel = currentLevel
            } else if (activeTorchCameraId == cameraId) {
                isTorchOn = false
                activeTorchCameraId = null
            } else {
                // Ignore unrelated cameras reporting torch off.
                return
            }

            // Avoid popping a transient toast over the already-expanded flashlight control.
            val shouldPop = IslandStateController.state != IslandState.EXPANDED ||
                IslandStateController.activeFeature != IslandFeature.FLASHLIGHT

            IslandStateController.setFlashlightState(
                isOn = enabled,
                strengthLevel = lastStrengthLevel,
                maxStrengthLevel = maxLevel,
                onTurnOff = { turnOff(cameraId) },
                onToggle = { toggle(cameraId) },
                onSetStrength = { level -> setStrengthLevel(cameraId, level) },
                popTransient = shouldPop,
            )
        }

        override fun onTorchStrengthLevelChanged(cameraId: String, newStrengthLevel: Int) {
            val maxLevel = readMaxStrengthLevel(cameraId)
            val clamped = newStrengthLevel.coerceIn(1, maxLevel)
            if (activeTorchCameraId == null || activeTorchCameraId == cameraId) {
                activeTorchCameraId = cameraId
                maxStrengthLevel = maxLevel
                lastStrengthLevel = clamped
                isTorchOn = true
                IslandStateController.updateFlashlightStrength(
                    strengthLevel = clamped,
                    maxStrengthLevel = maxLevel,
                    onTurnOff = { turnOff(cameraId) },
                    onToggle = { toggle(cameraId) },
                    onSetStrength = { level -> setStrengthLevel(cameraId, level) },
                )
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (activeTorchCameraId == cameraId) {
                isTorchOn = false
                activeTorchCameraId = null
                IslandStateController.clearFlashlight()
            }
        }
    }

    fun start() {
        if (registered) return
        hasSeenInitialForCamera.clear()
        runCatching {
            cameraManager.registerTorchCallback(torchCallback, mainHandler)
            registered = true
        }
    }

    fun stop() {
        if (registered) {
            runCatching { cameraManager.unregisterTorchCallback(torchCallback) }
            registered = false
        }
        hasSeenInitialForCamera.clear()
        isTorchOn = false
        activeTorchCameraId = null
        IslandStateController.clearFlashlight()
    }

    private fun toggle(cameraId: String) {
        if (isTorchOn && activeTorchCameraId == cameraId) {
            turnOff(cameraId)
        } else {
            setStrengthLevel(cameraId, lastStrengthLevel)
        }
    }

    private fun turnOff(cameraId: String) {
        runCatching { cameraManager.setTorchMode(cameraId, false) }
    }

    private fun setStrengthLevel(cameraId: String, level: Int) {
        val maxLevel = readMaxStrengthLevel(cameraId)
        val clamped = level.coerceIn(1, maxLevel)
        lastStrengthLevel = clamped
        runCatching {
            if (maxLevel > 1) {
                cameraManager.turnOnTorchWithStrengthLevel(cameraId, clamped)
            } else {
                cameraManager.setTorchMode(cameraId, true)
            }
        }
    }

    private fun readMaxStrengthLevel(cameraId: String): Int =
        runCatching {
            cameraManager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
        }.getOrDefault(1).coerceAtLeast(1)

    private fun readCurrentStrengthLevel(cameraId: String, maxLevel: Int, enabled: Boolean): Int {
        if (!enabled || maxLevel <= 1) return lastStrengthLevel.coerceIn(1, maxLevel)
        return runCatching {
            cameraManager.getTorchStrengthLevel(cameraId).coerceIn(1, maxLevel)
        }.getOrDefault(lastStrengthLevel.coerceIn(1, maxLevel))
    }
}
