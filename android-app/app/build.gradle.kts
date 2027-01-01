import org.gradle.api.GradleException
import java.io.File
import java.util.Locale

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
        versionCode = 13
        versionName = "0.3.10"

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

val nativeLibFileName = "libclass_recorder_core.so"

androidComponents.onVariants { variant ->
    val variantName = variant.name
    val variantCap = variantName.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
    }

    val requiredAbis = linkedSetOf<String>().apply {
        addAll(android.defaultConfig.ndk.abiFilters)
        variant.productFlavors.forEach { (_, flavor) ->
            android.productFlavors.findByName(flavor)?.ndk?.abiFilters?.let { addAll(it) }
        }
        variant.buildType?.let { buildType ->
            android.buildTypes.findByName(buildType)?.ndk?.abiFilters?.let { addAll(it) }
        }
        if (android.splits.abi.isEnable) {
            addAll(android.splits.abiFilters)
        }
        if (isEmpty()) {
            add("arm64-v8a")
        }
    }.toList()

    val sourceSetNames = linkedSetOf("main").apply {
        variant.productFlavors.forEach { (_, flavor) -> add(flavor) }
        variant.flavorName?.takeIf { it.isNotBlank() }?.let { add(it) }
        variant.buildType?.takeIf { it.isNotBlank() }?.let { add(it) }
        add(variantName)
    }

    val conventionalJniLibDirs = sourceSetNames.map { setName ->
        File(projectDir, "src/$setName/jniLibs")
    }
    val jniLibsAllProvider = variant.sources.jniLibs?.all
    val mainJniLibsDir = File(projectDir, "src/main/jniLibs")
    val repoRootDir = rootProject.projectDir.parentFile ?: rootProject.projectDir

    val verifyNativeLibsTask = tasks.register("verify${variantCap}NativeLibs") {
        group = "verification"
        description = "Verifies $nativeLibFileName exists and is non-empty for all required ABIs of $variantName."
        mustRunAfter(tasks.matching { it.name == "clean" })
        // Always re-verify so deleting a .so or running incremental builds cannot bypass this check.
        outputs.upToDateWhen { false }

        doLast {
            val configuredDirs = jniLibsAllProvider?.orNull
                ?.flatten()
                ?.map { it.asFile }
                .orEmpty()
            val searchedDirs = (configuredDirs + conventionalJniLibDirs)
                .map { it.canonicalFile }
                .distinct()

            val missingAbis = mutableListOf<String>()
            val emptyAbis = mutableListOf<Pair<String, File>>()

            for (abi in requiredAbis) {
                val matchingFiles = searchedDirs
                    .map { dir -> File(dir, "$abi/$nativeLibFileName") }
                    .filter { it.isFile }

                if (matchingFiles.none { it.length() > 0L }) {
                    missingAbis += abi
                    matchingFiles.firstOrNull()?.let { emptyFile ->
                        emptyAbis += abi to emptyFile
                    }
                }
            }

            if (missingAbis.isNotEmpty()) {
                val expectedPaths = missingAbis.joinToString("\n") { abi ->
                    val expectedFile = File(mainJniLibsDir, "$abi/$nativeLibFileName")
                    val displayPath = runCatching { expectedFile.relativeTo(repoRootDir).path }
                        .getOrElse { expectedFile.path }
                    "  - $displayPath"
                }
                val searchedPaths = searchedDirs.joinToString("\n") { dir ->
                    val displayDir = runCatching { dir.relativeTo(repoRootDir).path }
                        .getOrElse { dir.path }
                    "  - $displayDir"
                }
                val emptyNote = if (emptyAbis.isNotEmpty()) {
                    val details = emptyAbis.joinToString(", ") { (abi, file) ->
                        val rel = runCatching { file.relativeTo(repoRootDir).path }.getOrElse { file.path }
                        "$abi ($rel is 0 bytes)"
                    }
                    "Empty (0-byte) native library file(s) found: $details\n"
                } else {
                    ""
                }
                val rebuildCommand = if ("x86_64" in requiredAbis) {
                    "./scripts/build-rust-android.sh --with-x86_64"
                } else {
                    "./scripts/build-rust-android.sh"
                }

                throw GradleException(
                    buildString {
                        appendLine("Missing required native library '$nativeLibFileName' for variant '$variantName'.")
                        appendLine("Missing ABI(s): ${missingAbis.joinToString(", ")}")
                        appendLine("Required ABI(s) for $variantName: ${requiredAbis.joinToString(", ")}")
                        if (emptyNote.isNotEmpty()) {
                            append(emptyNote)
                        }
                        appendLine("Expected path(s):")
                        appendLine(expectedPaths)
                        appendLine("Searched jniLibs directories for $variantName:")
                        appendLine(searchedPaths)
                        append("Rebuild the Rust native libraries before assembling or bundling:\n  $rebuildCommand")
                    }
                )
            }
        }
    }

    val packagingTaskNames = setOf(
        "merge${variantCap}JniLibFolders",
        "merge${variantCap}NativeLibs",
        "package${variantCap}",
        "package${variantCap}Bundle",
        "bundle${variantCap}",
        "assemble${variantCap}"
    )

    tasks.configureEach {
        if (name in packagingTaskNames) {
            dependsOn(verifyNativeLibsTask)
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
    // Bundled on-device Chinese (+ Latin) OCR; no model download or screenshot upload.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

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
