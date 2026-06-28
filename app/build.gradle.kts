import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 릴리즈 서명 (keystore.properties 있으면 자동 서명, 없으면 서명 마법사 사용)
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) load(FileInputStream(keystorePropertiesFile))
}

// 서울 TOPIS 버스 도착정보 인증키 (data.go.kr serviceKey)
// (소스 하드코딩 금지 → local.properties 에서 주입, 없어도 빌드되게 기본값 처리)
val localPropsFile = rootProject.file("local.properties")
val localProps = Properties().apply {
    if (localPropsFile.exists()) load(FileInputStream(localPropsFile))
}
val busApiKey: String =
    (localProps["BUS_API_KEY"] as String?)?.trim().takeUnless { it.isNullOrEmpty() }
        ?: "sample"
// ODsay 대중교통 길찾기 키(지하철 앱과 동일) — 없으면 빈값 → 길찾기 비활성
val odsayKey: String =
    (localProps["ODSAY_KEY"] as String?)?.trim().takeUnless { it.isNullOrEmpty() } ?: ""

android {
    namespace = "com.ryu.busarrival"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.papaya5rhw1984.busarrival"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "BUS_API_KEY", "\"$busApiKey\"")
        buildConfigField("String", "ODSAY_KEY", "\"$odsayKey\"")
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.core:core-ktx:1.13.1")
}
