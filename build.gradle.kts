plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}

// GitHub Actions tells us which repo we're building, so the app knows where to download fight data from
val repo = System.getenv("GITHUB_REPOSITORY") ?: "phonetect1011/fight-alerts"
val branch = System.getenv("GITHUB_REF_NAME") ?: "main"
val dataUrl = "https://raw.githubusercontent.com/$repo/$branch/data/events.json"
val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.fightalerts.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fightalerts.app"
        minSdk = 26
        targetSdk = 35
        versionCode = runNumber
        versionName = "1.0.$runNumber"
        buildConfigField("String", "DATA_URL", "\"$dataUrl\"")
        buildConfigField("String", "REPO_URL", "\"https://github.com/$repo\"")
    }

    // Sign with the key the workflow restores, so new builds install over the old app. Named outright because
    // the plugin looks in ~/.config/.android on GitHub's machines and would make a new key every build.
    val savedKey = file(System.getProperty("user.home") + "/.android/debug.keystore")
    if (savedKey.exists()) signingConfigs.getByName("debug").storeFile = savedKey

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("io.coil-kt:coil-compose:2.7.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// On test branches the build also runs the tests, and ships their screenshots next to the app
// (the workflow only uploads *.apk files, so the zip is named screenshots.apk).
if (branch.startsWith("test-")) {
    val zip = tasks.register<Zip>("zipScreenshots") {
        from(layout.buildDirectory.dir("screenshots"), layout.buildDirectory.dir("test-results/testDebugUnitTest"))
        destinationDirectory.set(layout.buildDirectory.dir("outputs/apk/debug"))
        archiveFileName.set("screenshots.apk")
    }
    afterEvaluate {
        tasks.named<Test>("testDebugUnitTest") { ignoreFailures = true; finalizedBy(zip); mustRunAfter("assembleDebug") }
        zip.configure { mustRunAfter("testDebugUnitTest", "assembleDebug", "packageDebug", "createDebugApkListingFileRedirect") }
        tasks.named("assembleDebug") { finalizedBy("testDebugUnitTest") }
    }
}
