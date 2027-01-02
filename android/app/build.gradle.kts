import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose)
    alias(libs.plugins.roborazzi)
}

// Release signing comes from CI secrets (upload key); without them release builds use the debug key
// so that anyone can build and test the release variant.
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_PATH")

// Ondo's diagnostics relay (docs/DIAGNOSTICS.md), from the environment at build time and never written here; without it
// the build has no Live diagnostics in Settings. The error does not repeat the value.
val diagnosticsRelay: String = System.getenv("ONDO_DIAGNOSTICS_RELAY").orEmpty().trim().trimEnd('/')
require(diagnosticsRelay.isEmpty() || Regex("https://[A-Za-z0-9.-]+").matches(diagnosticsRelay)) {
    "ONDO_DIAGNOSTICS_RELAY is an https:// address with a host only (docs/DIAGNOSTICS.md)"
}

android {
    namespace = "com.markedoe.ondo"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "com.markedoe.ondo"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = (System.getenv("ANDROID_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("ANDROID_VERSION_NAME") ?: "2.4.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DIAGNOSTICS_RELAY", "\"$diagnosticsRelay\"")
    }

    androidResources {
        localeFilters += listOf("en", "fr", "es", "pt", "zh-rCN", "ar", "hi")
    }

    signingConfigs {
        if (keystorePath != null) {
            create("upload") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (keystorePath != null) "upload" else "debug")
        }
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.fromTarget("17")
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperties["robolectric.pixelCopyRenderMode"] = "hardware"
            }
        }
    }

    lint {
        // Errors fail the build; the whole report (warnings too) is printed in the CI log.
        abortOnError = true
        textReport = true
        textOutput = File("stdout") // a relative "stdout" is the console; file("stdout") wrote android/app/stdout
    }

    packaging.resources {
        excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

// The store listing's screenshots (not committed). The reference screenshots, committed, are in src/test/snapshots:
// their paths, size and tolerance are the tests' own (screenshots/Baselines.kt).
roborazzi {
    outputDir.set(file("src/test/screenshots"))
}

// Robolectric's Android (android-all-instrumented), one jar per SDK level the tests run on (robolectric.properties,
// @Config(sdk = ...)), with the version Robolectric's DefaultSdkProvider gives that level. Gradle downloads them, with
// its retries and its cache; the tests read the copy below offline instead of fetching from Maven Central at run time,
// where a 429 failed the whole run (test_robolectric_offline.py checks the list against the tests).
val robolectricRuntime by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
val robolectricJars by tasks.registering(Sync::class) {
    from(robolectricRuntime)
    into(layout.buildDirectory.dir("robolectric-jars"))
}

dependencies {
    implementation(libs.ondo.core)

    robolectricRuntime("org.robolectric:android-all-instrumented:15-robolectric-14663667-2-i7") // SDK 35

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    testImplementation(composeBom)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.tracing)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.tv.material)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.google.billing)
    implementation(libs.google.play.review)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.rule)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
}

// CI splits the app's tests over two runners (android.yml): `-Pondo.testPart=listed` runs only the test classes of
// test-parts.txt (the longest ones), `-Pondo.testPart=rest` every other one; without it, all of them. Each class is in
// exactly one part, whatever is added later: a new class goes to "rest".
val testPart: String? = providers.gradleProperty("ondo.testPart").orNull
val testPartListed: List<String> = providers.fileContents(layout.projectDirectory.file("test-parts.txt")).asText.get()
    .lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
require(testPart == null || testPart == "listed" || testPart == "rest") { "ondo.testPart is listed or rest, not $testPart" }

// Failed tests are printed with their full message and stack trace (CI logs).
tasks.withType<Test>().configureEach {
    if (testPart != null && name != "coldStartTest") filter {
        if (testPart == "listed") testPartListed.forEach { includeTestsMatching(it) } else testPartListed.forEach { excludeTestsMatching(it) }
    }
    // Robolectric tests run one class after another in a JVM: two JVMs side by side use the runner's cores.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    // The cold start's timing runs on its own (coldStartTest below): the other tests keep Gradle's default heap, which
    // their timings and memory budgets were made with.
    if (name != "coldStartTest") filter { excludeTestsMatching("*ColdStartTimingTest") }
    // The shared fixtures the tests read by path (the store screenshots' demo catalogue in fixtures/showcase, the sync
    // keys in fixtures/sync…): a change there runs them again rather than restoring them from the build cache.
    inputs.dir(rootProject.file("../fixtures"))
        .withPropertyName("fixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The app's own sources, manifest, resources and assets, which some tests read as files (src/main/...).
    inputs.dir(layout.projectDirectory.dir("src/main"))
        .withPropertyName("mainSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The reference screenshots verifyRoborazziDebug compares with (docs/ANDROID.md): new ones compare again.
    inputs.files(fileTree("src/test/snapshots"))
        .withPropertyName("screenshotReferences")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // A test over its time (HangGuard, 120 s) fails with every thread's stack in the log and in
    // build/reports/tests/hang-guard; whatever else hangs, Gradle stops the tests before the CI job's 45 minutes.
    systemProperty("ondo.hangGuard.dir", "build/reports/tests/hang-guard")
    // Robolectric's Android from robolectricJars, never from the network (relative to the project dir, the tests'
    // working directory). Every Test task: testDebugUnitTest, testReleaseUnitTest, coldStartTest.
    inputs.files(robolectricJars)
        .withPropertyName("robolectricJars")
        .withPathSensitivity(PathSensitivity.NAME_ONLY)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", "build/robolectric-jars")
    timeout.set(Duration.ofMinutes(30))
    testLogging {
        // Each test named as it starts and ends in the log: one that never ends shows by name.
        events("started", "passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = true
    }
}

// A cold start on a large panel's catalogue (100,000 movies, ColdStartTimingTest), timed in a test JVM of its own with
// the heap that catalogue needs (`./gradlew :app:coldStartTest`; CI runs it after the unit tests).
val coldStartTest by tasks.registering(Test::class) {
    description = "Times a cold start on a 100,000-movie catalogue (ColdStartTimingTest) in a 2 GB heap."
    group = "verification"
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    useJUnit()
    filter { includeTestsMatching("*ColdStartTimingTest") }
    maxHeapSize = "2g"
    // Its time targets hold in the night's run only (ONDO_COLDSTART_STRICT, android.yml); otherwise four times them.
    systemProperty("ondo.coldStart.strict", System.getenv("ONDO_COLDSTART_STRICT") ?: "false")
    // Timed alone: after the other tests, never beside their Robolectric JVMs. With the configuration cache Gradle runs
    // a project's tasks side by side, and the unit tests' forks then took the cores the cold start is timed on.
    mustRunAfter(tasks.withType<Test>().matching { it.name != "coldStartTest" })
}
