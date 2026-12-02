package com.vaulthome.app.debug

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import com.sun.jna.NativeLibrary
import java.io.File

/**
 * UniFFI bindings call JNA Native.load("vault_graph"). On Android the robust sequence is:
 * 1. [System.loadLibrary] (the linker finds the .so in the APK or in nativeLibraryDir)
 * 2. Point JNA at nativeLibraryDir and set uniffi.component.vault_graph.libraryOverride
 * 3. Only then touch a UniFFI entry point (UniffiLib.INSTANCE is a lazy that caches failure)
 *
 * Two cdylibs may be packaged: libvault_graph.so (RocksDB-capable) and libvault_graph_mem.so
 * (in-memory only). If the RocksDB lib fails to dlopen, we fall back to the mem lib so the
 * check can still run.
 */
internal object OxigraphNative {
    const val TAG = "VaultHome-Oxigraph"
    const val LIB_ROCKS = "vault_graph"
    const val LIB_MEM = "vault_graph_mem"
    const val FLAG_EXTRACT_NATIVE_LIBS = 0x10000000

    data class PrepareResult(
        val activeLib: String?,
        val hasRocksdb: Boolean,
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
            val block = "FAILED at $stepName\n${chainText(err)}"
            log.appendLine(block)
            Log.e(TAG, "FAILED at $stepName", err)
        }

        val appInfo = context.applicationInfo
        val dir = File(appInfo.nativeLibraryDir)
        val extract = (appInfo.flags and FLAG_EXTRACT_NATIVE_LIBS) != 0
        log.appendLine(diagnostics(context))
        Log.i(TAG, diagnostics(context))

        step("load step 1: System.loadLibrary(\"jnidispatch\")")
        tryLoadLibrary("jnidispatch")
            .onSuccess { step("jnidispatch: ok") }
            .onFailure { fail("System.loadLibrary(jnidispatch)", it) }

        System.setProperty("jna.library.path", dir.absolutePath)
        log.appendLine("jna.library.path=${System.getProperty("jna.library.path")}")

        var active: String? = null
        var rocksOk = false

        step("load step 2: System.loadLibrary(\"$LIB_ROCKS\")")
        val rocksLoad = tryLoadLibrary(LIB_ROCKS)
        rocksLoad
            .onSuccess { step("loadLibrary($LIB_ROCKS): ok") }
            .onFailure { fail("System.loadLibrary($LIB_ROCKS)", it) }

        if (rocksLoad.isSuccess) {
            NativeLibrary.addSearchPath(LIB_ROCKS, dir.absolutePath)
            System.setProperty("uniffi.component.vault_graph.libraryOverride", LIB_ROCKS)
            step("load step 3: UniFFI override=$LIB_ROCKS, probe graphHasRocksdb()")
            val probe = runCatching { com.pawelkat.vaultgraph.graphHasRocksdb() }
            probe
                .onSuccess {
                    rocksOk = it
                    active = LIB_ROCKS
                    step("graphHasRocksdb()=$it")
                }
                .onFailure { fail("UniFFI probe on $LIB_ROCKS", it) }
        }

        if (active == null) {
            step("load step 4: fallback System.loadLibrary(\"$LIB_MEM\")")
            val memLoad = tryLoadLibrary(LIB_MEM)
            memLoad
                .onSuccess { step("loadLibrary($LIB_MEM): ok") }
                .onFailure { fail("System.loadLibrary($LIB_MEM)", it) }
            if (memLoad.isSuccess) {
                NativeLibrary.addSearchPath(LIB_MEM, dir.absolutePath)
                System.setProperty("uniffi.component.vault_graph.libraryOverride", LIB_MEM)
                step("load step 5: UniFFI override=$LIB_MEM, probe graphHasRocksdb()")
                val probe = runCatching { com.pawelkat.vaultgraph.graphHasRocksdb() }
                probe
                    .onSuccess {
                        rocksOk = it
                        active = LIB_MEM
                        step("graphHasRocksdb()=$it (mem lib)")
                    }
                    .onFailure { fail("UniFFI probe on $LIB_MEM", it) }
            }
        }

        if (active == null) {
            step("No native library loaded. In-memory and RocksDB checks are unavailable.")
        }
        val result = PrepareResult(
            activeLib = active,
            hasRocksdb = rocksOk,
            log = log.toString().trimEnd(),
            failed = active == null,
        )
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
            appendLine("lib$LIB_ROCKS.so: ${soInfo(LIB_ROCKS)}")
            appendLine("lib$LIB_MEM.so: ${soInfo(LIB_MEM)}")
            appendLine("libjnidispatch.so: ${soInfo("jnidispatch")}")
            appendLine("libc++_shared.so: ${soInfo("c++_shared")}")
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
