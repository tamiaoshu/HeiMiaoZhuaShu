import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import java.awt.RenderingHints

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// 本地更新仅针对已确认架构的手机。正常构建仍提供可独立离线使用的通用包。
val compact = providers.gradleProperty("compactArm64").orNull == "true"
// 第二台手机可能仍用内置模型的旧包。通用离线版保留全部 ABI 和模型，共用资源优化。
val optimized = compact || providers.gradleProperty("optimizedOffline").orNull == "true"
val speechAssets = layout.buildDirectory.dir("generated/speechAssets")
android {
    namespace = "local.wearshifter.androidmouse"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "local.wearshifter.androidmouse"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "local.wearshifter.androidmouse.SpeechVerification"
        versionCode = 43
        versionName = "1.15.1"
        buildConfigField("boolean", "EXTERNAL_SPEECH", compact.toString())
        buildConfigField("boolean", "COMPACT_ART", optimized.toString())
        if (compact) ndk { abiFilters += "arm64-v8a" }
    }
    if (optimized) {
        sourceSets["main"].res.setSrcDirs(listOf(layout.buildDirectory.dir("generated/compactRes")))
        // Kotlin 调用 JNI 接口。独立 C 和 C++ 的封装库没有被 JNI 引用。
        packaging.jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        testBuildType = "release"
        buildTypes.getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "compact.pro")
            // 本机既有安装使用此证书，只有显式选择本机更新时才沿用。
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    sourceSets["main"].assets.srcDir(speechAssets)
    if (compact && rootProject.file(".remote-photos").isDirectory) {
        sourceSets["main"].assets.srcDir(rootProject.file(".remote-photos"))
    }
    sourceSets["androidTest"].assets.srcDir(rootProject.file(".speech/test"))
    androidResources.noCompress += "onnx"
    androidResources.noCompress += "irpack"
    androidResources.noCompress += "tflite"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}
if (optimized) {
    // APK 只打包实际使用的图集格和原本由手机半采样解码的尺寸。源素材仍供各平台共用。
    val compileArt by tasks.registering(Sync::class) {
        val res = file("src/main/res")
        val out = layout.buildDirectory.dir("generated/compactRes")
        from(res) { exclude("raw/companion_atlas.png", "raw/cheese_mouse.png") }
        inputs.files(res.resolve("raw/companion_atlas.png"), res.resolve("raw/cheese_mouse.png"))
        into(out)
        doLast {
            val raw = out.get().asFile.resolve("raw").apply { mkdirs() }
            val atlas = ImageIO.read(res.resolve("raw/companion_atlas.png"))
            val w = atlas.width / 2
            val h = atlas.height / 2
            ImageIO.write(atlas.getSubimage(w, h, w, h), "png", raw.resolve("companion_atlas.png"))
            val mouse = ImageIO.read(res.resolve("raw/cheese_mouse.png"))
            val scaled = BufferedImage(mouse.width / 2, mouse.height / 2, BufferedImage.TYPE_INT_ARGB)
            val g = scaled.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(mouse, 0, 0, scaled.width, scaled.height, null)
            } finally { g.dispose() }
            ImageIO.write(scaled, "png", raw.resolve("cheese_mouse.png"))
        }
    }
    tasks.named("preBuild") { dependsOn(compileArt) }
}
val prepareSpeech by tasks.registering(Exec::class) {
    commandLine("bash", rootProject.file("scripts/prepare-speech.sh"))
}
val syncSpeech by tasks.registering(Sync::class) {
    dependsOn(prepareSpeech)
    from(rootProject.file(".speech/assets"))
    if (compact) exclude("asr/model.int8.onnx")
    into(speechAssets)
}
tasks.named("preBuild") { dependsOn(syncSpeech) }
val prepareSpeechSample by tasks.registering(Exec::class) {
    dependsOn(prepareSpeech)
    commandLine("bash", rootProject.file("scripts/prepare-speech.sh"), "--test")
}
tasks.matching { it.name.endsWith("AndroidTestAssets") && it.name.startsWith("merge") }.configureEach {
    dependsOn(prepareSpeechSample)
}
dependencies {
    implementation(files(rootProject.file(".speech/sherpa-onnx-1.12.23.aar")).builtBy(prepareSpeech))
    implementation(project(":core"))
    // 内置中英文识别模型，首次拍照无需下载模型或安装 Google 服务。
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.ai.edge.litert:litert:1.4.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.15.0")
}
