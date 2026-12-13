@file:Suppress("UnstableApiUsage")

plugins {
    id("com.android.application")
    id("kotlin-android")
    id("com.google.devtools.ksp")
    id("kotlin-parcelize")
}

setupApp()

// Pass the production-config export directory into the test worker explicitly.
val exportScriptHostLibraryDir = providers.gradleProperty("exportScriptHostLibraryDir")
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    System.getenv("NEKOPRO_FIXTURE_DIR")?.let {
        systemProperty("NEKOPRO_FIXTURE_DIR", it)
    }
    exportScriptHostLibraryDir.orNull?.let {
        systemProperty("group.export.testNativeScript", "true")
        systemProperty("java.library.path", it)
    }
}

android {
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/export-conversion/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
    defaultConfig {
        testInstrumentationRunner = if (providers.gradleProperty("foregroundCrashProbe").orNull == "true")
            "io.nekohasekai.sagernet.utils.ForegroundCrashProbe"
        else
            "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }
    ksp {
        arg("room.incremental", "true")
        arg("room.schemaLocation", "$projectDir/schemas")
    }
    bundle {
        language {
            enableSplit = false
        }
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
        aidl = true
    }
    namespace = "io.nekohasekai.sagernet"
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
    androidResources {
        generateLocaleConfig = true
    }
}

dependencies {

    implementation(fileTree("libs"))

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.recyclerview:recyclerview:1.3.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.navigation:navigation-fragment-ktx:2.8.5")
    implementation("androidx.navigation:navigation-ui-ktx:2.8.5")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.work:work-multiprocess:2.10.0")

    implementation("com.google.android.material:material:1.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    implementation("com.github.jenly1314:zxing-lite:2.1.1")
    implementation("com.blacksquircle.ui:editorkit:2.6.0")
    implementation("io.github.Rosemoe.sora-editor:editor:0.23.4")
    implementation("com.blacksquircle.ui:language-base:2.6.0")
    implementation("com.blacksquircle.ui:language-json:2.6.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okio:okio:3.6.0")
    implementation("org.yaml:snakeyaml:2.2")
    implementation("com.github.daniel-stoneuk:material-about-library:3.2.0-rc01")
    implementation("com.jakewharton:process-phoenix:2.1.2")
    implementation("com.esotericsoftware:kryo:5.2.1")
    implementation("com.google.guava:guava:31.0.1-android")
    implementation("org.ini4j:ini4j:0.5.4")

    implementation("com.simplecityapps:recyclerview-fastscroll:2.0.1") {
        exclude(group = "androidx.recyclerview")
        exclude(group = "androidx.appcompat")
    }

    implementation("androidx.room:room-runtime:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("androidx.room:room-testing:2.6.1")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}

// ── geoip/geosite assets 自动补齐 ──
// libcore extractAssets 需要 app/src/main/assets/sing-box/{geoip,geosite}.db.xz + version.txt。
// 该目录被 .gitignore 排除（产物大），构建时如缺失则自动执行 buildScript/lib/assets.sh 下载。
tasks.register<Exec>("ensureGeoAssets") {
    val assetsDir = file("src/main/assets/sing-box")
    onlyIf { !assetsDir.resolve("geoip.db.xz").exists() || !assetsDir.resolve("geosite.db.xz").exists() }
    workingDir = rootProject.projectDir
    commandLine("bash", "buildScript/lib/assets.sh")
}
tasks.named("preBuild") {
    dependsOn("ensureGeoAssets")
}
// Generate the in-window reveal at 25 ms steps, retaining the duration/25 - 1 index.
// This resource animates only content, never the activity surface.
abstract class GeneratePageWindowAnimations : DefaultTask() {
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val templates: ConfigurableFileCollection

    @get:org.gradle.api.tasks.Input
    abstract val timings: ListProperty<Int>

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        val anim = output.resolve("anim").apply { mkdirs() }
        val values = output.resolve("values").apply { mkdirs() }
        val arrays = buildString {
            appendLine("<resources>")
            for (template in templates.files.sortedBy { it.name }) {
                val source = template.readText()
                val defaultMs = 375
                val duration = Regex("android:duration=\"(\\d+)\"")
                val direction = template.nameWithoutExtension.substringAfterLast('_')
                appendLine("    <array name=\"ui_page_${direction}_animations\">")
                for (ms in timings.get()) {
                    val name = if (ms == defaultMs) template.nameWithoutExtension else "ui_page_${direction}_${ms}ms"
                    if (ms != defaultMs) {
                        anim.resolve("$name.xml").writeText(duration.replace(source) { match ->
                            "android:duration=\"${match.groupValues[1].toInt() * ms / defaultMs}\""
                        })
                    }
                    appendLine("        <item>@anim/$name</item>")
                }
                appendLine("    </array>")
            }
            appendLine("</resources>")
        }
        values.resolve("page_window_animations.xml").writeText(arrays)
    }
}

val generatePageWindowAnimations = tasks.register<GeneratePageWindowAnimations>("generatePageWindowAnimations") {
    templates.from("src/main/res/anim/ui_page_content_enter.xml")
    timings.set((25..1000 step 25).toList())
    outputDirectory.set(layout.buildDirectory.dir("generated/res/pageWindowAnimations"))
}
androidComponents.onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(generatePageWindowAnimations, GeneratePageWindowAnimations::outputDirectory)
}
