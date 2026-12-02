package com.vaulthome.app.debug

import android.content.Context
import com.sun.jna.NativeLibrary
import java.io.File

/**
 * UniFFI's generated bindings call JNA [com.sun.jna.Native.load], which by default looks for
 * `android-aarch64/libvault_graph.so` on the classpath. On Android the .so is extracted to
 * [android.content.pm.ApplicationInfo.nativeLibraryDir] (`libvault_graph.so`), so JNA never
 * finds it unless we point it there and/or [System.loadLibrary] first.
 *
 * Must run before the first UniFFI call: UniffiLib.INSTANCE is a `lazy` that caches a failure.
 */
internal object OxigraphNative {
    const val LIB = "vault_graph"

    @Volatile
    private var loaded = false

    @Synchronized
    fun load(context: Context): Result<File> {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        val so = File(dir, "lib$LIB.so")
        if (loaded) return Result.success(so)
        return runCatching {
            System.setProperty("jna.library.path", dir.absolutePath)
            NativeLibrary.addSearchPath(LIB, dir.absolutePath)
            if (!so.isFile) {
                val listing = dir.list()?.sorted()?.joinToString() ?: "(unreadable)"
                error("lib$LIB.so is not in nativeLibraryDir=${dir.absolutePath}. Present: $listing")
            }
            System.load(so.absolutePath)
            loaded = true
            so
        }
    }
}
