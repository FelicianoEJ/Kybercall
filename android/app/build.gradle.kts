plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val repoRootDir = rootProject.projectDir.resolve("..").canonicalFile
val rustWorkspaceDir = rootProject.projectDir.resolve("../rust").canonicalFile
val generatedUniffiDir = layout.buildDirectory.dir("generated/uniffi/kotlin")
val generatedLegalAssetsDir = layout.buildDirectory.dir("generated/assets/legal")
val jniLibsDir = projectDir.resolve("src/main/jniLibs")

val abisList = ((findProperty("kybercall.abis") as String?) ?: "arm64-v8a,x86_64")
    .split(",")
    .map { it.trim() }
    .filter { it.isNotEmpty() }
val isRustRelease = (findProperty("kybercall.rustRelease") as String?) == "true"

val releaseKeystorePath = System.getenv("KYBERCALL_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val releaseKeystorePassword = System.getenv("KYBERCALL_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeyAlias = System.getenv("KYBERCALL_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val releaseKeyPassword = System.getenv("KYBERCALL_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasReleaseSigning = releaseKeystorePath != null &&
    file(releaseKeystorePath).exists() &&
    releaseKeystorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "net.felicianoej.kybercall"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "net.felicianoej.kybercall"
        minSdk = 26
        targetSdk = 35
        versionCode = 120
        versionName = "1.2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // 64-bit Android only: arm64-v8a (phones/tablets) + x86_64 (emulators), filtered to active build ABIs
            abiFilters += abisList
        }
    }

    sourceSets {
        getByName("main") {
            kotlin.srcDir(generatedUniffiDir)
            assets.srcDir(generatedLegalAssetsDir)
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

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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

fun abiToRustTriple(abi: String): String = when (abi) {
    "arm64-v8a" -> "aarch64-linux-android"
    "x86_64" -> "x86_64-linux-android"
    else -> error("Unsupported 64-bit ABI: $abi")
}

val buildRustAndroid by tasks.registering(Exec::class) {
    group = "rust"
    description = "Cross-compile libkybercall_ffi.so for 64-bit Android (arm64-v8a + x86_64) with 16 KB page alignment"
    workingDir = rustWorkspaceDir
    val existingRustFlags = System.getenv("RUSTFLAGS") ?: ""
    val pageAlignFlags = "-C link-arg=-Wl,-z,max-page-size=16384"
    environment("RUSTFLAGS", "$existingRustFlags $pageAlignFlags".trim())
    environment(
        "LIBSQLITE3_FLAGS",
        "-DSQLCIPHER_CRYPTO_CUSTOM=kybercall_sqlcipher_provider_setup"
    )

    val abiArgs = abisList.flatMap { listOf("-t", it) }
    val cmd = mutableListOf("cargo", "ndk")
    cmd.addAll(abiArgs)
    cmd.addAll(listOf("--platform", "26", "-o", jniLibsDir.absolutePath, "build", "-p", "kybercall-ffi"))
    if (isRustRelease) cmd.add("--release")
    commandLine(cmd)

    doFirst {
        jniLibsDir.mkdirs()
        // Remove stale ABI folders not requested in this build so single-ABI APKs stay pure
        jniLibsDir.listFiles()?.filter { it.isDirectory && it.name !in abisList }?.forEach {
            it.deleteRecursively()
        }
        if (System.getenv("ANDROID_NDK_HOME").isNullOrBlank()) {
            environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
        }
    }

    doLast {
        val prebuiltDir = android.ndkDirectory.resolve("toolchains/llvm/prebuilt")
        val llvmStrip = prebuiltDir.listFiles()
            ?.filter { it.isDirectory }
            ?.flatMap { hostDir ->
                listOf(
                    hostDir.resolve("bin/llvm-strip.exe"),
                    hostDir.resolve("bin/llvm-strip")
                )
            }
            ?.firstOrNull { it.exists() }

        jniLibsDir.listFiles()?.filter { it.isDirectory }?.forEach { abiDir ->
            abiDir.listFiles()?.forEach { so ->
                if (so.extension == "so" && so.name != "libkybercall_ffi.so") {
                    so.delete()
                } else if (so.name == "libkybercall_ffi.so" && llvmStrip != null) {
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

val generateUniffiKotlin by tasks.registering(Exec::class) {
    group = "rust"
    description = "Generate Kotlin bindings directly from the unstripped cross-compiled Android .so (works on Windows/macOS/Linux)"
    dependsOn(buildRustAndroid)
    workingDir = rustWorkspaceDir
    val outDir = generatedUniffiDir.get().asFile
    val profileDir = if (isRustRelease) "release" else "debug"
    val firstTriple = abiToRustTriple(abisList.first())
    val unstrippedAndroidSo = rustWorkspaceDir.resolve("target/$firstTriple/$profileDir/libkybercall_ffi.so")
    doFirst { outDir.mkdirs() }
    commandLine(
        "cargo", "run", "-p", "uniffi-bindgen-cli", "--",
        "generate",
        "--library", unstrippedAndroidSo.absolutePath,
        "--language", "kotlin",
        "--out-dir", outDir.absolutePath
    )
}

val syncLegalAssets by tasks.registering(Sync::class) {
    group = "resources"
    description = "Bundle root Privacy Policy, Terms of Use, Values, and Security Policy markdown files as offline Android assets"
    from(repoRootDir) {
        include("PRIVACY_POLICY.md", "TERMS_OF_USE.md", "VALUES.md", "SECURITY.md")
    }
    into(generatedLegalAssetsDir.map { it.dir("legal") })
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(syncLegalAssets)
}

val skipRustBuild = (findProperty("kybercall.skipRustBuild") as String?) == "true"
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
    implementation(libs.biometric)
    implementation(libs.fragment.ktx)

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
