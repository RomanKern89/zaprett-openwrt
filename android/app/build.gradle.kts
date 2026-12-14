import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersionName = providers.gradleProperty("zaprett.versionName").get()
// versionCode follows the version: MAJOR*10000 + MINOR*100 + PATCH (0.1.0 -> 100), so a newer
// version can never get a smaller code. The in-app updater compares both.
val appVersionCode = Regex("""^(\d+)\.(\d+)\.(\d+)""").find(appVersionName)?.destructured
    ?.let { (ma, mi, pa) -> ma.toInt() * 10000 + mi.toInt() * 100 + pa.toInt() }
    ?: error("zaprett.versionName must start with MAJOR.MINOR.PATCH: $appVersionName")

// Release signing: path and passwords come from the environment or from a properties file outside
// the repository (ZAPRETT_SIGNING_PROPERTIES). Without them the release build is left unsigned.
val signingProps = Properties().apply {
    System.getenv("ZAPRETT_SIGNING_PROPERTIES")?.let { path ->
        val f = file(path)
        if (f.isFile) FileInputStream(f).use { load(it) }
    }
}
fun signingValue(key: String, env: String): String? = System.getenv(env) ?: signingProps.getProperty(key)

val generatedRoot = layout.buildDirectory.dir("generated/zaprett")
val repoRoot = rootProject.projectDir.parentFile

android {
    namespace = "io.github.romankern89.zaprett"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "io.github.romankern89.zaprett"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        }
        externalNativeBuild {
            ndkBuild {
                targets += "hev-socks5-tunnel"
                arguments += listOf("APP_PLATFORM=android-24")
            }
        }
        buildConfigField("String", "UPDATE_REPO", "\"RomanKern89/zaprett-openwrt\"")
    }

    signingConfigs {
        create("release") {
            val store = signingValue("storeFile", "ZAPRETT_KEYSTORE")
            if (store != null) {
                storeFile = file(store)
                storePassword = signingValue("storePassword", "ZAPRETT_KEYSTORE_PASS")
                keyAlias = signingValue("keyAlias", "ZAPRETT_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "ZAPRETT_KEY_PASS")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val cfg = signingConfigs.getByName("release")
            if (cfg.storeFile != null) signingConfig = cfg
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/jni/Android.mk")
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(generatedRoot.map { it.dir("jniLibs") })
            assets.srcDir(generatedRoot.map { it.dir("assets") })
        }
    }

    packaging {
        // tpws is an executable packaged as lib/<abi>/libtpws.so: it must be extracted to
        // nativeLibraryDir, the only place an app may execute files from.
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += listOf("MissingTranslation", "ExtraTranslation")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// zapret tpws engine, built from third_party/zapret with the NDK (patched for the UDP relay).
val buildTpws by tasks.registering(Exec::class) {
    val out = generatedRoot.get().dir("jniLibs").asFile
    val script = rootProject.file("native/build_tpws.py")
    val patch = rootProject.file("native/patch_tpws.py")
    inputs.dir(rootProject.file("third_party/zapret/tpws"))
    inputs.files(script, patch)
    outputs.dir(out)
    val python = System.getenv("PYTHON") ?: "python"
    val ndkDir = android.ndkDirectory.absolutePath
    commandLine(
        python, "-c",
        "import subprocess,sys;" +
            "sys.exit(subprocess.call([sys.executable, r'${patch.absolutePath}']) or " +
            "subprocess.call([sys.executable, r'${script.absolutePath}', r'${out.absolutePath}', '--ndk', r'$ndkDir']))",
    )
}

// Strategies, lists and service presets come from the router package bundle (single source of truth).
val prepareBundle by tasks.registering(Sync::class) {
    val bundle = File(repoRoot, "packages/zaprett/files/usr/share/zaprett")
    from(File(bundle, "presets.json")) { into("bundle") }
    from(File(bundle, "bundle/files/lists")) { into("bundle/lists") }
    into(generatedRoot.map { it.dir("assets") })
}

tasks.named("preBuild") { dependsOn(buildTpws, prepareBundle) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-process:2.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
