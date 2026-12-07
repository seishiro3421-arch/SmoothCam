package com.smoothcam.app
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
object UltraWideHelper {
    fun getUltraWideSelector(provider: ProcessCameraProvider): CameraSelector? {
        for (info in provider.availableCameraInfos) {
            if (info.lensFacing != CameraSelector.LENS_FACING_BACK) continue
            val focal = Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            if (focal != null && focal.isNotEmpty()) {
                var minF = focal[0]
                for (f in focal) if (f < minF) minF = f
                if (minF < 3.0f) {
                    return info.cameraSelector
                }
            }
        }
        return null
    }
}
