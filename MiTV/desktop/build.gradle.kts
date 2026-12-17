import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.Properties

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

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

fun escapeKotlinLiteral(value: String): String =
    value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("$", "\\$")
        .replace("\r", "\\r")
        .replace("\n", "\\n")

val iptvName = resolveBuildProp("DEFAULT_IPTV_NAME")
val iptvUrl = resolveBuildProp("DEFAULT_IPTV_URL")
val iptvUser = resolveBuildProp("DEFAULT_IPTV_USER")
val iptvPass = resolveBuildProp("DEFAULT_IPTV_PASS")
val generatedIptvDir = layout.buildDirectory.dir("generated/source/iptv/kotlin")

val generateDesktopIptvConfig by tasks.registering {
    inputs.property("DEFAULT_IPTV_NAME", iptvName)
    inputs.property("DEFAULT_IPTV_URL", iptvUrl)
    inputs.property("DEFAULT_IPTV_USER", iptvUser)
    inputs.property("DEFAULT_IPTV_PASS", iptvPass)
    outputs.dir(generatedIptvDir)
    doLast {
        val outFile = generatedIptvDir.get().file("com/minuevaapp/tv/data/DefaultIptvConfig.kt").asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            """
            package com.minuevaapp.tv.data

            internal object DefaultIptvConfig {
                const val NAME: String = "${escapeKotlinLiteral(iptvName)}"
                const val URL: String = "${escapeKotlinLiteral(iptvUrl)}"
                const val USER: String = "${escapeKotlinLiteral(iptvUser)}"
                const val PASS: String = "${escapeKotlinLiteral(iptvPass)}"
            }
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
    }
}

sourceSets["main"].kotlin.srcDir(generatedIptvDir)

tasks.named("compileKotlin") {
    dependsOn(generateDesktopIptvConfig)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xlambdas=indy"
        )
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    // Corrutinas para el hilo principal Swing/AWT y segundo plano (Dispatchers.IO) en Desktop
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")

    // Red y JSON (idéntico al módulo Android: Retrofit + OkHttp + Gson)
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // Motor multimedia nativo VLC para Java (vlcj + JNA)
    implementation("uk.co.caprica:vlcj:4.8.3")
}

compose.desktop {
    application {
        mainClass = "com.minuevaapp.tv.desktop.MainKt"

        // Argumentos de JVM para mejorar el arranque, asignación de memoria, G1GC y renderizado Direct3D/Skia
        jvmArgs(
            "-XX:+UseG1GC",
            "-XX:MaxGCPauseMillis=30",
            "-XX:+UseStringDeduplication",
            "-XX:+TieredCompilation",
            "-Xms256m",
            "-Xmx1536m",
            "-Dsun.java2d.d3d=true",
            "-Dsun.java2d.noddraw=false",
            "-Dcompose.interop.blending=true",
            "-Dfile.encoding=UTF-8"
        )

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "XaviTV"
            packageVersion = "1.0.0"
            description = "XaviTV - Reproductor IPTV Xtream Codes y M3U para Windows con motor VLCJ"
            vendor = "XaviTV"
            includeAllModules = true
            appResourcesRootDir.set(project.layout.projectDirectory.dir("app-resources"))

            windows {
                iconFile.set(rootProject.file("logo.ico"))
                shortcut = true
                dirChooser = true
                perUserInstall = true
                menuGroup = "XaviTV"
                upgradeUuid = "7e8c9d41-4a2b-4f10-8e33-9b1f6a20c84d"
            }
        }
    }
}
