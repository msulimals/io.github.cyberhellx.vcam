package com.example.xposed

import android.media.AudioRecord
import com.example.model.MediaSourceType
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hooks android.media.AudioRecord.read(...) to inject the active virtual video's audio
 * directly into WhatsApp, Telegram, and VoIP calls when audioEnabled is active.
 */
object AudioRecordHookEngine {

    private val installed = AtomicBoolean(false)

    fun install(packageName: String) {
        if (!installed.compareAndSet(false, true)) return

        val arClass = AudioRecord::class.java

        // 1. read(byte[], int, int)
        runCatching {
            LibXposedBridge.findAndHookMethod(
                arClass,
                "read",
                ByteArray::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        handleByteArrayRead(param)
                    }
                }
            )
        }

        // 2. read(byte[], int, int, int)
        runCatching {
            LibXposedBridge.findAndHookMethod(
                arClass,
                "read",
                ByteArray::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        handleByteArrayRead(param)
                    }
                }
            )
        }

        // 3. read(short[], int, int)
        runCatching {
            LibXposedBridge.findAndHookMethod(
                arClass,
                "read",
                ShortArray::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        handleShortArrayRead(param)
                    }
                }
            )
        }

        // 4. read(short[], int, int, int)
        runCatching {
            LibXposedBridge.findAndHookMethod(
                arClass,
                "read",
                ShortArray::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        handleShortArrayRead(param)
                    }
                }
            )
        }

        // 5. read(ByteBuffer, int)
        runCatching {
            LibXposedBridge.findAndHookMethod(
                arClass,
                "read",
                ByteBuffer::class.java,
                Int::class.javaPrimitiveType!!,
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        handleByteBufferRead(param)
                    }
                }
            )
        }

        // 6. read(ByteBuffer, int, int)
        runCatching {
            LibXposedBridge.findAndHookMethod(
                arClass,
                "read",
                ByteBuffer::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                object : MethodHookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        handleByteBufferRead(param)
                    }
                }
            )
        }

        RemoteConfigClient.reportHook(
            packageName,
            "AudioRecord",
            "Virtual Mic hook installed",
            "INFO"
        )
    }

    private fun handleByteArrayRead(param: MethodHookParam) {
        val readBytes = param.result as? Int ?: return
        if (readBytes <= 0) return
        val cfg = RemoteConfigClient.getConfig()
        if (!cfg.enabled || !cfg.audioEnabled || cfg.sourceType != MediaSourceType.VIDEO) return

        val ar = param.thisObject as? AudioRecord ?: return
        val buf = param.args.getOrNull(0) as? ByteArray ?: return
        val offset = param.args.getOrNull(1) as? Int ?: 0
        if (offset < 0 || offset + readBytes > buf.size) return

        VirtualAudioEngine.ensureRunning(cfg)
        VirtualAudioEngine.readPcmBytes(buf, offset, readBytes, ar.sampleRate, ar.channelCount)
    }

    private fun handleShortArrayRead(param: MethodHookParam) {
        val readShorts = param.result as? Int ?: return
        if (readShorts <= 0) return
        val cfg = RemoteConfigClient.getConfig()
        if (!cfg.enabled || !cfg.audioEnabled || cfg.sourceType != MediaSourceType.VIDEO) return

        val ar = param.thisObject as? AudioRecord ?: return
        val buf = param.args.getOrNull(0) as? ShortArray ?: return
        val offset = param.args.getOrNull(1) as? Int ?: 0
        if (offset < 0 || offset + readShorts > buf.size) return

        VirtualAudioEngine.ensureRunning(cfg)
        VirtualAudioEngine.readPcmShorts(buf, offset, readShorts, ar.sampleRate, ar.channelCount)
    }

    private fun handleByteBufferRead(param: MethodHookParam) {
        val readBytes = param.result as? Int ?: return
        if (readBytes <= 0) return
        val cfg = RemoteConfigClient.getConfig()
        if (!cfg.enabled || !cfg.audioEnabled || cfg.sourceType != MediaSourceType.VIDEO) return

        val ar = param.thisObject as? AudioRecord ?: return
        val buf = param.args.getOrNull(0) as? ByteBuffer ?: return

        VirtualAudioEngine.ensureRunning(cfg)
        VirtualAudioEngine.readPcmByteBuffer(buf, readBytes, ar.sampleRate, ar.channelCount)
    }
}
