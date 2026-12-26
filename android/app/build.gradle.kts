plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val rustWorkspaceDir = rootProject.projectDir.resolve("../rust").canonicalFile
val generatedUniffiDir = layout.buildDirectory.dir("generated/uniffi/kotlin")
val jniLibsDir = projectDir.resolve("src/main/jniLibs")

android {
    namespace = "org.scytale.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "org.scytale.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // 64-bit Android only: arm64-v8a (phones/tablets) + x86_64 (emulators)
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    sourceSets {
        getByName("main") {
            kotlin.srcDir(generatedUniffiDir)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        checkGeneratedSources = false
        lintConfig = file("lint.xml")
    }
}

val buildRustHostForBindgen by tasks.registering(Exec::class) {
    group = "rust"
    description = "Build host libscytale_ffi.so so uniffi-bindgen can inspect exported symbols"
    workingDir = rustWorkspaceDir
    commandLine("cargo", "build", "-p", "scytale-ffi")
}

val generateUniffiKotlin by tasks.registering(Exec::class) {
    group = "rust"
    description = "Generate Kotlin bindings from Rust UniFFI scaffolding"
    dependsOn(buildRustHostForBindgen)
    workingDir = rustWorkspaceDir
    val outDir = generatedUniffiDir.get().asFile
    doFirst { outDir.mkdirs() }
    commandLine(
        "cargo", "run", "-p", "scytale-ffi", "--features", "bindgen-cli",
        "--bin", "uniffi-bindgen", "--",
        "generate",
        "--library", rustWorkspaceDir.resolve("target/debug/libscytale_ffi.so").absolutePath,
        "--language", "kotlin",
        "--out-dir", outDir.absolutePath
    )
}

val buildRustAndroid by tasks.registering(Exec::class) {
    group = "rust"
    description = "Cross-compile libscytale_ffi.so for 64-bit Android (arm64-v8a + x86_64) with 16 KB page alignment"
    workingDir = rustWorkspaceDir
    doFirst { jniLibsDir.mkdirs() }
    val existingRustFlags = System.getenv("RUSTFLAGS") ?: ""
    val pageAlignFlags = "-C link-arg=-Wl,-z,max-page-size=16384"
    environment("RUSTFLAGS", "$existingRustFlags $pageAlignFlags".trim())
    if (System.getenv("ANDROID_NDK_HOME").isNullOrBlank()) {
        environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    }
    val abisProp = (findProperty("scytale.abis") as String?) ?: "arm64-v8a,x86_64"
    val abiArgs = abisProp.split(",").map { it.trim() }.filter { it.isNotEmpty() }.flatMap { listOf("-t", it) }
    val isRelease = (findProperty("scytale.rustRelease") as String?) == "true"
    val cmd = mutableListOf("cargo", "ndk")
    cmd.addAll(abiArgs)
    cmd.addAll(listOf("--platform", "26", "-o", jniLibsDir.absolutePath, "build", "-p", "scytale-ffi"))
    if (isRelease) cmd.add("--release")
    commandLine(cmd)
    doLast {
        val llvmStrip = android.ndkDirectory
            .resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip")
        jniLibsDir.listFiles()?.filter { it.isDirectory }?.forEach { abiDir ->
            abiDir.listFiles()?.forEach { so ->
                if (so.extension == "so" && so.name != "libscytale_ffi.so") {
                    so.delete()
                } else if (so.name == "libscytale_ffi.so" && llvmStrip.exists()) {
                    val proc = ProcessBuilder(llvmStrip.absolutePath, "--strip-unneeded", so.absolutePath)
                        .inheritIO()
                        .start()
                    if (proc.waitFor() != 0) {
                        error("llvm-strip failed for ${so.absolutePath}")
                    }
                }
            }
        }
    }
}

val skipRustBuild = (findProperty("scytale.skipRustBuild") as String?) == "true"
if (!skipRustBuild) {
    tasks.matching { it.name == "preBuild" }.configureEach {
        dependsOn(generateUniffiKotlin, buildRustAndroid)
    }
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.core.telecom)
    implementation(libs.lifecycle.runtime)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    implementation(libs.datastore.preferences)

    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)

    implementation("${libs.jna.get().module}:${libs.jna.get().version}@aar")
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
