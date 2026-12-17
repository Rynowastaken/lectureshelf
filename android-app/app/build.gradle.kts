import org.gradle.api.GradleException
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val allowDebugSigning = (findProperty("allowDebugSigning") as? String)
    ?.equals("true", ignoreCase = true) == true
val includeX86_64 = (findProperty("includeX86_64") as? String)
    ?.equals("true", ignoreCase = true) == true

val keystorePath = System.getenv("KEYSTORE_PATH")
val keystorePassword = System.getenv("KEYSTORE_PASSWORD")
val keyAliasValue = System.getenv("KEY_ALIAS")
val keyPasswordValue = System.getenv("KEY_PASSWORD")
val hasCompleteSigningConfig = !keystorePath.isNullOrBlank() &&
    !keystorePassword.isNullOrBlank() &&
    !keyAliasValue.isNullOrBlank() &&
    !keyPasswordValue.isNullOrBlank() &&
    File(keystorePath).isFile

android {
    namespace = "com.ryno.classrecorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ryno.classrecorder"
        minSdk = 29
        targetSdk = 35
        versionCode = 10
        versionName = "0.3.7"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasCompleteSigningConfig) {
            create("release") {
                storeFile = File(keystorePath!!)
                storePassword = keystorePassword!!
                keyAlias = keyAliasValue!!
                keyPassword = keyPasswordValue!!
            }
        }
    }

    flavorDimensions += "channel"
    productFlavors {
        create("classrecorder") {
            dimension = "channel"
            isDefault = true
        }
        create("classrecorderTest") {
            dimension = "channel"
            applicationIdSuffix = ".uitest"
            versionNameSuffix = "-uitest"
            resValue("string", "app_name", "LectureShelf UI Test")
        }
    }

    buildTypes {
        debug {
            ndk {
                abiFilters += "x86_64"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (includeX86_64) {
                ndk {
                    abiFilters += "x86_64"
                }
            }
            signingConfig = signingConfigs.findByName("release")
                ?: if (allowDebugSigning) signingConfigs.getByName("debug") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    lint {
        // Workaround for androidx.lifecycle 2.8.x NonNullableMutableLiveDataDetector K2 UAST binary mismatch on AGP 8.7.x
        disable += "NullSafeMutableLiveData"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.version",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json"
            )
            pickFirsts += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }
}

gradle.taskGraph.whenReady {
    val runningReleaseTask = allTasks.any { task ->
        task.project == project && task.name.contains("Release", ignoreCase = true)
    }
    if (runningReleaseTask && !hasCompleteSigningConfig && !allowDebugSigning) {
        val missing = buildList {
            if (keystorePath.isNullOrBlank()) {
                add("KEYSTORE_PATH")
            } else if (!File(keystorePath).isFile) {
                add("KEYSTORE_PATH (file not found: $keystorePath)")
            }
            if (keystorePassword.isNullOrBlank()) add("KEYSTORE_PASSWORD")
            if (keyAliasValue.isNullOrBlank()) add("KEY_ALIAS")
            if (keyPasswordValue.isNullOrBlank()) add("KEY_PASSWORD")
        }
        throw GradleException(
            "Release build requires complete signing configuration (${missing.joinToString(", ")}). " +
                "Set KEYSTORE_PATH, KEYSTORE_PASSWORD, KEY_ALIAS, and KEY_PASSWORD, " +
                "or pass -PallowDebugSigning=true for a locally debug-signed release build."
        )
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2025.09.01"))
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
