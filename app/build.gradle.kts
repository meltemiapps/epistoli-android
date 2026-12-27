import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun setting(name: String) = providers.gradleProperty("epistoli.$name").get()
fun quoted(name: String) = "\"${setting(name)}\""

/** The upload key: keys/, never in git and outside build/, so that cleaning can't delete it. Without it, the release build is unsigned. */
val signing = rootProject.file("keys/signing.properties")
    .takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

/** The app's Google Drive key, in drive.properties at the top of the project: never in git. Without it, contacts' folders can't be read. */
val driveKey: String = rootProject.file("drive.properties")
    .takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }?.getProperty("DRIVE_API_KEY")?.trim().orEmpty()

android {
    namespace = "com.meltemiapps.epistoli"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = setting("applicationId")
        minSdk = 28
        targetSdk = 37
        versionCode = setting("versionCode").toInt()
        versionName = setting("versionName")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "ASCII_NAME", quoted("asciiName"))
        buildConfigField("String", "SUPPORT_EMAIL", quoted("supportEmail"))
        buildConfigField("String", "TERMS_URL", quoted("termsUrl"))
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        androidResources { localeFilters += "en" }
    }
    signingConfigs {
        if (signing != null) create("upload") {
            storeFile = rootProject.file("keys/" + signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload")
            // The version-control file AGP adds names this machine's folder state; not wanted in the bundle.
            vcsInfo { include = false }
            buildConfigField("String", "DRIVE_API_KEY", "\"$driveKey\"")
        }
        /** The release build plus the demo-data switches: for the soak test and store screenshots. Never shipped. */
        create("demo") {
            initWith(getByName("release"))
            // Test and demo builds have a pretend Drive (src/hooks) and never the real key.
            buildConfigField("String", "DRIVE_API_KEY", "\"\"")
            applicationIdSuffix = ".demo"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        debug { applicationIdSuffix = ".debug"; buildConfigField("String", "DRIVE_API_KEY", "\"\"") }
    }
    sourceSets {
        getByName("debug") { kotlin.directories.add("src/hooks/java"); res.directories.add("src/hooks/res"); manifest.srcFile("src/hooks/AndroidManifest.xml") }
        getByName("demo") { kotlin.directories.add("src/hooks/java"); res.directories.add("src/hooks/res"); manifest.srcFile("src/hooks/AndroidManifest.xml") }
        // The iPhone app's fixtures (interop/ios.zip).
        getByName("test") { kotlin.directories.add("src/sharedTest/java") }
        getByName("androidTest") { kotlin.directories.add("src/sharedTest/java"); assets.directories.add(rootProject.file("interop").path) }
        getByName("main") { assets.directories.add(layout.buildDirectory.dir("notices").get().asFile.path) }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources { excludes += listOf("META-INF/**", "kotlin/**", "**/*.kotlin_builtins", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") } }
    // The cleaned copy comes first and is the one packed (checked by scripts/check_bundle.sh).
    packaging { jniLibs { pickFirsts += "**/libsqlcipher.so" } }
    bundle { language { enableSplit = false } }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    lint { abortOnError = true; warningsAsErrors = true; checkDependencies = true; disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion") }
    testOptions { animationsDisabled = true }
}

kotlin { compilerOptions { allWarningsAsErrors = true; jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

/**
 * SQLCipher's published library names folders on its makers' computers in internal error messages. The same
 * library with those paths blanked out (same length, so nothing moves) is packed instead.
 */
abstract class CleanNativePaths : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val library: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Inject abstract val archives: ArchiveOperations
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun run() {
        files.sync { from(archives.zipTree(library.singleFile)) { include("jni/**/*.so"); eachFile { path = path.removePrefix("jni/") }; includeEmptyDirs = false }; into(output) }
        val home = Regex("/(?:Users|Volumes)/[^\\x00]*/")
        output.get().asFile.walk().filter { it.isFile }.forEach { f ->
            val text = f.readBytes().toString(Charsets.ISO_8859_1)
            f.writeBytes(home.replace(text) { "/".repeat(it.value.length) }.toByteArray(Charsets.ISO_8859_1))
        }
    }
}
val sqlcipherLibrary = configurations.create("sqlcipherLibrary") { isTransitive = false; isCanBeConsumed = false }
val cleanSqlcipher = tasks.register<CleanNativePaths>("cleanSqlcipher") { library.from(sqlcipherLibrary) }
androidComponents.onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(cleanSqlcipher, CleanNativePaths::output) }

val copyNotices = tasks.register<Copy>("copyNotices") {
    from(rootProject.file("docs/THIRD_PARTY_NOTICES.md"))
    into(layout.buildDirectory.dir("notices"))
}
tasks.named("preBuild") { dependsOn(copyNotices) }

dependencies {
    implementation(files(rootProject.file("vendor/epistoli-pgp.aar")))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.sqlcipher)
    "sqlcipherLibrary"(variantOf(libs.sqlcipher) { artifactType("aar") })
    implementation(libs.sqlite)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    // Google's sign-in for Drive. Not free software: LICENSE has an exception for it.
    implementation(libs.play.services.auth)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.uiautomator)
    debugImplementation(libs.compose.ui.test.manifest)
}
