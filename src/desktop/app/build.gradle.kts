import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

// The desktop host reuses the platform-free shared/* modules and re-implements
// the UI with Compose Desktop. It must never depend on android/*; anything that
// needs a platform API takes it as an interface the desktop host installs, the
// same contract the Android app follows.
kotlin {
    jvmToolchain(17)
}

// Release CI passes -PkarrDesktopVersion=<tag> so installers carry the released
// version; local/dev builds use the default. The app reads the same value.
val karrDesktopVersion = (findProperty("karrDesktopVersion") as String?)
    ?.takeIf { it.isNotBlank() }
    ?: "1.0.7"

tasks.processResources {
    val version = karrDesktopVersion
    inputs.property("version", version)
    filesMatching("karr-version.properties") { expand("version" to version) }
}

dependencies {
    implementation(project(":shared:core"))
    implementation(project(":shared:protocol"))
    implementation(project(":shared:transport"))
    implementation(project(":shared:persistence"))

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.components.resources)
    // Swing dispatcher backs Dispatchers.Main on the JVM desktop, so shared
    // coroutine code that hops to the main thread behaves as it does on Android.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    // JSON for the desktop file-based stores and the NHTSA VIN decode. Safe here
    // (this is not an Android module, so there is no bundled-org.json clash).
    implementation("org.json:json:20250517")
    // Slippy OpenStreetMap view (Swing) embedded in the desktop Map screen via
    // Compose SwingPanel — the desktop analogue of osmdroid on Android.
    implementation("org.jxmapviewer:jxmapviewer2:2.6")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}

// Vector drawables and brand marks are shared with the Android app (copied into
// composeResources). Generate a stable, public Res class the ported screens use.
compose.resources {
    publicResClass = true
    packageOfResClass = "com.karr.key.desktop.resources"
    generateResClass = always
}

compose.desktop {
    application {
        mainClass = "com.karr.key.desktop.MainKt"
        nativeDistributions {
            // Windows installers (Msi/Exe) and mainline-Linux packages (Deb for
            // Debian/Ubuntu, Rpm for Fedora/RHEL). jpackage only emits the
            // formats matching the build host's OS, so the actual artifacts come
            // from the matching CI job (Windows runner -> Msi/Exe, Linux runner
            // -> Deb/Rpm); listing all four here is harmless on any one host.
            // macOS (Dmg/Pkg) is intentionally omitted until a macOS build host
            // exists to produce and sign it.
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "KARR Key"
            packageVersion = karrDesktopVersion
            description = "KARR Key desktop research host"
            vendor = "KARR Key"
            // Bundles app-resources/common/* (the bleak BLE helper) into the app
            // image; at runtime it's at System.getProperty("compose.application.resources.dir").
            appResourcesRootDir.set(project.file("app-resources"))
            windows {
                iconFile.set(project.file("icon.ico"))
                menuGroup = "KARR Key"
                shortcut = true
            }
            linux {
                // Linux package names must be lowercase with no spaces; the UI
                // name stays "KARR Key" via the .desktop entry's menuGroup.
                packageName = "karr-key"
                iconFile.set(project.file("src/main/composeResources/drawable/app_icon.png"))
                menuGroup = "KARR Key"
                appCategory = "Utility"
                // Debian requires a maintainer and RPM a license field. The
                // project ships no OSI license, so the RPM is marked proprietary
                // (default all-rights-reserved) rather than claiming an open one.
                // debMaintainer is the email only — Compose prepends `vendor`, so
                // the control file reads "KARR Key <noreply@…>" (a non-personal
                // project address), not a doubled name.
                debMaintainer = "noreply@users.noreply.github.com"
                rpmLicenseType = "Proprietary"
                shortcut = true
            }
        }
    }
}

// Headless UI screenshots: renders selected screens to PNG with no display. The
// renderer lives in the test source set so it never ships in the app, and it has
// no @Test methods, so the normal test task never runs it.
tasks.register<JavaExec>("renderScreenshots") {
    group = "verification"
    description = "Renders key desktop screens to PNGs in build/render-output."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "com.karr.key.desktop.render.RenderScreenshotsKt"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(17) }
    systemProperty("java.awt.headless", "true")
    args(layout.buildDirectory.dir("render-output").get().asFile.absolutePath)
}
