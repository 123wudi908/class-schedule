plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.local.coursetable.preview"
    compileSdk = 35
    // 保留中文组件翻译与默认资源。
    androidResources { localeFilters += listOf("zh-rCN", "zh-rHK", "zh-rTW") }
    defaultConfig {
        applicationId = "com.local.coursetable.preview"
        val trial = providers.gradleProperty("phoneTrial").orNull == "true"
        if (trial) applicationIdSuffix = ".trial"
        val suffix = if (trial) " · 测试" else ""
        manifestPlaceholders["appLabel"] = "课表查询$suffix"
        manifestPlaceholders["nextLabel"] = "下一节课$suffix"
        manifestPlaceholders["todayLabel"] = "今日课表$suffix"
        buildConfigField("boolean", "PHONE_TRIAL", trial.toString())
        minSdk = 24
        targetSdk = 35
        versionCode = 1024211
        versionName = "2.6.3"
        val notes = providers.fileContents(layout.projectDirectory.file("src/main/res/raw/release_notes.txt")).asText.get()
        require(notes.startsWith("v$versionName\n") || notes.startsWith("v$versionName\r\n")) {
            "请同步更新 release_notes.txt 的版本及公告"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    sourceSets["main"].assets.srcDir("../../shared/demo")
    sourceSets["test"].resources.srcDir("../../shared/cases")
    sourceSets["test"].resources.srcDir("../../shared/demo")
}

kotlin { jvmToolchain(17) }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
