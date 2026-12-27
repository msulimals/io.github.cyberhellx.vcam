package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ipc.VirtualCamContract
import com.example.model.ColorTintMode
import com.example.model.MediaSourceType
import com.example.model.RotationMode
import com.example.model.ScaleMode
import com.example.model.VirtualCamConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.vcamDataStore: DataStore<Preferences> by preferencesDataStore(name = "cam_hal_datastore")

class VirtualCamPreferences(private val context: Context) {

    private object Keys {
        val ENABLED = booleanPreferencesKey("enabled")
        val SOURCE_TYPE = stringPreferencesKey("source_type")
        val MEDIA_PATH = stringPreferencesKey("media_path")
        val MEDIA_DISPLAY_NAME = stringPreferencesKey("media_display_name")
        val MEDIA_WIDTH = intPreferencesKey("media_width")
        val MEDIA_HEIGHT = intPreferencesKey("media_height")
        val MEDIA_ROTATION_META = intPreferencesKey("media_rotation_meta")
        val STREAM_URL = stringPreferencesKey("stream_url")

        // Multi-Slot Video System (V1 / V2 / V3)
        val ACTIVE_VIDEO_SLOT = intPreferencesKey("active_video_slot")
        val VIDEO_SLOT1_PATH = stringPreferencesKey("video_slot1_path")
        val VIDEO_SLOT1_NAME = stringPreferencesKey("video_slot1_name")
        val VIDEO_SLOT2_PATH = stringPreferencesKey("video_slot2_path")
        val VIDEO_SLOT2_NAME = stringPreferencesKey("video_slot2_name")
        val VIDEO_SLOT3_PATH = stringPreferencesKey("video_slot3_path")
        val VIDEO_SLOT3_NAME = stringPreferencesKey("video_slot3_name")

        // Geometry & Aspect Controls
        val ROTATION_MODE = stringPreferencesKey("rotation_mode")
        val MIRROR_HORIZONTAL = booleanPreferencesKey("mirror_horizontal")
        val FLIP_VERTICAL = booleanPreferencesKey("flip_vertical")
        val SCALE_MODE = stringPreferencesKey("scale_mode")
        val SCALE_X = floatPreferencesKey("scale_x")
        val SCALE_Y = floatPreferencesKey("scale_y")
        val TARGET_FPS = intPreferencesKey("target_fps")
        val AUDIO_ENABLED = booleanPreferencesKey("audio_enabled")
        val AUTO_ROTATE_META = booleanPreferencesKey("auto_rotate_meta")
        val LIVENESS_ENABLED = booleanPreferencesKey("liveness_enabled")
        val LIVENESS_SPEED = floatPreferencesKey("liveness_speed")
        val PAN_OFFSET_X = floatPreferencesKey("pan_offset_x")
        val PAN_OFFSET_Y = floatPreferencesKey("pan_offset_y")
        val ZOOM_LEVEL = floatPreferencesKey("zoom_level")

        // Color Reflection & Stealth Sensor Noise
        val COLOR_TINT_MODE = stringPreferencesKey("color_tint_mode")
        val COLOR_TINT_INTENSITY = floatPreferencesKey("color_tint_intensity")
        val SENSOR_NOISE_ENABLED = booleanPreferencesKey("sensor_noise_enabled")
        val SENSOR_NOISE_INTENSITY = floatPreferencesKey("sensor_noise_intensity")

        // Hook Pipelines
        val HOOK_CAMERA2_SESSION = booleanPreferencesKey("hook_camera2_session")
        val HOOK_IMAGE_READER = booleanPreferencesKey("hook_image_reader")
        val HOOK_CAMERA1 = booleanPreferencesKey("hook_camera1")
        val HOOK_MEDIACODEC = booleanPreferencesKey("hook_mediacodec")
        val SPOOF_CHARACTERISTICS = booleanPreferencesKey("spoof_characteristics")
        val CONFIG_VERSION = longPreferencesKey("config_version")
    }

