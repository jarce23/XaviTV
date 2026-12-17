import com.android.build.gradle.internal.api.BaseVariantOutputImpl
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Las claves opcionales se leen de variables de entorno o local.properties (sin exponer secretos en Git)
val localProps = Properties().apply {
    val repoRootLocalProps = rootProject.projectDir.parentFile?.resolve("local.properties")
    if (repoRootLocalProps != null && repoRootLocalProps.exists()) {
        repoRootLocalProps.inputStream().use { load(it) }
    }
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun resolveBuildProp(key: String): String {
    val envVal = System.getenv(key)?.trim()
    if (!envVal.isNullOrEmpty()) return envVal
    return localProps.getProperty(key, "").trim()
}

fun escapeJavaLiteral(value: String): String =
    value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\r", "\\r")
        .replace("\n", "\\n")

android {
    namespace = "com.minuevaapp.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.minuevaapp.tv"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "TMDB_API_KEY", "\"${escapeJavaLiteral(localProps.getProperty("tmdb.apiKey", ""))}\"")
        buildConfigField("String", "DEFAULT_IPTV_NAME", "\"${escapeJavaLiteral(resolveBuildProp("DEFAULT_IPTV_NAME"))}\"")
        buildConfigField("String", "DEFAULT_IPTV_URL", "\"${escapeJavaLiteral(resolveBuildProp("DEFAULT_IPTV_URL"))}\"")
        buildConfigField("String", "DEFAULT_IPTV_USER", "\"${escapeJavaLiteral(resolveBuildProp("DEFAULT_IPTV_USER"))}\"")
        buildConfigField("String", "DEFAULT_IPTV_PASS", "\"${escapeJavaLiteral(resolveBuildProp("DEFAULT_IPTV_PASS"))}\"")
    }

    flavorDimensions += "device"
    productFlavors {
        create("standard") {
            dimension = "device"
            buildConfigField("boolean", "FORCE_SOFTWARE_DECODER", "false")
        }
        create("fireos") {
            dimension = "device"
            buildConfigField("boolean", "FORCE_SOFTWARE_DECODER", "true")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Para pruebas se firma con la clave debug. Sustituir por tu keystore para publicar.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Renombra el APK resultante según el flavor (XaviTV-FireTV.apk para fireos y XaviTV-Standard.apk para standard)
    applicationVariants.all {
        val variant = this
        outputs.all {
            (this as? BaseVariantOutputImpl)?.outputFileName =
                if (variant.flavorName == "fireos") "XaviTV-FireTV.apk"
                else "XaviTV-Standard.apk"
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
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // Red (igual que la app original: Retrofit + OkHttp + Gson)
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Imágenes (la original usa Glide; en Compose usamos Coil)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Reproductor (la original usa Media3 ExoPlayer)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
}
