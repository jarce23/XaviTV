import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import java.util.Properties

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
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
val generatedSharedIptvDir = layout.buildDirectory.dir("generated/source/iptv/commonMain/kotlin")

val generateSharedIptvConfig by tasks.registering {
    inputs.property("DEFAULT_IPTV_NAME", iptvName)
    inputs.property("DEFAULT_IPTV_URL", iptvUrl)
    inputs.property("DEFAULT_IPTV_USER", iptvUser)
    inputs.property("DEFAULT_IPTV_PASS", iptvPass)
    outputs.dir(generatedSharedIptvDir)
    doLast {
        val outFile = generatedSharedIptvDir.get().file("com/minuevaapp/tv/shared/data/DefaultIptvConfig.kt").asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            """
            package com.minuevaapp.tv.shared.data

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

tasks.withType<KotlinCompilationTask<*>>().configureEach {
    dependsOn(generateSharedIptvConfig)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // Target JVM auxiliar para verificación cruzada en Windows/Linux
    jvm("desktopShared") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    // Targets oficiales de Apple iOS/iPadOS (iPhone e iPad: dispositivos físicos y simuladores Intel / Apple Silicon)
    val iosTargets = listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64()
    )

    iosTargets.forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
            // Optimizaciones del nuevo modelo de memoria de Kotlin/Native para iPhone e iPad:
            // - gc=cms: Recolector Concurrent Mark & Sweep para evitar pausas en la UI y reducir picos de RAM
            // - allocator=custom: Asignador de memoria nativo de baja fragmentación
            freeCompilerArgs += listOf(
                "-Xbinary=bundleId=com.minuevaapp.tv.ios",
                "-Xbinary=gc=cms",
                "-Xallocator=custom"
            )
        }
    }

    sourceSets {
        val commonMain by getting {
            kotlin.srcDir(generatedSharedIptvDir)
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.materialIconsExtended)
                implementation(compose.ui)
                implementation(compose.components.resources)

                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

                // Cliente HTTP multiplataforma (Ktor) compatible con iOS (Darwin) y JVM
                val ktorVersion = "2.3.12"
                implementation("io.ktor:ktor-client-core:$ktorVersion")
                implementation("io.ktor:ktor-client-content-negotiation:$ktorVersion")
                implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")
            }
        }

        val iosX64Main by getting
        val iosArm64Main by getting
        val iosSimulatorArm64Main by getting

        val iosMain by creating {
            dependsOn(commonMain)
            iosX64Main.dependsOn(this)
            iosArm64Main.dependsOn(this)
            iosSimulatorArm64Main.dependsOn(this)

            dependencies {
                implementation("io.ktor:ktor-client-darwin:2.3.12")
            }
        }

        val desktopSharedMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("io.ktor:ktor-client-okhttp:2.3.12")
            }
        }
    }
}
