package com.example.xposed

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

@Suppress("DEPRECATION")
object Camera1HookEngine {
    private val previewCallbackTargets = Collections.synchronizedMap(WeakHashMap<Any, Camera>())
    private val callbackTimers = ConcurrentHashMap<Any, CallbackPump>()
    private val cameraPreviewSizes = ConcurrentHashMap<Camera, Pair<Int, Int>>()

    private class CallbackPump(
        val camera: Camera,
        val callback: Any,
        val isBufferCallback: Boolean,
        val width: Int,
        val height: Int
    ) {
        private val handler = Handler(Looper.getMainLooper())
        @Volatile
        var active = true

        private val runnable = object : Runnable {
            override fun run() {
                if (!active) return
                val cfg = RemoteConfigClient.getConfig()
                if (cfg.enabled && cfg.hookCamera1Legacy) {
                    val nv21 = VirtualFrameRenderer.getNv21Frame(width, height)
                    invokeOnPreviewFrame(callback, nv21, camera)
                }
                val delay = (1000L / cfg.targetFps.coerceIn(15, 60)).coerceAtLeast(16L)
                handler.postDelayed(this, delay)
            }
        }

        fun start() {
            active = true
            handler.removeCallbacks(runnable)
            handler.postDelayed(runnable, 120L)
        }

        fun stop() {
            active = false
            handler.removeCallbacks(runnable)
        }
    }

    fun install(classLoader: ClassLoader?, packageName: String) {
        val cameraClass = runCatching {
            Class.forName("android.hardware.Camera", false, classLoader)
        }.getOrNull() ?: return

        LibXposedBridge.hookAllMethods(
            cameraClass,
            "setPreviewTexture",
            after = { param ->
                val cfg = RemoteConfigClient.getConfig()
                if (!cfg.enabled || !cfg.hookCamera1Legacy) return@after
                val cam = param.thisObject as? Camera ?: return@after
                val st = param.args.firstOrNull() as? SurfaceTexture ?: return@after
                val (w, h) = cameraPreviewSizes[cam] ?: (640 to 480)
                VirtualFrameRenderer.startIfNeeded()
                VirtualFrameRenderer.requestPbufferSize(w, h)
                val surf = android.view.Surface(st)
                VirtualFrameRenderer.attachSurface(surf)
                RemoteConfigClient.reportHook(packageName, "Camera1", "Redirected setPreviewTexture (${w}x${h})")
            }
        )

        LibXposedBridge.hookAllMethods(
            cameraClass,
            "setPreviewDisplay",
            after = { param ->
                val cfg = RemoteConfigClient.getConfig()
                if (!cfg.enabled || !cfg.hookCamera1Legacy) return@after
                val cam = param.thisObject as? Camera ?: return@after
                val holder = param.args.firstOrNull() as? SurfaceHolder ?: return@after
                val (w, h) = cameraPreviewSizes[cam] ?: (640 to 480)
                VirtualFrameRenderer.startIfNeeded()
                VirtualFrameRenderer.requestPbufferSize(w, h)
                VirtualFrameRenderer.attachSurface(holder.surface)
                RemoteConfigClient.reportHook(packageName, "Camera1", "Redirected setPreviewDisplay (${w}x${h})")
            }
        )

        LibXposedBridge.hookAllMethods(
            cameraClass,
            "setParameters",
            before = { param ->
                val cfg = RemoteConfigClient.getConfig()
                if (!cfg.enabled || !cfg.hookCamera1Legacy) return@before
                val cam = param.thisObject as? Camera ?: return@before
                val params = param.args.firstOrNull() as? Camera.Parameters ?: return@before
                val sz = params.previewSize
                if (sz != null && sz.width > 0 && sz.height > 0) {
                    cameraPreviewSizes[cam] = sz.width to sz.height
                }
            }
        )

        listOf("setPreviewCallback", "setOneShotPreviewCallback", "setPreviewCallbackWithBuffer").forEach { methodName ->
            LibXposedBridge.hookAllMethods(
                cameraClass,
                methodName,
                before = { param ->
                    val cfg = RemoteConfigClient.getConfig()
                    if (!cfg.enabled || !cfg.hookCamera1Legacy) return@before
                    val cam = param.thisObject as? Camera ?: return@before
                    val cb = param.args.firstOrNull() ?: return@before
                    previewCallbackTargets[cb] = cam
                    val (w, h) = cameraPreviewSizes[cam] ?: runCatching {
                        val sz = cam.parameters.previewSize
                        (sz.width.coerceAtLeast(320)) to (sz.height.coerceAtLeast(240))
                    }.getOrDefault(640 to 480)
                    cameraPreviewSizes[cam] = w to h

                    val wrapped = wrapPreviewCallback(cb, cam, w, h, methodName.contains("Buffer"))
                    if (wrapped != null) {
                        param.args[0] = wrapped
                    }
                    callbackTimers.remove(cb)?.stop()
                    val pump = CallbackPump(cam, wrapped ?: cb, methodName.contains("Buffer"), w, h)
                    callbackTimers[cb] = pump
                    pump.start()
                    RemoteConfigClient.reportHook(packageName, "Camera1", "Hooked $methodName (${w}x${h})")
                }
            )
        }

        LibXposedBridge.hookAllMethods(
            cameraClass,
            "stopPreview",
            before = {
                callbackTimers.values.forEach { it.stop() }
                callbackTimers.clear()
            }
        )

        LibXposedBridge.hookAllMethods(
            cameraClass,
            "takePicture",
            before = { param ->
                val cfg = RemoteConfigClient.getConfig()
                if (!cfg.enabled || !cfg.hookCamera1Legacy) return@before
                val cam = param.thisObject as? Camera ?: return@before
                val (w, h) = cameraPreviewSizes[cam] ?: (1280 to 720)
                val jpegCallback = param.args.lastOrNull() ?: return@before
                val jpegBytes = VirtualFrameRenderer.getJpegFrame(w, h, quality = 92)
                Handler(Looper.getMainLooper()).post {
                    invokePictureCallback(jpegCallback, jpegBytes, cam)
                }
                RemoteConfigClient.reportHook(packageName, "Camera1", "Injected virtual JPEG takePicture (${w}x${h})")
            }
        )
    }

