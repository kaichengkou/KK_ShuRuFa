import java.security.MessageDigest
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ABIs to build native code for. Default: the phone (arm64) only; pass -PbuildAbi=all for every ABI.
val abis = (findProperty("buildAbi") as String?)?.let {
    if (it == "all") listOf("arm64-v8a", "armeabi-v7a", "x86_64") else it.split(",")
} ?: listOf("arm64-v8a")

android {
    namespace = "com.kk.shurufa"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.kk.shurufa"
        minSdk = 26
        targetSdk = 35
        versionCode = 104
        versionName = "0.37.0"
        ndk { abiFilters += abis }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release") }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        // A fixed debug key checked into the repo keeps CI builds installable over each other.
        getByName("debug") {
            storeFile = rootProject.file("keys/debug.p12")
            storePassword = "kkshurufa"
            keyAlias = "kk"
            keyPassword = "kkshurufa"
        }
        // A private release key, when the build is given one (CI secrets: KK_KEYSTORE is the path to
        // the .p12, KK_KEYSTORE_PASSWORD, KK_KEY_ALIAS, KK_KEY_PASSWORD). The key in the repo is
        // public: anyone can sign an APK with it that installs over this keyboard as an update.
        val releaseStore = System.getenv("KK_KEYSTORE")?.takeIf { it.isNotBlank() && file(it).isFile }
        if (releaseStore != null) create("release") {
            storeFile = file(releaseStore)
            storePassword = System.getenv("KK_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KK_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "kk"
            keyPassword = System.getenv("KK_KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: System.getenv("KK_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/rimeAssets"))
    packaging {
        jniLibs { useLegacyPackaging = true; excludes += "**/libkk_whisper.so" }
        // GraalVM native-image metadata from the Claude SDK: unused on Android
        resources { excludes += listOf("META-INF/native-image/**") }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    // Map the rescue index directly. Rime deploys the grammar before it is read.
    androidResources { noCompress += listOf("kki") }
}

// Copy the Rime schema and dictionaries (rime-ice) into the APK assets.
val prepareRimeData by tasks.registering(Sync::class) {
    from(rootProject.file("rime-data/rime-ice")) {
        include("*.yaml", "custom_phrase.txt", "cn_dicts/**", "en_dicts/**", "opencc/**", "lua/**", "rime.lua")
        exclude("cn_dicts/41448.dict.yaml")
        exclude("*.custom.yaml", "squirrel.yaml", "weasel.yaml")
        into("rime")
    }
    from(rootProject.file("rime-data/overlay")) { into("rime") }
    from(rootProject.file("rime-data/packs")) { into("rime") }
    // 语法模型 八股文 (librime-octagram, LGPL-3.0): bundled, so whole sentences and 上文感知 work
    // without a download; 万象 stays an optional one that replaces it
    from(rootProject.file("rime-data/octagram")) { include("zh-hans-t-essay-bgw.gram"); into("rime") }
    from(file("src/main/jni/librime/deps/opencc/data/dictionary")) {
        include("STCharacters.txt", "STPhrases.txt", "TSCharacters.txt", "TSPhrases.txt")
        into("rime/opencc")
    }
    into(layout.buildDirectory.dir("generated/rimeAssets"))
    // 词库清单: every file with a hash of its content, so an update copies (and Rime rebuilds)
    // only what really changed instead of redeploying everything
    doLast {
        val root = destinationDir.resolve("rime")
        val lines = root.walkTopDown().filter { it.isFile && it.name != "kk_manifest.txt" }.map { f ->
            val md = MessageDigest.getInstance("SHA-1")
            f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
            md.digest().joinToString("") { "%02x".format(it) } + "\t" + f.relativeTo(root).invariantSeparatorsPath
        }.sorted().toList()
        root.resolve("kk_manifest.txt").writeText(lines.joinToString("\n", postfix = "\n"))
    }
}
// Word-association index (联想, from rime-ice and the 八股文 grammar model; needs numpy) and the
// pinyin tone table (拼音模式), generated from the data sources.
val extraAssets = layout.buildDirectory.dir("generated/extraAssets")
val prepareExtraData by tasks.registering(Exec::class) {
    val out = extraAssets.get().asFile
    inputs.dir(rootProject.file("rime-data/rime-ice/cn_dicts"))
    inputs.file(rootProject.file("rime-data/pinyin-data/pinyin.txt"))
    inputs.file(rootProject.file("rime-data/octagram/zh-hans-t-essay-bgw.gram"))
    inputs.files(rootProject.file("scripts/gen_predict.py"), rootProject.file("scripts/octagram_ngrams.py"),
        rootProject.file("scripts/gen_tones.py"))
    outputs.dir(out)
    commandLine("sh", "-c",
        "mkdir -p '$out/data' && " +
        "python3 '${rootProject.file("scripts/gen_predict.py")}' '${rootProject.file("rime-data/rime-ice")}' '$out/data/predict_zh.txt' '${rootProject.file("rime-data/octagram/zh-hans-t-essay-bgw.gram")}' && " +
        "python3 '${rootProject.file("scripts/gen_tones.py")}' '${rootProject.file("rime-data/pinyin-data/pinyin.txt")}' '$out/data/pinyin_tones.txt'")
}
val rescueAssets = layout.buildDirectory.dir("generated/rescueAssets")
val prepareRescueData by tasks.registering(Exec::class) {
    val script = rootProject.file("scripts/gen_rescue.py")
    val source = rootProject.file("rime-data/rime-ice/cn_dicts")
    val out = rescueAssets.get().file("rescue.kki").asFile
    inputs.files(script, source.resolve("8105.dict.yaml"), source.resolve("base.dict.yaml"), source.resolve("ext.dict.yaml"))
    outputs.files(out, out.resolveSibling("pairs.kki"))
    doFirst { out.parentFile.mkdirs() }
    commandLine("python3", script, source, out)
}
android.sourceSets["main"].assets.srcDir(rescueAssets)
android.sourceSets["main"].assets.srcDir(extraAssets)
tasks.named("preBuild") { dependsOn(prepareRimeData, prepareExtraData, prepareRescueData) }

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // ExploreByTouchHelper: the drawn keys as TalkBack sees them
    implementation("androidx.customview:customview:1.1.0")
    implementation("org.snakeyaml:snakeyaml-engine:2.9")
    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    // 翻译: on-device ML Kit models (downloaded once per language)
    implementation("com.google.mlkit:translate:17.0.3")
    // 语音: SenseVoice and Silero VAD run on ONNX Runtime
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // AI 改写: the official Claude SDK, with the user's own API key
    implementation("com.anthropic:anthropic-java:3.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.6.1")
    // desktop ONNX Runtime, so the speech pipeline can be checked end to end on the build machine
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.22.0")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// Robolectric keeps Android sandboxes and model data alive between suites.
// Bound each worker's lifetime as in the offline test environment.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    maxHeapSize = "1200m"
    forkEvery = 8
}
