plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.rconegliam.bumpmap"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rconegliam.bumpmap"
        minSdk = 26
        targetSdk = 35
        versionCode = 23
        versionName = "0.2.21"
        resourceConfigurations += listOf("en", "pt-rBR")
        val apiBaseUrl = providers.gradleProperty("bumpmap.apiBaseUrl")
            .getOrElse("https://bumpmap.coneglis.com")
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
    }

    // A stable key lets Android install updates over earlier builds.
    // Without it, each machine signs with its own generated debug key.
    val fixedKeystore = providers.environmentVariable("BUMPMAP_KEYSTORE_FILE").orNull?.takeIf(String::isNotBlank)
    val fixedSigning = fixedKeystore?.let { path ->
        val password = providers.environmentVariable("BUMPMAP_KEYSTORE_PASSWORD").get()
        signingConfigs.create("fixed") {
            storeFile = file(path)
            storePassword = password
            keyAlias = "bumpmap"
            keyPassword = password
        }
    }

    buildTypes {
        debug {
            fixedSigning?.let { signingConfig = it }
        }
        release {
            fixedSigning?.let { signingConfig = it }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        buildConfig = true
    }
    lint {
        abortOnError = true
        error += setOf("MissingTranslation", "ExtraTranslation", "HardcodedText", "MissingQuantity")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work.runtime)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.maplibre.android)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
}