    private fun wrapPreviewCallback(
        original: Any,
        camera: Camera,
        width: Int,
        height: Int,
        isBuffer: Boolean
    ): Any? {
        val cbClass = runCatching {
            Class.forName("android.hardware.Camera\$PreviewCallback")
        }.getOrNull() ?: return null
        if (!cbClass.isInstance(original)) return null

        return Proxy.newProxyInstance(cbClass.classLoader, arrayOf(cbClass)) { _, method, args ->
            if (method.name == "onPreviewFrame") {
                val cfg = RemoteConfigClient.getConfig()
                if (cfg.enabled && cfg.hookCamera1Legacy) {
                    val nv21 = VirtualFrameRenderer.getNv21Frame(width, height)
                    val targetCam = (args?.getOrNull(1) as? Camera) ?: camera
                    val outArgs = arrayOf<Any?>(nv21, targetCam)
                    method.invoke(original, *outArgs)
                    if (isBuffer) {
                        runCatching { camera.addCallbackBuffer(nv21) }
                    }
                    return@newProxyInstance null
                }
            }
            method.invoke(original, *(args ?: emptyArray()))
        }
    }

    private fun invokeOnPreviewFrame(callback: Any, nv21: ByteArray, camera: Camera) {
        runCatching {
            val m = callback.javaClass.getMethod("onPreviewFrame", ByteArray::class.java, Camera::class.java)
            m.isAccessible = true
            m.invoke(callback, nv21, camera)
        }
    }

    private fun invokePictureCallback(callback: Any, jpeg: ByteArray, camera: Camera) {
        runCatching {
            val m = callback.javaClass.getMethod("onPictureTaken", ByteArray::class.java, Camera::class.java)
            m.isAccessible = true
            m.invoke(callback, jpeg, camera)
        }
    }

    fun supportedFormats(): List<Int> = listOf(ImageFormat.NV21, ImageFormat.JPEG)
}