    private fun readFromPreferences(prefs: Preferences): VirtualCamConfig {
        return VirtualCamConfig(
            enabled = prefs[Keys.ENABLED] ?: true,
            sourceType = prefs[Keys.SOURCE_TYPE]?.let { runCatching { MediaSourceType.valueOf(it) }.getOrNull() }
                ?: MediaSourceType.TEST_PATTERN,
            mediaPath = prefs[Keys.MEDIA_PATH] ?: "",
            mediaDisplayName = prefs[Keys.MEDIA_DISPLAY_NAME] ?: "Built-in SMPTE Studio Pattern",
            mediaWidth = prefs[Keys.MEDIA_WIDTH] ?: 1280,
            mediaHeight = prefs[Keys.MEDIA_HEIGHT] ?: 720,
            mediaRotationMeta = prefs[Keys.MEDIA_ROTATION_META] ?: 0,
            streamUrl = prefs[Keys.STREAM_URL] ?: "",
            activeVideoSlot = prefs[Keys.ACTIVE_VIDEO_SLOT] ?: 1,
            videoSlot1Path = prefs[Keys.VIDEO_SLOT1_PATH] ?: "",
            videoSlot1Name = prefs[Keys.VIDEO_SLOT1_NAME] ?: "V1",
            videoSlot2Path = prefs[Keys.VIDEO_SLOT2_PATH] ?: "",
            videoSlot2Name = prefs[Keys.VIDEO_SLOT2_NAME] ?: "V2",
            videoSlot3Path = prefs[Keys.VIDEO_SLOT3_PATH] ?: "",
            videoSlot3Name = prefs[Keys.VIDEO_SLOT3_NAME] ?: "V3",
            rotationMode = prefs[Keys.ROTATION_MODE]?.let { runCatching { RotationMode.valueOf(it) }.getOrNull() }
                ?: RotationMode.AUTO,
            mirrorHorizontal = prefs[Keys.MIRROR_HORIZONTAL] ?: false,
            flipVertical = prefs[Keys.FLIP_VERTICAL] ?: false,
            scaleMode = prefs[Keys.SCALE_MODE]?.let { runCatching { ScaleMode.valueOf(it) }.getOrNull() }
                ?: ScaleMode.FIT_CENTER,
            scaleX = prefs[Keys.SCALE_X] ?: 1.0f,
            scaleY = prefs[Keys.SCALE_Y] ?: 1.0f,
            targetFps = prefs[Keys.TARGET_FPS] ?: 30,
            audioEnabled = prefs[Keys.AUDIO_ENABLED] ?: false,
            autoRotateMetadata = prefs[Keys.AUTO_ROTATE_META] ?: true,
            livenessEnabled = prefs[Keys.LIVENESS_ENABLED] ?: false,
            livenessSpeed = prefs[Keys.LIVENESS_SPEED] ?: 1.0f,
            panOffsetX = prefs[Keys.PAN_OFFSET_X] ?: 0f,
            panOffsetY = prefs[Keys.PAN_OFFSET_Y] ?: 0f,
            zoomLevel = prefs[Keys.ZOOM_LEVEL] ?: 1.0f,
            colorTintMode = prefs[Keys.COLOR_TINT_MODE]?.let { runCatching { ColorTintMode.valueOf(it) }.getOrNull() }
                ?: ColorTintMode.NONE,
            colorTintIntensity = prefs[Keys.COLOR_TINT_INTENSITY] ?: 0.35f,
            sensorNoiseEnabled = prefs[Keys.SENSOR_NOISE_ENABLED] ?: true,
            sensorNoiseIntensity = prefs[Keys.SENSOR_NOISE_INTENSITY] ?: 0.022f,
            hookCamera2SessionConfig = prefs[Keys.HOOK_CAMERA2_SESSION] ?: true,
            hookImageReaderYuv = prefs[Keys.HOOK_IMAGE_READER] ?: true,
            hookCamera1Legacy = prefs[Keys.HOOK_CAMERA1] ?: true,
            hookMediaCodecInput = prefs[Keys.HOOK_MEDIACODEC] ?: true,
            spoofCharacteristics = prefs[Keys.SPOOF_CHARACTERISTICS] ?: true,
            configVersion = prefs[Keys.CONFIG_VERSION] ?: 1L
        )
    }

