package com.example.xposed

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.view.Surface
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

object ImageReaderHookEngine {
    private val readerSurfaces = Collections.synchronizedMap(WeakHashMap<ImageReader, Surface>())
    private val readerDims = ConcurrentHashMap<ImageReader, Triple<Int, Int, Int>>()

    fun install(classLoader: ClassLoader?, packageName: String) {
        val readerClass = runCatching {
            Class.forName("android.media.ImageReader", false, classLoader)
        }.getOrNull() ?: return

        LibXposedBridge.hookAllMethods(
            readerClass,
            "newInstance",
            after = { param ->
                val reader = param.result as? ImageReader ?: return@after
                val w = (param.args.getOrNull(0) as? Int) ?: reader.width
                val h = (param.args.getOrNull(1) as? Int) ?: reader.height
                val fmt = (param.args.getOrNull(2) as? Int) ?: reader.imageFormat
                val maxImages = (param.args.getOrNull(3) as? Int) ?: reader.maxImages
                readerDims[reader] = Triple(w, h, fmt)
                val surf = runCatching { reader.surface }.getOrNull()
                if (surf != null) {
                    readerSurfaces[reader] = surf
                    val cfg = RemoteConfigClient.getConfig()
                    if (cfg.enabled && cfg.hookImageReaderYuv && fmt == ImageFormat.YUV_420_888) {
                        VirtualFrameRenderer.attachYuvImageReaderSurface(surf, w, h, maxImages)
                    }
                }
            }
        )

        LibXposedBridge.hookAllMethods(
            readerClass,
            "setOnImageAvailableListener",
            before = { param ->
                val cfg = RemoteConfigClient.getConfig()
                if (!cfg.enabled || !cfg.hookImageReaderYuv) return@before
                val reader = param.thisObject as? ImageReader ?: return@before
                val listener = param.args.firstOrNull() ?: return@before
                val handler = param.args.getOrNull(1) as? Handler
                val (w, h, fmt) = readerDims[reader] ?: Triple(reader.width, reader.height, reader.imageFormat)
                val surf = runCatching { reader.surface }.getOrNull()
                if (surf != null && fmt == ImageFormat.YUV_420_888) {
                    readerSurfaces[reader] = surf
                    VirtualFrameRenderer.attachYuvImageReaderSurface(surf, w, h, reader.maxImages)
                }
                val wrapped = wrapImageAvailableListener(listener, reader, packageName)
                if (wrapped != null) {
                    param.args[0] = wrapped
                    if (handler != null) {
                        param.args[1] = handler
                    }
                }
            }
        )

        LibXposedBridge.hookAllMethods(
            readerClass,
            "close",
            before = { param ->
                val reader = param.thisObject as? ImageReader ?: return@before
                readerDims.remove(reader)
                readerSurfaces.remove(reader)?.let { surf ->
                    VirtualFrameRenderer.detachSurface(surf)
                }
            }
        )
    }

    private fun wrapImageAvailableListener(
        original: Any,
        reader: ImageReader,
        packageName: String
    ): Any? {
        val listenerClass = runCatching {
            Class.forName("android.media.ImageReader\$OnImageAvailableListener")
        }.getOrNull() ?: return null
        if (!listenerClass.isInstance(original)) return null

        return Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { _, method, args ->
            if (method.name == "onImageAvailable") {
                val cfg = RemoteConfigClient.getConfig()
                if (cfg.enabled && cfg.hookImageReaderYuv) {
                    val surf = readerSurfaces[reader] ?: runCatching { reader.surface }.getOrNull()
                    if (surf != null && reader.imageFormat == ImageFormat.YUV_420_888) {
                        VirtualFrameRenderer.attachYuvImageReaderSurface(
                            surf,
                            reader.width,
                            reader.height,
                            reader.maxImages
                        )
                        RemoteConfigClient.reportHook(
                            packageName,
                            "ImageReader",
                            "YUV_420_888 bridged (${reader.width}x${reader.height})"
                        )
                    }
                }
            }
            method.invoke(original, *(args ?: emptyArray()))
        }
    }
}
