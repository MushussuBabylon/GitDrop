import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.security.KeyStore
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The name of the one private key inside a keystore, so keystore.properties does not have to spell it out.
// Returns null when the file is missing (the Android plugin reports that itself); stops with a clear
// message when the keystore cannot be opened or holds several keys (then keyAlias must be set).
fun soleKeyAlias(keystore: File, password: String): String? {
    if (!keystore.isFile) return null
    val store = try {
        KeyStore.getInstance(keystore, password.toCharArray())
    } catch (e: Exception) {
        throw GradleException(
            "Cannot open ${keystore.name}: is storePassword in keystore.properties correct? (${e.message})"
        )
    }
    val keys = store.aliases().toList().filter { store.isKeyEntry(it) }
    if (keys.size != 1) {
        throw GradleException(
            "${keystore.name} holds ${keys.size} private keys (${keys.joinToString()}): " +
                "add keyAlias=<the one to sign with> to keystore.properties"
        )
    }
    return keys.single()
}

android {
    namespace = "com.mushussubabylon.gitdropuploader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mushussubabylon.gitdropuploader"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    // Release signing details are kept OUT of version control.
    // Copy keystore.properties.example to keystore.properties and fill it in.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    // Only the keystore file and its password are required. keyAlias is found in the keystore, and
    // keyPassword is the keystore password, unless keystore.properties says otherwise.
    val hasReleaseKey = listOf("storeFile", "storePassword")
        .all { !keystoreProps.getProperty(it).isNullOrBlank() }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                val keystoreFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                val password = keystoreProps.getProperty("storePassword")
                storeFile = keystoreFile
                storePassword = password
                keyAlias = keystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() }
                    ?: soleKeyAlias(keystoreFile, password)
                keyPassword = keystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() }
                    ?: password
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinks the code and resources: smaller APK, faster install and start-up.
            // The app uses no reflection, so no extra keep rules are needed.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Without keystore.properties the release build is signed with the
            // debug key so the APK is still installable. Add keystore.properties
            // before publishing a build to other people.
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Lint is not needed to produce the APK; do not let a lint finding stop a release build.
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// Kotlin 2.2 removed the old `kotlinOptions { jvmTarget = "17" }` block; this is its replacement.
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Only for the unit tests under app/src/test (run with: gradle testDebugUnitTest).
    // The app itself still has no dependencies at all.
    testImplementation("junit:junit:4.13.2")
}
