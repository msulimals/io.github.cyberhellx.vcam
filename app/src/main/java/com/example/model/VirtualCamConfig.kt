package com.example.model

import android.os.SystemClock
import kotlin.math.cos
import kotlin.math.sin

enum class MediaSourceType(val label: String) {
    VIDEO("Video File"),
    IMAGE("Static Image"),
    STREAM("Live Stream"),
    TEST_PATTERN("Test Pattern")
}

enum class RotationMode(val degrees: Int, val label: String) {
    AUTO(-1, "Auto"),
    DEG_0(0, "0°"),
    DEG_90(90, "90°"),
    DEG_180(180, "180°"),
    DEG_270(270, "270°")
}

enum class ScaleMode(val label: String) {
    CENTER_CROP("Center Crop"),
    FIT_CENTER("Fit"),
    STRETCH("Stretch")
}

enum class ColorTintMode(val label: String, val r: Float, val g: Float, val b: Float) {
    NONE("Off", 0f, 0f, 0f),
    RED("Red", 1.0f, 0.12f, 0.12f),
    GREEN("Green", 0.12f, 1.0f, 0.20f),
    BLUE("Blue", 0.15f, 0.35f, 1.0f),
    YELLOW("Yellow", 1.0f, 0.92f, 0.15f),
    WHITE("White", 1.0f, 1.0f, 1.0f)
}

data class LivenessSample(
    val offsetX: Float,
    val offsetY: Float,
    val tiltDeg: Float,
    val zoom: Float
)

object LivenessMotion {
    fun sample(enabled: Boolean, speed: Float, timeMs: Long = SystemClock.uptimeMillis()): LivenessSample {
        if (!enabled) {
            return LivenessSample(offsetX = 0f, offsetY = 0f, tiltDeg = 0f, zoom = 1f)
        }
        val clampedSpeed = speed.coerceIn(0.3f, 3.0f)
        val t = (timeMs / 1000.0) * clampedSpeed
        val dx = (0.0085 * sin(2.1 * t) + 0.0055 * sin(5.3 * t + 1.1) + 0.0030 * cos(11.7 * t)).toFloat()
        val dy = (0.0095 * cos(1.7 * t + 0.4) + 0.0050 * sin(4.6 * t + 2.3) + 0.0030 * sin(9.8 * t)).toFloat()
        val tilt = (0.55 * sin(1.5 * t + 0.7) + 0.30 * cos(4.1 * t)).toFloat()
        return LivenessSample(offsetX = dx, offsetY = dy, tiltDeg = tilt, zoom = 1.06f)
    }
}

/**
 * Virtual camera configuration synchronized across processes via both
 * LibXposed RemotePreferences and VirtualCamProvider / LocalMediaBridgeServer IPC.
 */
data class VirtualCamConfig(
    val enabled: Boolean = true,
    val sourceType: MediaSourceType = MediaSourceType.TEST_PATTERN,
    val mediaPath: String = "",
    val mediaDisplayName: String = "Built-in SMPTE Studio Pattern",
    val mediaWidth: Int = 1280,
    val mediaHeight: Int = 720,
    val mediaRotationMeta: Int = 0,
    val streamUrl: String = "",

    // Multi-Slot Video System (V1 / V2 / V3)
    val activeVideoSlot: Int = 1,
    val videoSlot1Path: String = "",
    val videoSlot1Name: String = "V1",
    val videoSlot2Path: String = "",
    val videoSlot2Name: String = "V2",
    val videoSlot3Path: String = "",
    val videoSlot3Name: String = "V3",

    // Geometry & Aspect Controls
    val rotationMode: RotationMode = RotationMode.AUTO,
    val mirrorHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val scaleMode: ScaleMode = ScaleMode.FIT_CENTER,
    val scaleX: Float = 1.0f,
    val scaleY: Float = 1.0f,
    val targetFps: Int = 30,
    val audioEnabled: Boolean = false,
    val autoRotateMetadata: Boolean = true,
    val livenessEnabled: Boolean = false,
    val livenessSpeed: Float = 1.0f,
    val panOffsetX: Float = 0f,
    val panOffsetY: Float = 0f,
    val zoomLevel: Float = 1.0f,

    // Advanced Color Reflection (RGB Flash) & Stealth Sensor Noise
    val colorTintMode: ColorTintMode = ColorTintMode.NONE,
    val colorTintIntensity: Float = 0.35f,
    val sensorNoiseEnabled: Boolean = true,
    val sensorNoiseIntensity: Float = 0.022f,

    // Hook Pipelines
    val hookCamera2SessionConfig: Boolean = true,
    val hookImageReaderYuv: Boolean = true,
    val hookCamera1Legacy: Boolean = true,
    val hookMediaCodecInput: Boolean = true,
    val spoofCharacteristics: Boolean = true,
    val configVersion: Long = 1L
) {
    fun effectiveRotationDegrees(): Int {
        return when (rotationMode) {
            RotationMode.AUTO -> 0
            else -> rotationMode.degrees
        }
    }

    fun pathForSlot(slot: Int): String = when (slot) {
        1 -> videoSlot1Path
        2 -> videoSlot2Path
        3 -> videoSlot3Path
        else -> mediaPath
    }

    fun nameForSlot(slot: Int): String = when (slot) {
        1 -> videoSlot1Name
        2 -> videoSlot2Name
        3 -> videoSlot3Name
        else -> mediaDisplayName
    }
}
