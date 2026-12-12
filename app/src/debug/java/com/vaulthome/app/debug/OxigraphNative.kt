package com.vaulthome.app.debug

import android.content.Context
import android.os.Build
import android.util.Log
import com.sun.jna.NativeLibrary
import java.io.File

/**
 * UniFFI bindings call JNA Native.load("vault_graph"). On Android the robust sequence is:
 * 1. [System.loadLibrary] (the linker finds the .so in the APK or in nativeLibraryDir)
 * 2. Point JNA at nativeLibraryDir
 * 3. Only then touch a UniFFI entry point (UniffiLib.INSTANCE is a lazy that caches failure)
 *
 * One cdylib is packaged: libvault_graph.so, the in-memory Oxigraph store (no on-disk store).
 */
internal object OxigraphNative {
    const val TAG = "VaultHome-Oxigraph"
    const val LIB = "vault_graph"
    const val FLAG_EXTRACT_NATIVE_LIBS = 0x10000000

    data class PrepareResult(
        val activeLib: String?,
        val log: String,
        val failed: Boolean,
    )

    @Volatile
    private var prepared: PrepareResult? = null

    @Synchronized
    fun prepare(context: Context): PrepareResult {
        prepared?.let { return it }
        val log = StringBuilder()
        fun step(msg: String) {
            log.appendLine(msg)
            Log.i(TAG, msg)
        }
        fun fail(stepName: String, err: Throwable) {
            log.appendLine("FAILED at $stepName\n${chainText(err)}")
            Log.e(TAG, "FAILED at $stepName", err)
        }

        val dir = File(context.applicationInfo.nativeLibraryDir)
        val diag = diagnostics(context)
        log.appendLine(diag)
        Log.i(TAG, diag)

        step("load step 1: System.loadLibrary(\"jnidispatch\")")
        tryLoadLibrary("jnidispatch")
            .onSuccess { step("jnidispatch: ok") }
            .onFailure { fail("System.loadLibrary(jnidispatch)", it) }

        System.setProperty("jna.library.path", dir.absolutePath)
        log.appendLine("jna.library.path=${System.getProperty("jna.library.path")}")

        var active: String? = null
        step("load step 2: System.loadLibrary(\"$LIB\")")
        val load = tryLoadLibrary(LIB)
        load
            .onSuccess { step("loadLibrary($LIB): ok") }
            .onFailure { fail("System.loadLibrary($LIB)", it) }
        if (load.isSuccess) {
            NativeLibrary.addSearchPath(LIB, dir.absolutePath)
            step("load step 3: probe graphOxigraphVersion()")
            runCatching { com.pawelkat.vaultgraph.graphOxigraphVersion() }
                .onSuccess {
                    active = LIB
                    step("graphOxigraphVersion()=$it")
                }
                .onFailure { fail("UniFFI probe on $LIB", it) }
        }
        if (active == null) step("No native library loaded. The in-memory Oxigraph check is unavailable.")
        val result = PrepareResult(activeLib = active, log = log.toString().trimEnd(), failed = active == null)
        prepared = result
        return result
    }

    fun tryLoadLibrary(name: String): Result<Unit> = runCatching {
        System.loadLibrary(name)
    }

    fun diagnostics(context: Context): String {
        val appInfo = context.applicationInfo
        val dir = File(appInfo.nativeLibraryDir)
        val extract = (appInfo.flags and FLAG_EXTRACT_NATIVE_LIBS) != 0
        fun soInfo(name: String): String {
            val f = File(dir, "lib$name.so")
            return if (f.isFile) "exists, ${f.length()} bytes" else "missing"
        }
        val listing = dir.list()?.sorted()?.joinToString() ?: "(unreadable or missing dir)"
        return buildString {
            appendLine("SUPPORTED_ABIS=${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("SDK_INT=${Build.VERSION.SDK_INT} RELEASE=${Build.VERSION.RELEASE} MODEL=${Build.MODEL}")
            appendLine("nativeLibraryDir=${dir.absolutePath}")
            appendLine("lib$LIB.so: ${soInfo(LIB)}")
            appendLine("libjnidispatch.so: ${soInfo("jnidispatch")}")
            appendLine("nativeLibraryDir listing: $listing")
            appendLine("FLAG_EXTRACT_NATIVE_LIBS=$extract (applicationInfo.flags=0x${appInfo.flags.toString(16)})")
            appendLine("jna.library.path=${System.getProperty("jna.library.path") ?: "(unset)"}")
        }.trimEnd()
    }

    fun chainText(err: Throwable): String = buildString {
        var t: Throwable? = err
        var i = 0
        val seen = HashSet<Throwable>()
        while (t != null && seen.add(t)) {
            appendLine("[$i] ${t::class.java.name}: ${t.message}")
            appendLine(t.stackTraceToString())
            t = t.cause
            i++
        }
    }.trimEnd()
}
