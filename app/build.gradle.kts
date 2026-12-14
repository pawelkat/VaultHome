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
