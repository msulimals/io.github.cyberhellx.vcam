package com.example.xposed

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import com.example.ipc.VirtualCamContract
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

object LibXposedBridge {
    @Volatile
    var module: XposedModule? = null
        private set

    @Volatile
    var moduleInterface: XposedInterface? = null
        private set

    private val hookedMethods = ConcurrentHashMap.newKeySet<String>()
    private val hookCallCount = ConcurrentHashMap<String, Int>()
    private val hookErrorCount = ConcurrentHashMap<String, Int>()

    private val logBuffer = ArrayDeque<String>(256)
    private const val MAX_LOG_BUFFER = 256
    private const val LOG_TAG = "CamHalSvc"

    fun bindModule(module: XposedModule) {
        this.module = module
        this.moduleInterface = null
        log("Bound XposedModule: ${module.javaClass.name} (pid=${Process.myPid()})")
    }

    fun bindInterface(iface: XposedInterface) {
        this.moduleInterface = iface
        log("Bound XposedInterface: ${iface.javaClass.name} (pid=${Process.myPid()})")
    }

    fun getRemotePreferences(name: String): SharedPreferences? {
        val mod = module
        if (mod != null) {
            val viaModule = runCatching {
                val m = mod.javaClass.methods.firstOrNull {
                    it.name == "getRemotePreferences" && it.parameterTypes.size == 1
                }
                m?.invoke(mod, name) as? SharedPreferences
            }.getOrNull()
            if (viaModule != null) return viaModule
        }

        val iface = moduleInterface
        if (iface != null) {
            val viaIface = runCatching {
                val m = iface.javaClass.methods.firstOrNull {
                    it.name == "getRemotePreferences" && it.parameterTypes.size == 1
                }
                m?.invoke(iface, name) as? SharedPreferences
            }.getOrNull()
            if (viaIface != null) return viaIface
        }

        val ctx = RemoteConfigClient.resolveContext() ?: return null
        return runCatching {
            ctx.getSharedPreferences(VirtualCamContract.XPREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()
    }

    fun log(msg: String) {
        val line = "[${System.currentTimeMillis()}] $msg"
        synchronized(logBuffer) {
            if (logBuffer.size >= MAX_LOG_BUFFER) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(line)
        }
        runCatching {
            val mod = module
            if (mod != null) {
                mod.log(msg)
                return
            }
            val iface = moduleInterface
            if (iface != null) {
                iface.log(msg)
                return
            }
        }
        runCatching {
            android.util.Log.i(LOG_TAG, msg)
        }
    }

    fun recentLogs(): List<String> = synchronized(logBuffer) { logBuffer.toList() }

    fun hookedMethodCount(): Int = hookedMethods.size

    fun totalHookInvocations(): Int = hookCallCount.values.sum()

    fun totalHookErrors(): Int = hookErrorCount.values.sum()

    fun hookMethod(
        method: Method,
        priority: Int = 50,
        before: (HookParam) -> Unit = {},
        after: (HookParam) -> Unit = {}
    ): Boolean {
        val key = "${method.declaringClass.name}#${method.name}(${method.parameterTypes.size})"
        if (!hookedMethods.add(key)) return true

        val mod = module
        if (mod != null) {
            val hooked = runCatching {
                hookViaLibXposedModule(mod, method, priority, before, after)
            }.getOrElse { false }
            if (hooked) return true
        }

        val iface = moduleInterface
        if (iface != null) {
            val hooked = runCatching {
                hookViaLibXposedInterface(iface, method, priority, before, after)
            }.getOrElse { false }
            if (hooked) return true
        }

        hookedMethods.remove(key)
        log("Hook unavailable for $key (no active Xposed hooker)")
        return false
    }

    private fun hookViaLibXposedModule(
        mod: XposedModule,
        method: Method,
        priority: Int,
        before: (HookParam) -> Unit,
        after: (HookParam) -> Unit
    ): Boolean {
        val hookerClass = runCatching {
            Class.forName("io.github.libxposed.api.XposedInterface\$Hooker")
        }.getOrNull() ?: return false

        val hookMethod = mod.javaClass.methods.firstOrNull {
            it.name == "hook" && it.parameterTypes.size == 2
        } ?: return false

        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            hookerClass.classLoader,
            arrayOf(hookerClass)
        ) { _, m, args ->
            when (m.name) {
                "before" -> {
                    val cb = args?.firstOrNull()
                    val param = HookParam(
                        method = method,
                        thisObject = readCallbackField(cb, "thisObject"),
                        args = readCallbackArgs(cb)
                    )
                    invokeBefore(method, param, before)
                    writeCallbackArgs(cb, param.args)
                    param.shortCircuitResult
                }
                "after" -> {
                    val cb = args?.firstOrNull()
                    val param = HookParam(
                        method = method,
                        thisObject = readCallbackField(cb, "thisObject"),
                        args = readCallbackArgs(cb),
                        result = readCallbackField(cb, "result"),
                        throwable = readCallbackField(cb, "throwable") as? Throwable
                    )
                    invokeAfter(method, param, after)
                    writeCallbackResult(cb, param.result, param.throwable)
                    null
                }
                else -> null
            }
        }

        val unhook = hookMethod.invoke(mod, method, proxy)
        if (unhook != null) {
            val _ = priority
            return true
        }
        return false
    }

    private fun hookViaLibXposedInterface(
        iface: XposedInterface,
        method: Method,
        priority: Int,
        before: (HookParam) -> Unit,
        after: (HookParam) -> Unit
    ): Boolean {
        val hookerClass = runCatching {
            Class.forName("io.github.libxposed.api.XposedInterface\$Hooker")
        }.getOrNull() ?: return false

        val hookMethod = iface.javaClass.methods.firstOrNull {
            it.name == "hook" && it.parameterTypes.size == 2
        } ?: return false

        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            hookerClass.classLoader,
            arrayOf(hookerClass)
        ) { _, m, args ->
            when (m.name) {
                "before" -> {
                    val cb = args?.firstOrNull()
                    val param = HookParam(
                        method = method,
                        thisObject = readCallbackField(cb, "thisObject"),
                        args = readCallbackArgs(cb)
                    )
                    invokeBefore(method, param, before)
                    writeCallbackArgs(cb, param.args)
                    param.shortCircuitResult
                }
                "after" -> {
                    val cb = args?.firstOrNull()
                    val param = HookParam(
                        method = method,
                        thisObject = readCallbackField(cb, "thisObject"),
                        args = readCallbackArgs(cb),
                        result = readCallbackField(cb, "result"),
                        throwable = readCallbackField(cb, "throwable") as? Throwable
                    )
                    invokeAfter(method, param, after)
                    writeCallbackResult(cb, param.result, param.throwable)
                    null
                }
                else -> null
            }
        }

        val _ = priority
        return hookMethod.invoke(iface, method, proxy) != null
    }

