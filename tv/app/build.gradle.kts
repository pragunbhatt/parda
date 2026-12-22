import java.util.Properties

val version = file("../../VERSION").readText().trim()

// The release key is never part of this project. PARDA_SIGNING, or parda.signing in tv/local.properties, says where its
// signing.properties is. Without it the app gets Android's test key: fine on your own TV, but it can't update a TV that
// has the official app.
val signing = Properties().apply {
    val local = Properties().apply { file("../local.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }
    val place = System.getenv("PARDA_SIGNING") ?: local.getProperty("parda.signing")
    place?.let(::file)?.takeIf { it.exists() }?.inputStream()?.use(::load)
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "local.parda.tv"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }
    defaultConfig {
        applicationId = "io.github.pragunbhatt.parda"
        minSdk = 24
        targetSdk = 36
        versionCode = version.split(".").fold(0) { code, part -> code * 100 + part.toInt() } // 0.3.0 is 300
        versionName = version
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true }
    if (signing.isNotEmpty()) {
        signingConfigs.create("official") {
            storeFile = file(signing.getProperty("file"))
            storePassword = signing.getProperty("password")
            keyAlias = signing.getProperty("alias")
            keyPassword = signing.getProperty("password")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (signing.isEmpty) "debug" else "official")
        }
        // Installs beside the real app, for trying things out.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Leaves out a list of libraries that only Google Play can read.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    lint { checkReleaseBuilds = false }
}

/** Puts the licence texts inside the app, so every copy of it carries them. */
abstract class Licences : DefaultTask() {
    @get:InputFiles
    abstract val texts: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun copy() {
        files.sync {
            from(texts)
            into(output.dir("licences"))
            rename("^LICENSE$", "GPL-3.0.txt")
        }
    }
}

val licences = tasks.register<Licences>("licences") {
    texts.from("../../LICENSE", "../../THIRD-PARTY.md", "../../licences/Apache-2.0.txt", "../../licences/OFL-1.1.txt")
}

androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(licences, Licences::output) }
}

dependencies {
    val media3 = "1.11.1"
    implementation(platform("androidx.compose:compose-bom:2026.03.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("io.github.anilbeesetti:nextlib-media3ext:1.11.1-0.19.0")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
}
