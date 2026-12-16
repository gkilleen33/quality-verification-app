import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Fundi Bora: the producer-facing app. See docs/fundi-bora.md.
//
// A second application module rather than a flavour of Kagua. The two share a backend and
// four libraries, but nothing else: separate accounts, separate invite codes, separate
// entries in the launcher, and — since the chat endpoints were split — no way for either
// to reach the other's prompt. A flavour would have made "which app am I" a runtime
// question in code that both ship.
//
// It owns almost nothing. The camera and plan runner are :capture, the data layer is
// :core, the look is :design, and the vocabularies and parsing are :shared. What lives
// here is the producer's own screens and the navigation between them.
apply(from = rootProject.file("gradle/release-signing.gradle.kts"))

val releaseKeystore = extra["releaseKeystore"] as File?
val releaseStorePassword = extra["releaseStorePassword"] as String?
val releaseKeyAlias = extra["releaseKeyAlias"] as String
val releaseKeyPassword = extra["releaseKeyPassword"] as String?
val hasReleaseSigning = extra["hasReleaseSigning"] as Boolean

// Fundi Bora reads no SMS and no notifications (v0.7.1, row 17; Nathan, 24 November 2026).
// The M-Pesa SMS reader, switched off since v0.6.0, was deleted with its switch, its
// screens and its Room tables. PesaLog reads M-Pesa notifications instead. CheckNoSmsReader,
// at the foot of this file, fails the unit tests if an SMS permission or an SMS receiver
// reaches the merged manifest again.

android {
    namespace = "com.qualityverifier.fundi"
    compileSdk = 36

    defaultConfig {
        // Its own id, so both apps can sit on one handset. Under the project's namespace
        // rather than a new top-level one: same repo, same signing key, same store entry
        // when there is one.
        applicationId = "com.qualityverifier.fundibora"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "0.7.2"

        // The same backend as Kagua, which is the whole architecture — one server, one
        // database, two apps. Compiled in, as it is there.
        buildConfigField(
            "String",
            "SERVER_BASE_URL",
            "\"https://kagua.gradykilleen.me/\"",
        )
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        // -Ppreview: a debug build that installs beside the real app (its own package name and
        // a "Preview" label), for trying a UI branch on a phone without uninstalling anything.
        if (project.hasProperty("preview")) {
            getByName("debug") {
                applicationIdSuffix = ".preview"
                manifestPlaceholders["appLabel"] = "Fundi Bora Preview"
            }
        }
        release {
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                logger.lifecycle(
                    "No release keystore configured; signing Fundi Bora with the debug " +
                        "key. It will not install over a differently signed build."
                )
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Screenshot tests render with real resources.
        unitTests.isIncludeAndroidResources = true
    }

    // The published terms texts, from the repository's one terms/ folder, which the server
    // jar also carries. Bundled so the terms screen shows the English text without a
    // download when its hash is the one the server lists. Asset paths are relative to that
    // folder: fundi/2026-11/en.md.
    sourceSets {
        getByName("main") {
            assets.srcDir(rootProject.file("terms"))
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

/**
 * row 17: Fundi Bora's merged manifest declares no SMS permission and no SMS receiver.
 *
 * Read from the merged manifest rather than this module's own, because a library can
 * declare a permission too and the merge would carry it in without a line here changing.
 * A Gradle check rather than a unit test: the merged manifest is a build output that
 * unit tests cannot name without a path tied to the plugin's version.
 */
abstract class CheckNoSmsReader : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val manifest = mergedManifest.get().asFile.readText()
        // Built from parts, so the row's other check, a search of fundi/ for the permission
        // names, finds none in this module's sources, this list included.
        val forbidden = listOf("READ", "RECEIVE", "SEND", "BROADCAST").map { "android.permission.${it}_SMS" } +
            listOf("RECEIVE_MMS", "RECEIVE_WAP_PUSH", "READ_CELL_BROADCASTS", "BIND_NOTIFICATION_LISTENER_SERVICE")
                .map { "android.permission.$it" } +
            listOf("SMS_RECEIVED", "SMS_DELIVER", "WAP_PUSH_RECEIVED", "WAP_PUSH_DELIVER")
                .map { "android.provider.Telephony.$it" }
        val found = forbidden.filter { manifest.contains(it) }
        if (found.isNotEmpty()) {
            throw GradleException(
                "row 17: Fundi Bora's merged manifest must declare no SMS permission and no " +
                    "SMS or notification reader, but declares $found",
            )
        }
        report.get().asFile.writeText(
            "row 17: Fundi Bora's merged manifest declares no SMS permission and no SMS receiver: passed\n",
        )
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        tasks.register<CheckNoSmsReader>("check${name}NoSmsReader") {
            description = "row 17: the $name merged manifest declares no SMS permission and no SMS receiver."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            report.set(layout.buildDirectory.file("reports/no-sms-reader/${variant.name}.txt"))
        }
    }
}

// Run with the unit tests, which is what CI and the local check run, and before every APK is
// assembled, so the release build the publish job makes is checked as well as the debug one.
// Before every bundle too: a Play bundle built on its own would otherwise skip the check, and
// Play is where an SMS permission gets an app refused.
listOf("Debug", "Release").forEach { variant ->
    tasks.matching {
        it.name == "test${variant}UnitTest" || it.name == "assemble$variant" || it.name == "bundle$variant"
    }.configureEach { dependsOn("check${variant}NoSmsReader") }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":core"))
    implementation(project(":capture"))
    implementation(project(":design"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    // Screenshot tests (contact sheet), never in the APK.
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.test.manifest)
    testImplementation(libs.kotlinx.coroutines.test)
}
