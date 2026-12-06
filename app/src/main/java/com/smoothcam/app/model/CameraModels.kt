package com.smoothcam.app.model

enum class CameraMode(val label: String) {
    CINEMATIC("CINEMATIC"), VIDEO("VIDEO"), FOTO("FOTO"), POTRET("POTRET"), NIGHT("NIGHT"), PRO("PRO")
}

enum class AspectRatioOption(val label: String) {
    R_3_5("3:5"), R_9_16("9:16"), FULL("FULL")
}

data class SmoothCamState(
    val mode: CameraMode = CameraMode.FOTO,
    val aspectRatio: AspectRatioOption = AspectRatioOption.R_9_16,
    val hdrPlusEnabled: Boolean = true,
    val liveSmoothEnabled: Boolean = true,
    val showSixDotMenu: Boolean = false
)
