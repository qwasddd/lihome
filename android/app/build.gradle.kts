plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Only ARM32 and ARM64 native libraries are supported / shipped.
// Keep this list as the single source of truth for both abiFilters and buildRust.
val supportedAbis = listOf("arm64-v8a", "armeabi-v7a")

android {
    namespace = "com.lxg.lihome"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.lxg.lihome"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            // Matches the ABIs produced by :app:buildRust; strips any transitive x86/x86_64 .so.
            abiFilters.clear()
            abiFilters.addAll(supportedAbis)
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main").jniLibs.srcDirs("src/main/jniLibs")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Debug-only self-instrumentation (DeviceVerifyTest) so on-device verification
    // runs through `am instrument` on the already-installed debug app package.
    debugImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.test:core:1.6.1")
    debugImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

// Requires cargo-ndk: cargo install cargo-ndk
val rustRoot = rootProject.projectDir.parentFile!!
val jniLibsDir = layout.projectDirectory.dir("src/main/jniLibs")
tasks.register<Exec>("buildRust") {
    workingDir = rustRoot
    inputs.dir(rustRoot.resolve("src"))
    inputs.files(rustRoot.resolve("Cargo.toml"), rustRoot.resolve("Cargo.lock"))
    outputs.dir(jniLibsDir.asFile)
    commandLine(
        "cargo", "ndk",
        *supportedAbis.flatMap { listOf("-t", it) }.toTypedArray(),
        "-o", jniLibsDir.asFile.absolutePath,
        "build", "--release",
        "--features", "jni,sqlite",
    )
}

// Ensure the two ARM .so files are always built before packaging any APK/AAB.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(tasks.named("buildRust"))
}
