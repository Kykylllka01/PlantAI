import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ru.plantai.mobile"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.plantai.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "0.6.0"
        val endpoint = providers.environmentVariable("PLANTAI_API_URL").orNull.orEmpty().trim().trimEnd('/')
        if (endpoint.isNotEmpty()) {
            val uri = URI(endpoint)
            require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.port == -1 || uri.port in 1..65535)) {
                "PLANTAI_API_URL must contain an HTTPS origin."
            }
        }
        val defaultEndpoint = endpoint.ifEmpty { "http://127.0.0.1:8787" }
        buildConfigField("String", "PLANTAI_API_URL", "\"$defaultEndpoint\"")
    }

    signingConfigs {
        val signingFile = providers.environmentVariable("PLANTAI_SIGNING_STORE").orNull
        if (signingFile != null) {
            create("pilot") {
                storeFile = file(signingFile)
                storePassword = providers.environmentVariable("PLANTAI_SIGNING_PASSWORD").get()
                keyAlias = "plantai"
                keyPassword = storePassword
            }
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("pilot")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].assets.srcDir(rootProject.file("../shared"))
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
