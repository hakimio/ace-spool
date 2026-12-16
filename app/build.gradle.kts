plugins {
    id("com.android.application") // AGP 9 compiles Kotlin itself
}

// Point a test build at a mock server with -PapiBase=http://10.0.2.2:8099/api/v1
val apiBase = providers.gradleProperty("apiBase").getOrElse("https://3dfilamentprofiles.com/api/v1")

android {
    namespace = "com.acespool.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.acespool.app"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "API_BASE", "\"$apiBase\"")
        manifestPlaceholders["cleartext"] = apiBase.startsWith("http:").toString()
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.14.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213") // the real one; unit tests only get Android's stubs
}
