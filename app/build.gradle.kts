import java.util.Properties
import java.io.FileInputStream
import com.android.build.gradle.internal.api.BaseVariantOutputImpl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

val releaseSigningProperties = Properties()
val releasePropertiesFile = rootProject.file("local.properties")
if (releasePropertiesFile.isFile) {
    FileInputStream(releasePropertiesFile).use(releaseSigningProperties::load)
}
val releaseKeystorePath = releaseSigningProperties.getProperty("keystore.file").orEmpty()
val hasReleaseSigning = listOf(
    releaseKeystorePath,
    releaseSigningProperties.getProperty("keystore.password").orEmpty(),
    releaseSigningProperties.getProperty("keystore.keyalias").orEmpty(),
    releaseSigningProperties.getProperty("keystore.keypassword").orEmpty()
).all { it.isNotBlank() } && file(releaseKeystorePath).isFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.apkupdateross"
    compileSdk = 35

    val buildNumber = System.getenv("BUILD_NUMBER").orEmpty()
    defaultConfig {
        applicationId = "com.apkupdateross" + System.getenv("BUILD_TAG").orEmpty()
        minSdk = 24
        targetSdk = 35
        
        val currentVersion = "1.3.7"
        val versionParts = (if (buildNumber.isEmpty()) currentVersion else "0.0.$buildNumber").split('.')
        val major = versionParts.getOrNull(0)?.toIntOrNull() ?: 0
        val minor = versionParts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = versionParts.getOrNull(2)?.toIntOrNull() ?: 0
        val extra = versionParts.getOrNull(3)?.toIntOrNull() ?: 0
        
        versionCode = major * 1000000 + minor * 10000 + patch * 100 + extra
        versionName = if (buildNumber.isEmpty()) currentVersion else "0.0.$buildNumber"
        
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    signingConfigs {
        if (hasReleaseSigning) create("release") {
            storeFile = file(releaseKeystorePath)
            storePassword = releaseSigningProperties.getProperty("keystore.password")
            keyAlias = releaseSigningProperties.getProperty("keystore.keyalias")
            keyPassword = releaseSigningProperties.getProperty("keystore.keypassword")
            enableV3Signing = true
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else null
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    applicationVariants.configureEach {
        outputs.configureEach {
            val variant = (this as BaseVariantOutputImpl)
            variant.outputFileName = defaultConfig.applicationId + "-" + buildType.name + ".apk"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        warning.addAll(arrayOf("ExtraTranslation", "MissingTranslation", "MissingQuantity"))
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.configureEach {
    if (name == "assembleRelease" || name == "bundleRelease" || name == "packageRelease") {
        doFirst {
            check(hasReleaseSigning) {
                "Release signing is not configured. Add a valid keystore.file, keystore.password, " +
                    "keystore.keyalias and keystore.keypassword to local.properties."
            }
        }
    }
}

dependencies {

    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3:1.3.1")
    implementation("androidx.compose.ui:ui:1.7.8")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.navigation:navigation-runtime-ktx:2.8.9")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.github.rumboalla.KryptoPrefs:kryptoprefs-gson:0.4.3")
    implementation("com.github.rumboalla.KryptoPrefs:kryptoprefs:0.4.3")
    implementation("com.github.topjohnwu.libsu:core:5.2.1")
    implementation("com.auroraoss:gplayapi:4.0.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.squareup.okhttp3:logging-interceptor:5.3.2")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.github.g00fy2:versioncompare:1.5.0")
    implementation("io.insert-koin:koin-android:3.5.6")
    implementation("io.insert-koin:koin-androidx-compose:3.5.6")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("net.lingala.zip4j:zip4j:2.11.6")
    implementation("com.github.junrar:junrar:8.1.2")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.7.8")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")

    debugImplementation("androidx.compose.ui:ui-test-manifest:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling:1.7.8")

}
