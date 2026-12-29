import groovy.json.JsonSlurper
import java.nio.file.Files
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Stages the tinyasr model packs selected for the current build into a
// generated assets directory: `ru` (1 model, default), `multi` (9 packs) or
// `all` (38 packs). The variant lists live in scripts/models.json; model files
// are downloaded into <root>/models by scripts/get-models.ps1.
abstract class PrepareModelAssetsTask : DefaultTask() {
    @get:Input
    abstract val modelSet: Property<String>

    @get:Input
    abstract val models: ListProperty<String>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val modelsRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun stage() {
        val ids = models.get()
        val root = modelsRoot.get().asFile
        val outDir = File(outputDir.get().asFile, "models")
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()
        val missing = ArrayList<String>()
        for (id in ids) {
            val src = File(root, "$id.tzf")
            if (!src.isFile || src.length() == 0L) {
                missing += src.absolutePath
                continue
            }
            val dst = File(outDir, "$id.tzf")
            try {
                Files.createLink(dst.toPath(), src.toPath())
            } catch (_: Exception) {
                src.copyTo(dst, overwrite = true)
            }
        }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Missing model files for '${modelSet.get()}' edition:\n  " + missing.joinToString("\n  ") +
                    "\nDownload them with scripts\\get-models.ps1 -Variant ${modelSet.get()} " +
                    "(or build with scripts\\build-${modelSet.get()}.ps1)."
            )
        }
        logger.lifecycle("Staged ${ids.size} model(s) for '${modelSet.get()}' edition: ${ids.joinToString(", ")}")
    }
}

val modelsRootDir = rootProject.layout.projectDirectory.dir("models")
val modelSetName = (project.findProperty("modelSet") as String? ?: "ru").trim().lowercase()
val catalog = JsonSlurper().parse(rootProject.file("scripts/models.json")) as Map<*, *>
val variants = (catalog["variants"] as Map<*, *>).mapValues { (_, v) -> (v as List<*>).map { it.toString() } }
val selectedModels: List<String> = variants[modelSetName]
    ?: throw GradleException(
        "Unknown -PmodelSet=$modelSetName. Available: ${variants.keys.joinToString(", ")}"
    )

val prepareModelAssets = tasks.register<PrepareModelAssetsTask>("prepareModelAssets") {
    group = "build setup"
    description = "Stages bundled tinyasr models for the '$modelSetName' edition into generated assets."
    modelSet.set(modelSetName)
    models.set(selectedModels)
    modelsRoot.set(modelsRootDir)
    outputDir.set(layout.buildDirectory.dir("generated/model-assets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(prepareModelAssets) { it.outputDir }
    }
}

android {
    namespace = "com.tinyasr.overlay"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.tinyasr.overlay"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // Native tinyasr engine (Rust static library + JNI shim).
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the local debug key so the APK installs directly and
            // can be verified without publishing a private keystore.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        // Model files are already compressed or streamed from disk; keep them uncompressed
        // in the APK so copying to app storage on first launch is fast.
        noCompress += listOf("tzf", "onnx", "tpar")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.0")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
