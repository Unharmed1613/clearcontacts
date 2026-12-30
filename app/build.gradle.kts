import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Machine-specific settings: SDK path, where the signing key and the Play bundles live.
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "eu.clearcontacts.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "eu.clearcontacts.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // App signing key for the Play bundle. Key and password are kept outside the repo:
        // appSigning.keystoreProperties in local.properties names the file with storeFile
        // (relative to that file), passwords and alias. Without that entry release builds stay
        // unsigned and copyReleaseBundle fails.
        val releaseProps = localProperties.getProperty("appSigning.keystoreProperties")?.let { file(it) }
        if (releaseProps != null && releaseProps.exists()) {
            val p = Properties()
            releaseProps.inputStream().use { p.load(it) }
            create("release") {
                storeFile = releaseProps.resolveSibling(p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
            // Own package id, so the debug build installs next to a store version.
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The release build as it is, but to be installed next to every other one: only for checking what minifying does.
        create("check") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".check"
            matchingFallbacks += "release"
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

    androidResources { generateLocaleConfig = true }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ez.vcard) {
        // Only needed for vCards as HTML and JSON.
        exclude(group = "org.jsoup")
        exclude(group = "org.freemarker")
        exclude(group = "com.fasterxml.jackson.core")
    }

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // The JVM, unlike Android, does not load ez-vcard's VCard without the exception that it catches from there.
    testRuntimeOnly(libs.freemarker)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.coroutines.test)
}

// LibrariesTest compares what the release build is made of with the licenses that the app shows.
tasks.withType<Test>().configureEach {
    val modules = configurations.named("releaseRuntimeClasspath").map { classpath ->
        classpath.incoming.resolutionResult.allDependencies
            .mapNotNull { (it as? ResolvedDependencyResult)?.selected?.id as? ModuleComponentIdentifier }
            .map { "${it.group}:${it.module}" }.distinct().sorted().joinToString(",")
    }
    inputs.property("releaseModules", modules)
    jvmArgumentProviders.add { listOf("-DreleaseModules=${modules.get()}") }
}

// Copy the Play Store app bundle to playStore.bundleDir from local.properties, else to apk/,
// named with version name and code (clearcontacts-1.2-3.aab).
val copyReleaseBundle = tasks.register<Copy>("copyReleaseBundle") {
    // Look into the file itself: an unsigned bundle of an earlier run may still lie there.
    doFirst {
        source.files.forEach { bundle ->
            val signed = ZipFile(bundle).use { zip ->
                zip.entries().asSequence().any { it.name.matches(Regex("META-INF/[^/]+\\.(RSA|EC|DSA)")) }
            }
            if (!signed) throw GradleException("Release bundle is unsigned: set appSigning.keystoreProperties")
        }
    }
    from(layout.buildDirectory.dir("outputs/bundle/release")) { include("*.aab") }
    into(localProperties.getProperty("playStore.bundleDir")?.let { file(it) } ?: rootProject.file("apk"))
    rename { "clearcontacts-${android.defaultConfig.versionName}-${android.defaultConfig.versionCode}.aab" }
}
tasks.matching { it.name == "bundleRelease" }.configureEach { finalizedBy(copyReleaseBundle) }
