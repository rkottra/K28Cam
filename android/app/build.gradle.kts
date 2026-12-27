plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Új nyelvhez elég egy values-<kód>/strings.xml, a választóba magától bekerül.
val languages = listOf("en") + file("src/main/res").listFiles().orEmpty()
    .filter { it.name.matches(Regex("values-[a-z]{2}")) && File(it, "strings.xml").exists() }
    .map { it.name.removePrefix("values-") }
    .sorted()

android {
    namespace = "io.github.rkottra.k28cam"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.rkottra.k28cam"
        minSdk = 29
        targetSdk = 35
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "LANGUAGES", "\"${languages.joinToString(",")}\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // A profilok közösek a parancssoros változattal.
    sourceSets["main"].assets.srcDir("../../k28cam/profiles")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        textReport = true
        // Téves riasztás: a produceState mindkét helyen értéket ad.
        disable += "ProduceStateDoesNotAssignValue"
        // A fordítás lehet hiányos, ilyenkor az angol szöveg látszik.
        disable += "MissingTranslation"
        // A verziókat tudatosan rögzítjük.
        disable += listOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
