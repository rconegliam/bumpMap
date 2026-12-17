plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val releaseSigning = mapOf(
    "storeFile" to "BUMPMAP_SIGNING_STORE_FILE",
    "storePassword" to "BUMPMAP_SIGNING_STORE_PASSWORD",
    "keyAlias" to "BUMPMAP_SIGNING_KEY_ALIAS",
    "keyPassword" to "BUMPMAP_SIGNING_KEY_PASSWORD",
).mapValues { (property, environment) ->
    providers.gradleProperty("bumpmap.signing.$property")
        .orElse(providers.environmentVariable(environment)).orNull?.takeUnless { it.isBlank() }
}
require(releaseSigning.values.all { it != null } || releaseSigning.values.all { it == null }) {
    "Configure all four BumpMap release signing settings, or omit all four for an unsigned build."
}

android {
    namespace = "com.rconegliam.bumpmap"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.rconegliam.bumpmap"
        minSdk = 26
        targetSdk = 36
        versionCode = 23
        versionName = "0.3.0"
        resourceConfigurations += listOf("en", "pt-rBR")
        val apiBaseUrl = providers.gradleProperty("bumpmap.apiBaseUrl")
            .getOrElse("https://bumpmap.coneglis.com")
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
    }

    if (releaseSigning.values.all { it != null }) {
        signingConfigs.create("release") {
            storeFile = file(releaseSigning.getValue("storeFile")!!)
            storePassword = releaseSigning.getValue("storePassword")
            keyAlias = releaseSigning.getValue("keyAlias")
            keyPassword = releaseSigning.getValue("keyPassword")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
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