    val configFlow: Flow<VirtualCamConfig> = context.vcamDataStore.data.map { prefs ->
        readFromPreferences(prefs)
    }

    suspend fun getSnapshot(): VirtualCamConfig {
        val current = configFlow.first()
        VirtualCamRuntimeCache.update(current)
        writeWorldPrefs(context, current)
        return current
    }

    suspend fun update(transform: (VirtualCamConfig) -> VirtualCamConfig) {
        var latest = VirtualCamConfig()
        context.vcamDataStore.edit { prefs ->
            val current = readFromPreferences(prefs)
            val transformed = transform(current)
            val next = transformed.copy(configVersion = System.currentTimeMillis())
            latest = next
            prefs[Keys.ENABLED] = next.enabled
            prefs[Keys.SOURCE_TYPE] = next.sourceType.name
            prefs[Keys.MEDIA_PATH] = next.mediaPath
            prefs[Keys.MEDIA_DISPLAY_NAME] = next.mediaDisplayName
            prefs[Keys.MEDIA_WIDTH] = next.mediaWidth
            prefs[Keys.MEDIA_HEIGHT] = next.mediaHeight
            prefs[Keys.MEDIA_ROTATION_META] = next.mediaRotationMeta
            prefs[Keys.STREAM_URL] = next.streamUrl
            prefs[Keys.ACTIVE_VIDEO_SLOT] = next.activeVideoSlot
            prefs[Keys.VIDEO_SLOT1_PATH] = next.videoSlot1Path
            prefs[Keys.VIDEO_SLOT1_NAME] = next.videoSlot1Name
            prefs[Keys.VIDEO_SLOT2_PATH] = next.videoSlot2Path
            prefs[Keys.VIDEO_SLOT2_NAME] = next.videoSlot2Name
            prefs[Keys.VIDEO_SLOT3_PATH] = next.videoSlot3Path
            prefs[Keys.VIDEO_SLOT3_NAME] = next.videoSlot3Name
            prefs[Keys.ROTATION_MODE] = next.rotationMode.name
            prefs[Keys.MIRROR_HORIZONTAL] = next.mirrorHorizontal
            prefs[Keys.FLIP_VERTICAL] = next.flipVertical
            prefs[Keys.SCALE_MODE] = next.scaleMode.name
            prefs[Keys.SCALE_X] = next.scaleX
            prefs[Keys.SCALE_Y] = next.scaleY
            prefs[Keys.TARGET_FPS] = next.targetFps
            prefs[Keys.AUDIO_ENABLED] = next.audioEnabled
            prefs[Keys.AUTO_ROTATE_META] = next.autoRotateMetadata
            prefs[Keys.LIVENESS_ENABLED] = next.livenessEnabled
            prefs[Keys.LIVENESS_SPEED] = next.livenessSpeed
            prefs[Keys.PAN_OFFSET_X] = next.panOffsetX
            prefs[Keys.PAN_OFFSET_Y] = next.panOffsetY
            prefs[Keys.ZOOM_LEVEL] = next.zoomLevel
            prefs[Keys.COLOR_TINT_MODE] = next.colorTintMode.name
            prefs[Keys.COLOR_TINT_INTENSITY] = next.colorTintIntensity
            prefs[Keys.SENSOR_NOISE_ENABLED] = next.sensorNoiseEnabled
            prefs[Keys.SENSOR_NOISE_INTENSITY] = next.sensorNoiseIntensity
            prefs[Keys.HOOK_CAMERA2_SESSION] = next.hookCamera2SessionConfig
            prefs[Keys.HOOK_IMAGE_READER] = next.hookImageReaderYuv
            prefs[Keys.HOOK_CAMERA1] = next.hookCamera1Legacy
            prefs[Keys.HOOK_MEDIACODEC] = next.hookMediaCodecInput
            prefs[Keys.SPOOF_CHARACTERISTICS] = next.spoofCharacteristics
            prefs[Keys.CONFIG_VERSION] = next.configVersion
        }
        VirtualCamRuntimeCache.update(latest)
        writeWorldPrefs(context, latest)
        runCatching {
            context.contentResolver.notifyChange(Uri.withAppendedPath(VirtualCamContract.BASE_URI, "config"), null)
        }
    }