    private fun invokeBefore(method: Method, param: HookParam, before: (HookParam) -> Unit) {
        val key = "${method.declaringClass.name}#${method.name}"
        hookCallCount.merge(key, 1, Int::plus)
        runCatching { before(param) }.onFailure {
            hookErrorCount.merge(key, 1, Int::plus)
            log("before() error in $key: ${it.message}")
        }
    }

    private fun invokeAfter(method: Method, param: HookParam, after: (HookParam) -> Unit) {
        val key = "${method.declaringClass.name}#${method.name}"
        runCatching { after(param) }.onFailure {
            hookErrorCount.merge(key, 1, Int::plus)
            log("after() error in $key: ${it.message}")
        }
    }

    private fun readCallbackField(cb: Any?, name: String): Any? {
        if (cb == null) return null
        return runCatching {
            val m = cb.javaClass.methods.firstOrNull {
                it.name == "get${name.replaceFirstChar { c -> c.uppercase() }}" && it.parameterTypes.isEmpty()
            }
            if (m != null) return@runCatching m.invoke(cb)
            val f = cb.javaClass.getDeclaredField(name).apply { isAccessible = true }
            f.get(cb)
        }.getOrNull()
    }

    private fun readCallbackArgs(cb: Any?): Array<Any?> {
        if (cb == null) return emptyArray()
        val raw = readCallbackField(cb, "args")
        return when (raw) {
            is Array<*> -> Array(raw.size) { i -> raw[i] }
            else -> emptyArray()
        }
    }

    private fun writeCallbackArgs(cb: Any?, args: Array<Any?>) {
        if (cb == null) return
        runCatching {
            val raw = readCallbackField(cb, "args")
            if (raw is Array<*>) {
                @Suppress("UNCHECKED_CAST")
                val typed = raw as Array<Any?>
                for (i in 0 until minOf(typed.size, args.size)) {
                    typed[i] = args[i]
                }
            }
        }
    }

    private fun writeCallbackResult(cb: Any?, result: Any?, throwable: Throwable?) {
        if (cb == null) return
        runCatching {
            if (throwable != null) {
                val m = cb.javaClass.methods.firstOrNull {
                    it.name == "setThrowable" && it.parameterTypes.size == 1
                }
                m?.invoke(cb, throwable)
            } else {
                val m = cb.javaClass.methods.firstOrNull {
                    it.name == "setResult" && it.parameterTypes.size == 1
                }
                m?.invoke(cb, result)
            }
        }
    }

    fun hookAllMethods(
        clazz: Class<*>,
        methodName: String,
        priority: Int = 50,
        before: (HookParam) -> Unit = {},
        after: (HookParam) -> Unit = {}
    ): Int {
        var count = 0
        clazz.declaredMethods
            .filter { it.name == methodName && !Modifier.isAbstract(it.modifiers) }
            .forEach { method ->
                runCatching {
                    method.isAccessible = true
                    if (hookMethod(method, priority, before, after)) count++
                }
            }
        return count
    }
}

class HookParam(
    val method: Method,
    val thisObject: Any?,
    val args: Array<Any?>,
    var result: Any? = null,
    var throwable: Throwable? = null
) {
    var shortCircuitResult: Any? = null
        private set

    fun setResult(value: Any?) {
        result = value
        shortCircuitResult = value
    }
}

abstract class PhantomXposedModule : XposedModule() {
    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        LibXposedBridge.bindModule(this)
        LibXposedBridge.log("PhantomXposedModule loaded: ${param.processName}")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        LibXposedBridge.bindModule(this)
        val pkg = param.packageName
        if (pkg == VirtualCamContract.SELF_PACKAGE) {
            SelfHookStatus.markActive()
            LibXposedBridge.log("Self-hook active for ${VirtualCamContract.SELF_PACKAGE}")
            return
        }
        val appInfo = param.appInfo
        val classLoader = param.classLoader
        val isFirstApp = param.isFirstPackage processes(pkg)
        VirtualCamHookEntry.dispatchPackageReady(
            packageName = pkg,
            processName = appInfo.processName ?: pkg,
            classLoader = classLoader,
            isFirstApplication = isFirstApp,
            appInfo = appInfo
        )
    }
}

private fun XposedModuleInterface.PackageReadyParam.processes(pkg: String): Boolean {
    return runCatching { this.packageName == pkg }.getOrDefault(true)
}
