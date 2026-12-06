package ru.morseflash.light.core

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraManager
import android.util.Log

/**
 * Управление вспышкой (фактически — фонариком/torch) через Camera2.
 *
 * Attention: на большинстве устройств torch работает только когда камера не занята
 * приложением. Поэтому в режиме передатчика приёмник (CameraX) должен быть остановлен.
 */
@SuppressLint("MissingPermission") // FLASHLIGHT не формально требуется для CameraManager.setTorchMode, но декларируем
open class FlashlightController(context: Context) {

    private val appContext = context.applicationContext
    private val cameraManager =
        appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var cameraId: String? = null

    @Volatile
    private var opened = false

    @Volatile
    private var lastState = false

    /** Камера реально открыта и фонариком можно управлять. */
    val isOpen: Boolean get() = opened

    /** Возвращает id камеры с поддержкой вспышки или null. */
    val torchCameraId: String?
        get() = cameraId

    val isTorchOn: Boolean get() = lastState

    open fun open(): Boolean {
        if (opened) return true
        val id = pickTorchCameraId() ?: return false
        cameraId = id
        return try {
            // Открываем "пустую" камеру: для setTorchMode достаточно открытого устройства.
            cameraManager.openCamera(
                id,
                object : android.hardware.camera2.CameraDevice.StateCallback() {
                    override fun onOpened(camera: android.hardware.camera2.CameraDevice) {
                        opened = true
                        Log.d(TAG, "camera opened: $id")
                    }

                    override fun onDisconnected(camera: android.hardware.camera2.CameraDevice) {
                        opened = false
                    }

                    override fun onError(camera: android.hardware.camera2.CameraDevice, error: Int) {
                        opened = false
                        Log.w(TAG, "camera error: $error")
                    }
                },
                null // callback в main-Looper
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "openCamera failed", e)
            opened = false
            false
        }
    }

    /** Включить/выключить фонарик. Безопасно вызывать многократно. */
    fun setTorch(on: Boolean) {
        val id = cameraId ?: return
        try {
            cameraManager.setTorchMode(id, on)
            lastState = on
        } catch (e: Exception) {
            Log.w(TAG, "setTorchMode($on) failed", e)
        }
    }

    fun close() {
        if (!opened) return
        try {
            val id = cameraId ?: return
            cameraManager.setTorchMode(id, false)
        } catch (_: Exception) {
        }
        try {
            // Закрываем все камеры этого id (открытую держит CameraDevice.StateCallback)
            cameraManager.closeCamera(id)
        } catch (_: Exception) {
        }
        opened = false
        lastState = false
    }

    private fun pickTorchCameraId(): String? {
        return try {
            cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                    .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE)
                chars == true
            }
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        const val TAG = "FlashlightController"
    }
}
