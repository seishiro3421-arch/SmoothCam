package com.smoothcam.app
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
object UltraWideHelper {
    fun getUltraWideSelector(provider: ProcessCameraProvider): CameraSelector? {
        for (info in provider.availableCameraInfos) {
            if (info.lensFacing != CameraSelector.LENS_FACING_BACK) continue
            val focal = info.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            if (focal != null && (focal.minOrNull() ?: 99f) < 3.0f) {
                return info.cameraSelector
            }
        }
        return null
    }
}
