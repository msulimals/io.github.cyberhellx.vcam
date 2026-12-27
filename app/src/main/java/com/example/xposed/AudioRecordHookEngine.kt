package com.example.xposed

import android.media.AudioRecord
import com.example.model.MediaSourceType
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hooks all android.media.AudioRecord.read(...) overloads to inject the active
 * virtual video's audio directly into WhatsApp, Telegram, and VoIP calls.
 */
object AudioRecordHookEngine {

    private val installed = AtomicBoolean(false)

    fun install(packageName: String) {
        if (!installed.compareAndSet(false, true)) return

        runCatching {
            LibXposedBridge.hookAllMethods(
                AudioRecord::class.java,
                "read",
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val readCount = param.result as? Int ?: return
                        if (readCount <= 0) return

                        val cfg = RemoteConfigClient.getConfig()
                        if (!cfg.enabled || !cfg.audioEnabled || cfg.sourceType != MediaSourceType.VIDEO) {
                            return
                        }

                        val ar = param.thisObject as? AudioRecord ?: return
                        val firstArg = param.args.getOrNull(0) ?: return

                        VirtualAudioEngine.ensureRunning(cfg)

                        when (firstArg) {
                            is ByteArray -> {
                                val offset = param.args.getOrNull(1) as? Int ?: 0
                                if (offset >= 0 && offset + readCount <= firstArg.size) {
                                    VirtualAudioEngine.readPcmBytes(
                                        firstArg, offset, readCount, ar.sampleRate, ar.channelCount
                                    )
                                }
                            }
                            is ShortArray -> {
                                val offset = param.args.getOrNull(1) as? Int ?: 0
                                if (offset >= 0 && offset + readCount <= firstArg.size) {
                                    VirtualAudioEngine.readPcmShorts(
                                        firstArg, offset, readCount, ar.sampleRate, ar.channelCount
                                    )
                                }
                            }
                            is ByteBuffer -> {
                                VirtualAudioEngine.readPcmByteBuffer(
                                    firstArg, readCount, ar.sampleRate, ar.channelCount
                                )
                            }
                        }
                    }
                }
            )
            RemoteConfigClient.reportHook(
                packageName,
                "AudioRecord",
                "Virtual Mic hook installed",
                "INFO"
            )
        }.onFailure {
            LibXposedBridge.log("AudioRecordHookEngine error in $packageName: ${it.message}")
        }
    }
}
