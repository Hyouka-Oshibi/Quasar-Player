import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(compose.foundation)
    implementation(compose.runtime)
    implementation(compose.ui)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.moshi:moshi-kotlin:1.15.2")
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("net.java.dev.jna:jna:5.14.0")

    testImplementation("junit:junit:4.13.2")
}

val quasarVersion = (findProperty("quasarDesktopVersion") as? String)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: "0.10.4"

// macOS DMG requires MAJOR >= 1 in jpackage; Windows MSI/EXE & Linux DEB use the exact app version (e.g. 0.10.0)
val macDmgVersion = if (quasarVersion.startsWith("0.")) "1.${quasarVersion.removePrefix("0.")}" else quasarVersion

compose.desktop {
    application {
        mainClass = "com.hyouka.quasarplayer.desktop.MainKt"

        jvmArgs += listOf(
            "--enable-native-access=ALL-UNNAMED",
            "-Xms16m",
            "-Xmx192m",
            "-XX:+UseSerialGC",
            "-XX:MinHeapFreeRatio=5",
            "-XX:MaxHeapFreeRatio=15",
            "-XX:ReservedCodeCacheSize=48m"
        )

        buildTypes.release.proguard {
            version.set("7.10.0")
            isEnabled.set(true)
            obfuscate.set(true)
            optimize.set(false)
            configurationFiles.from(project.file("proguard-rules.pro"))
        }

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "Quasar Player"
            packageVersion = macDmgVersion
            description = "Quasar Player"
            vendor = "Hyouka-Oshibi"
            copyright = "Copyright (c) Hyouka-Oshibi"

            modules(
                "java.desktop",
                "java.logging",
                "java.naming",
                "java.net.http",
                "jdk.crypto.ec",
                "jdk.unsupported"
            )

            windows {
                msiPackageVersion = quasarVersion
                exePackageVersion = quasarVersion
                iconFile.set(project.file("icons/quasar_icon.ico"))
                menuGroup = "Quasar Player"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Stable UUID ensures future .msi updates cleanly upgrade in-place
                upgradeUuid = "9b2a4d6c-5e81-4a7f-9c3d-8f4e2b1a6c90"
            }

            macOS {
                dmgPackageVersion = macDmgVersion
                iconFile.set(project.file("icons/quasar_icon.icns"))
                bundleID = "com.hyouka.quasarplayer.desktop"
            }

            linux {
                debPackageVersion = quasarVersion
                iconFile.set(project.file("icons/quasar_icon.png"))
                packageName = "quasar-player"
                appCategory = "AudioVideo"
            }
        }
    }
}

// Patch Quasar cosmic installer bitmaps (QuasarDialog.bmp & QuasarBanner.bmp) directly into Windows MSI
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
    if (name.contains("Msi", ignoreCase = true)) {
        val wixSrcDir = project.file("wix-resources")
        doLast {
            val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
            if (!isWindows) return@doLast
            val msiSubDir = if (name.contains("Release", ignoreCase = true)) {
                "compose/binaries/main-release/msi"
            } else {
                "compose/binaries/main/msi"
            }
            val msiDir = layout.buildDirectory.dir(msiSubDir).get().asFile
            val script = File(wixSrcDir, "patch-msi-bitmaps.ps1")
            val dialogBmp = File(wixSrcDir, "QuasarDialog.bmp")
            val bannerBmp = File(wixSrcDir, "QuasarBanner.bmp")
            if (script.exists() && dialogBmp.exists() && bannerBmp.exists()) {
                msiDir.listFiles()?.filter { it.extension.equals("msi", ignoreCase = true) }?.forEach { msiFile ->
                    val proc = ProcessBuilder(
                        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                        "-File", script.absolutePath,
                        "-MsiPath", msiFile.absolutePath,
                        "-DialogBmp", dialogBmp.absolutePath,
                        "-BannerBmp", bannerBmp.absolutePath
                    ).inheritIO().start()
                    val code = proc.waitFor()
                    if (code != 0) throw GradleException("Failed to patch MSI bitmaps (exit $code)")
                }
            }
        }
    }
}
