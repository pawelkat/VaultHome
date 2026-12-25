import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Git short sha of the checkout, shown in the presence reply (`vaulthome 0.1.0+abc1234`).
val gitSha: String = runCatching {
    providers.exec {
        commandLine("git", "rev-parse", "--short=7", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrDefault("").ifEmpty { "unknown" }

android {
    testOptions { unitTests { isIncludeAndroidResources = true } }
    namespace = "com.vaulthome.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vaulthome.app"
        // zenoh-kotlin-android 1.10.2 declares minSdk 30 (S24 Ultra runs Android 14+).
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.documentfile)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.litertlm.android)

    // Vault event sync: pure-Kotlin port of VaultSearch vault-events + Zenoh transport (abiFilters keep arm64-v8a only).
    implementation(project(":vault-events"))
    implementation(libs.zenoh.kotlin.android)

    // Debug-only Oxigraph spike: UniFFI Kotlin bindings load libvault_graph.so through JNA.
    debugImplementation("net.java.dev.jna:jna:5.17.0@aar")
    // JVM unit tests load the host (x86_64) vault-graph library through the desktop JNA jar: ZorgOxigraphParityTest.
    testDebugImplementation("net.java.dev.jna:jna:5.17.0")

    testImplementation(libs.junit)
    // Real org.json on the JVM (android.jar stubs throw) + MockWebServer standing in for Nitro llama-server.
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // Compose UI on the JVM (Robolectric): RenderedNoteTest composes sample notes.
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}


// UniFFI checks that every `uniffi_vault_graph_checksum_*` function declared by the generated bindings exists in
// libvault_graph.so (and returns the bindings' checksum). A stale .so built from an older vault-graph fails at load
// on the phone with "Native library vault-graph did not load". Parse the ELF64 little-endian dynamic symbol table
// directly (no nm / readelf needed, works on any build host) and compare names and, for AArch64, the returned
// checksum (`mov w0, #imm16; ret`).
fun vaultGraphChecksumProblems(bindings: File, so: File): List<String> {
    val text = bindings.readText()
    val expected = Regex("""lib\.(uniffi_vault_graph_checksum_\w+)\(\) != (\d+)\.toShort\(\)""")
        .findAll(text).associate { it.groupValues[1] to it.groupValues[2].toInt() }
    if (expected.isEmpty()) return listOf("No UniFFI checksum checks found in ${bindings.path}; the guard cannot verify the library.")
    val b = so.readBytes()
    fun u16(o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    fun u32(o: Int) = u16(o).toLong() or (u16(o + 2).toLong() shl 16)
    fun u64(o: Int) = u32(o) or (u32(o + 4) shl 32)
    if (b.size < 64 || b[0] != 0x7f.toByte() || b[1] != 'E'.code.toByte() || b[4] != 2.toByte() || b[5] != 1.toByte()) {
        return listOf("${so.path} is not a 64-bit little-endian ELF library.")
    }
    val machine = u16(18)
    val shoff = u64(40).toInt()
    val shentsize = u16(58)
    val shnum = u16(60)
    class Sec(val type: Long, val addr: Long, val off: Int, val size: Int, val link: Int, val entsize: Int)
    val secs = (0 until shnum).map { i ->
        val o = shoff + i * shentsize
        Sec(u32(o + 4), u64(o + 16), u64(o + 24).toInt(), u64(o + 32).toInt(), u32(o + 40).toInt(), u64(o + 56).toInt())
    }
    val dynsym = secs.firstOrNull { it.type == 11L } ?: return listOf("${so.path} has no dynamic symbol table.")
    val strtab = secs[dynsym.link]
    fun str(off: Int): String {
        var e = strtab.off + off
        while (e < b.size && b[e] != 0.toByte()) e++
        return String(b, strtab.off + off, e - (strtab.off + off), Charsets.US_ASCII)
    }
    val exported = HashMap<String, Pair<Int, Long>>() // name -> (section index, value)
    val ent = if (dynsym.entsize > 0) dynsym.entsize else 24
    var o = dynsym.off
    while (o + ent <= dynsym.off + dynsym.size) {
        val name = str(u32(o).toInt())
        val shndx = u16(o + 6)
        if (name.startsWith("uniffi_vault_graph_checksum_") && shndx != 0) exported[name] = shndx to u64(o + 8)
        o += ent
    }
    val problems = mutableListOf<String>()
    for ((name, want) in expected.toSortedMap()) {
        val sym = exported[name]
        if (sym == null) { problems += "missing symbol $name"; continue }
        if (machine != 183) continue // checksum value check only decoded for AArch64
        val (shndx, value) = sym
        val sec = secs.getOrNull(shndx) ?: continue
        val fo = sec.off + (value - sec.addr).toInt()
        if (fo < 0 || fo + 4 > b.size) continue
        val w = u32(fo)
        if ((w and 0xffe0001fL) == 0x52800000L) {
            val imm = ((w shr 5) and 0xffffL).toInt()
            if (imm != want) problems += "checksum mismatch $name: library returns $imm, bindings expect $want"
        }
    }
    return problems
}

// Spike: the UniFFI native lib is built by tools/build-vault-graph.sh and is gitignored
// (same idea as VaultSearch's cargo-ndk output — not committed). Fail debug packaging if
// it is missing, and again after the APK is built so a stale intermediates tree cannot
// ship an APK without it.
afterEvaluate {
tasks.named("packageDebug").configure {
    val jniDir = file("src/debug/jniLibs/arm64-v8a")
    // In-memory Oxigraph only: one library, libvault_graph.so.
    val requiredJni = listOf(file("$jniDir/libvault_graph.so"))
    doFirst {
        val missingJni = requiredJni.filter { !it.isFile }
        if (missingJni.isNotEmpty()) {
            throw GradleException(
                "Missing ${missingJni.joinToString { it.path }} — a debug APK would ship without Oxigraph. " +
                    "From the VaultHome repo run: tools/build-vault-graph.sh"
            )
        }
        // Stale library guard: the .so must match the checked-in UniFFI bindings.
        val bindings = file("src/debug/java/com/pawelkat/vaultgraph/vault_graph.kt")
        val problems = vaultGraphChecksumProblems(bindings, requiredJni.first())
        if (problems.isNotEmpty()) {
            throw GradleException(
                "${requiredJni.first().path} does not match ${bindings.path} (stale vault-graph library; " +
                    "it would fail on the phone with 'Native library vault-graph did not load'):\n" +
                    problems.joinToString("\n") { "  $it" } +
                    "\nRebuild it from the VaultSearch revision the bindings came from: tools/build-vault-graph.sh"
            )
        }
    }
    doLast {
        val apk = layout.buildDirectory.get().asFile.resolve("outputs/apk/debug/app-debug.apk")
        check(apk.isFile) { "packageDebug did not produce $apk" }
        // Avoid java.util in this .kts — the `java` extension shadows java.util.
        val listing = providers.exec {
            commandLine("unzip", "-Z1", apk.absolutePath)
        }.standardOutput.asText.get()
        val names = listing.lines().toSet()
        val required = listOf("lib/arm64-v8a/libvault_graph.so", "lib/arm64-v8a/libjnidispatch.so")
        // In-memory Oxigraph only: a leftover on-disk build (and its libc++_shared.so) must not ship.
        val forbidden = listOf("lib/arm64-v8a/libc++_shared.so", "lib/arm64-v8a/libvault_graph_mem.so").filter { it in names }
        if (forbidden.isNotEmpty()) {
            throw GradleException("Debug APK contains ${forbidden.joinToString()}; remove them from src/debug/jniLibs (in-memory Oxigraph only).")
        }
        val missing = required.filter { it !in names }
        if (missing.isNotEmpty()) {
            val present = names.filter { it.endsWith(".so") }.sorted()
            throw GradleException(
                "Debug APK is missing ${missing.joinToString()}. Native libs present: $present"
            )
        }
    }
}
}

// ZorgOxigraphParityTest (testDebug) runs the Devices view queries on Oxigraph through a host build of vault-graph
// (tools/build-vault-graph-host.sh). Point VAULT_GRAPH_HOST_LIB_DIR at the folder with libvault_graph.so; without it
// the test is skipped.
tasks.withType<Test>().configureEach {
    val hostLib = System.getenv("VAULT_GRAPH_HOST_LIB_DIR") ?: rootProject.file("../vault-graph-host").absolutePath
    systemProperty("vaultgraph.hostLibDir", hostLib)
}
