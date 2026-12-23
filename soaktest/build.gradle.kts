plugins { alias(libs.plugins.android.test) }

/** Drives the demo build (the release build plus demo data) from outside, as a person would. */
android {
    namespace = "com.meltemiapps.epistoli.soak"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        minSdk = 28
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
    buildTypes { create("demo") { isDebuggable = true; signingConfig = signingConfigs.getByName("debug") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
androidComponents { beforeVariants { it.enable = it.buildType == "demo" } }
kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

dependencies {
    implementation(libs.junit)
    implementation(libs.androidx.junit)
    implementation(libs.test.runner)
    implementation(libs.uiautomator)
}