    companion object {
        fun getWorldPrefs(context: Context): SharedPreferences {
            return context.getSharedPreferences(VirtualCamContract.XPREFS_NAME, Context.MODE_PRIVATE)
        }

        fun writeWorldPrefs(context: Context, cfg: VirtualCamConfig) {
            runCatching {
                getWorldPrefs(context).edit()
                    .putBoolean(VirtualCamContract.KEY_ENABLED, cfg.enabled)
                    .putString(VirtualCamContract.KEY_SOURCE_TYPE, cfg.sourceType.name)
                    .putString(VirtualCamContract.KEY_MEDIA_PATH, cfg.mediaPath)
                    .putString(VirtualCamContract.KEY_MEDIA_DISPLAY_NAME, cfg.mediaDisplayName)
                    .putInt(VirtualCamContract.KEY_MEDIA_WIDTH, cfg.mediaWidth)
                    .putInt(VirtualCamContract.KEY_MEDIA_HEIGHT, cfg.mediaHeight)
                    .putInt(VirtualCamContract.KEY_MEDIA_ROTATION_META, cfg.mediaRotationMeta)
                    .putString(VirtualCamContract.KEY_STREAM_URL, cfg.streamUrl)
                    .putInt(VirtualCamContract.KEY_ACTIVE_VIDEO_SLOT, cfg.activeVideoSlot)
                    .putString(VirtualCamContract.KEY_VIDEO_SLOT1_PATH, cfg.videoSlot1Path)
                    .putString(VirtualCamContract.KEY_VIDEO_SLOT1_NAME, cfg.videoSlot1Name)
                    .putString(VirtualCamContract.KEY_VIDEO_SLOT2_PATH, cfg.videoSlot2Path)
                    .putString(VirtualCamContract.KEY_VIDEO_SLOT2_NAME, cfg.videoSlot2Name)
                    .putString(VirtualCamContract.KEY_VIDEO_SLOT3_PATH, cfg.videoSlot3Path)
                    .putString(VirtualCamContract.KEY_VIDEO_SLOT3_NAME, cfg.videoSlot3Name)
                    .putString(VirtualCamContract.KEY_ROTATION_MODE, cfg.rotationMode.name)
                    .putInt(VirtualCamContract.KEY_ROTATION_DEGREES, cfg.effectiveRotationDegrees())
                    .putBoolean(VirtualCamContract.KEY_MIRROR_HORIZONTAL, cfg.mirrorHorizontal)
                    .putBoolean(VirtualCamContract.KEY_FLIP_VERTICAL, cfg.flipVertical)
                    .putString(VirtualCamContract.KEY_SCALE_MODE, cfg.scaleMode.name)
                    .putFloat(VirtualCamContract.KEY_SCALE_X, cfg.scaleX)
                    .putFloat(VirtualCamContract.KEY_SCALE_Y, cfg.scaleY)
                    .putInt(VirtualCamContract.KEY_TARGET_FPS, cfg.targetFps)
                    .putBoolean(VirtualCamContract.KEY_AUDIO_ENABLED, cfg.audioEnabled)
                    .putBoolean(VirtualCamContract.KEY_AUTO_ROTATE_META, cfg.autoRotateMetadata)
                    .putBoolean(VirtualCamContract.KEY_LIVENESS_ENABLED, cfg.livenessEnabled)
                    .putFloat(VirtualCamContract.KEY_LIVENESS_SPEED, cfg.livenessSpeed)
                    .putFloat(VirtualCamContract.KEY_PAN_OFFSET_X, cfg.panOffsetX)
                    .putFloat(VirtualCamContract.KEY_PAN_OFFSET_Y, cfg.panOffsetY)
                    .putFloat(VirtualCamContract.KEY_ZOOM_LEVEL, cfg.zoomLevel)
                    .putString(VirtualCamContract.KEY_COLOR_TINT_MODE, cfg.colorTintMode.name)
                    .putFloat(VirtualCamContract.KEY_COLOR_TINT_INTENSITY, cfg.colorTintIntensity)
                    .putBoolean(VirtualCamContract.KEY_SENSOR_NOISE_ENABLED, cfg.sensorNoiseEnabled)
                    .putFloat(VirtualCamContract.KEY_SENSOR_NOISE_INTENSITY, cfg.sensorNoiseIntensity)
                    .putBoolean(VirtualCamContract.KEY_HOOK_CAMERA2_SESSION, cfg.hookCamera2SessionConfig)
                    .putBoolean(VirtualCamContract.KEY_HOOK_IMAGE_READER, cfg.hookImageReaderYuv)
                    .putBoolean(VirtualCamContract.KEY_HOOK_CAMERA1, cfg.hookCamera1Legacy)
                    .putBoolean(VirtualCamContract.KEY_HOOK_MEDIACODEC, cfg.hookMediaCodecInput)
                    .putBoolean(VirtualCamContract.KEY_SPOOF_CHARACTERISTICS, cfg.spoofCharacteristics)
                    .putLong(VirtualCamContract.KEY_CONFIG_VERSION, cfg.configVersion)
                    .commit()
            }
        }

        fun readFromWorldPrefsSync(context: Context): VirtualCamConfig? {
            return runCatching {
                val sp = getWorldPrefs(context)
                if (!sp.contains(VirtualCamContract.KEY_CONFIG_VERSION)) return null
                VirtualCamConfig(
                    enabled = sp.getBoolean(VirtualCamContract.KEY_ENABLED, true),
                    sourceType = sp.getString(VirtualCamContract.KEY_SOURCE_TYPE, null)
                        ?.let { runCatching { MediaSourceType.valueOf(it) }.getOrNull() }
                        ?: MediaSourceType.TEST_PATTERN,
                    mediaPath = sp.getString(VirtualCamContract.KEY_MEDIA_PATH, "") ?: "",
                    mediaDisplayName = sp.getString(VirtualCamContract.KEY_MEDIA_DISPLAY_NAME, "Built-in SMPTE Studio Pattern")
                        ?: "Built-in SMPTE Studio Pattern",
                    mediaWidth = sp.getInt(VirtualCamContract.KEY_MEDIA_WIDTH, 1280),
                    mediaHeight = sp.getInt(VirtualCamContract.KEY_MEDIA_HEIGHT, 720),
                    mediaRotationMeta = sp.getInt(VirtualCamContract.KEY_MEDIA_ROTATION_META, 0),
                    streamUrl = sp.getString(VirtualCamContract.KEY_STREAM_URL, "") ?: "",
                    activeVideoSlot = sp.getInt(VirtualCamContract.KEY_ACTIVE_VIDEO_SLOT, 1),
                    videoSlot1Path = sp.getString(VirtualCamContract.KEY_VIDEO_SLOT1_PATH, "") ?: "",
                    videoSlot1Name = sp.getString(VirtualCamContract.KEY_VIDEO_SLOT1_NAME, "V1") ?: "V1",
                    videoSlot2Path = sp.getString(VirtualCamContract.KEY_VIDEO_SLOT2_PATH, "") ?: "",
                    videoSlot2Name = sp.getString(VirtualCamContract.KEY_VIDEO_SLOT2_NAME, "V2") ?: "V2",
                    videoSlot3Path = sp.getString(VirtualCamContract.KEY_VIDEO_SLOT3_PATH, "") ?: "",
                    videoSlot3Name = sp.getString(VirtualCamContract.KEY_VIDEO_SLOT3_NAME, "V3") ?: "V3",
                    rotationMode = sp.getString(VirtualCamContract.KEY_ROTATION_MODE, null)
                        ?.let { runCatching { RotationMode.valueOf(it) }.getOrNull() }
                        ?: RotationMode.AUTO,
                    mirrorHorizontal = sp.getBoolean(VirtualCamContract.KEY_MIRROR_HORIZONTAL, false),
                    flipVertical = sp.getBoolean(VirtualCamContract.KEY_FLIP_VERTICAL, false),
                    scaleMode = sp.getString(VirtualCamContract.KEY_SCALE_MODE, null)
                        ?.let { runCatching { ScaleMode.valueOf(it) }.getOrNull() }
                        ?: ScaleMode.FIT_CENTER,
                    scaleX = sp.getFloat(VirtualCamContract.KEY_SCALE_X, 1.0f),
                    scaleY = sp.getFloat(VirtualCamContract.KEY_SCALE_Y, 1.0f),
                    targetFps = sp.getInt(VirtualCamContract.KEY_TARGET_FPS, 30),
                    audioEnabled = sp.getBoolean(VirtualCamContract.KEY_AUDIO_ENABLED, false),
                    autoRotateMetadata = sp.getBoolean(VirtualCamContract.KEY_AUTO_ROTATE_META, true),
                    livenessEnabled = sp.getBoolean(VirtualCamContract.KEY_LIVENESS_ENABLED, false),
                    livenessSpeed = sp.getFloat(VirtualCamContract.KEY_LIVENESS_SPEED, 1.0f),
                    panOffsetX = sp.getFloat(VirtualCamContract.KEY_PAN_OFFSET_X, 0f),
                    panOffsetY = sp.getFloat(VirtualCamContract.KEY_PAN_OFFSET_Y, 0f),
                    zoomLevel = sp.getFloat(VirtualCamContract.KEY_ZOOM_LEVEL, 1.0f),
                    colorTintMode = sp.getString(VirtualCamContract.KEY_COLOR_TINT_MODE, null)
                        ?.let { runCatching { ColorTintMode.valueOf(it) }.getOrNull() }
                        ?: ColorTintMode.NONE,
                    colorTintIntensity = sp.getFloat(VirtualCamContract.KEY_COLOR_TINT_INTENSITY, 0.35f),
                    sensorNoiseEnabled = sp.getBoolean(VirtualCamContract.KEY_SENSOR_NOISE_ENABLED, true),
                    sensorNoiseIntensity = sp.getFloat(VirtualCamContract.KEY_SENSOR_NOISE_INTENSITY, 0.022f),
                    hookCamera2SessionConfig = sp.getBoolean(VirtualCamContract.KEY_HOOK_CAMERA2_SESSION, true),
                    hookImageReaderYuv = sp.getBoolean(VirtualCamContract.KEY_HOOK_IMAGE_READER, true),
                    hookCamera1Legacy = sp.getBoolean(VirtualCamContract.KEY_HOOK_CAMERA1, true),
                    hookMediaCodecInput = sp.getBoolean(VirtualCamContract.KEY_HOOK_MEDIACODEC, true),
                    spoofCharacteristics = sp.getBoolean(VirtualCamContract.KEY_SPOOF_CHARACTERISTICS, true),
                    configVersion = sp.getLong(VirtualCamContract.KEY_CONFIG_VERSION, 1L)
                )
            }.getOrNull()
        }
    }
}

object VirtualCamRuntimeCache {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _config = MutableStateFlow(VirtualCamConfig())
    val config: StateFlow<VirtualCamConfig> = _config.asStateFlow()

    @Volatile
    var latest: VirtualCamConfig = VirtualCamConfig()
        private set

    fun update(newConfig: VirtualCamConfig) {
        latest = newConfig
        _config.value = newConfig
    }

    fun initializeAsync(context: Context) {
        scope.launch {
            VirtualCamPreferences(context.applicationContext).getSnapshot()
        }
    }
}
