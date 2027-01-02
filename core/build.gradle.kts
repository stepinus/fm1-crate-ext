plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** Everything that can be tested without a phone. `jvm` is for the Android app, `js` for the web and desktop versions. */
kotlin {
    jvmToolchain(17)
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    jvm()
    js { nodejs { testTask { useMocha { timeout = "60s" } } }; browser { testTask { enabled = false } } }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
        commonTest { kotlin.srcDir("src/sim/kotlin") }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
        // The tutor agent is JVM-only (it runs on the phone; the web build has no AI tutor).
        // Koog 0.5.4 is the newest release built with Kotlin 2.2.10, the compiler this project uses.
        jvmMain.dependencies {
            implementation("ai.koog:koog-agents:0.5.4")
        }
        // JVM tests read the bundled Android assets (tutor lessons, templates) from the classpath.
        val jvmTest by getting {
            resources.srcDir("../app/src/main/assets")
            dependencies {
                // JVM ONNX Runtime for the opt-in real MidiMus ONNX inference test (MidiMusOnnxTest).
                implementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
            }
        }
    }
}
tasks.withType<Test> {
    useJUnitPlatform()
    environment("FM1_TEST_CATALOG", System.getenv("FM1_TEST_CATALOG") ?: "")
    // Host-emulator scenarios (HostEmuScenariosTest): opt-in by environment, binary/result dir/live key paths.
    for (k in listOf("FM1_HOST_EMU", "FM1_HOST_EMU_DIR", "FM1_LIVE_AGENT", "FM1_ROUTERAI_KEY_FILE", "FM1_MIDIMUS_ONNX")) {
        val v = System.getenv(k)
        if (v != null) environment(k, v)
    }
}
