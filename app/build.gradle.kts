import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// App version with one decimal place. CI passes the next number (-PappVersion=1.1);
// local builds default to 1.0.
val appVersion = (findProperty("appVersion") as String?) ?: "1.0"
require(Regex("""\d+\.\d""").matches(appVersion)) { "appVersion must look like 1.0, got $appVersion" }
val appVersionCode = appVersion.split(".").let { (major, minor) -> major.toInt() * 10 + minor.toInt() }

android {
    ndkVersion = "28.2.13676358"
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/nativeAppJni").get().asFile)
    namespace = "com.hfreebuds.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "com.hfreebuds.app"
        minSdk = 26
        targetSdk = 37
        // One decimal place: 1.0, 1.1 … 1.9, 2.0. versionCode 1.4 -> 14 (always goes up).
        versionName = appVersion + ((findProperty("appVersionSuffix") as String?) ?: "")
        versionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: appVersionCode
    }

    buildTypes {
        getByName("debug") { versionNameSuffix = "-debug" }
        getByName("release") {
            // R8 removes unused code (most of Compose and the icon set) and resources.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Left unsigned here: CI signs it with the private key (see .github/workflows/build.yml).
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    // Material 3 Expressive (MaterialExpressiveTheme, expressive shapes/motion/components)
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    // JVM catalogue validation exercises the real JSON parser, not Android mock stubs.
    testImplementation("org.json:json:20261213")
}

 // Opt-in compile-only shared library evaluation; no production runtime cutover.
dependencies {
    implementation("dev.n2k02:theme:0.1.0-exp-bbf520932885") {
        version { strictly("0.1.0-exp-bbf520932885") }
    }
    implementation("dev.n2k02:updater:0.1.0-exp-3de2e7f2c331") {
        version { strictly("0.1.0-exp-3de2e7f2c331") }
    }
    implementation("dev.n2k02:networkcore:0.1.0-exp-504f687a4a62")
}

 
// Shared updater compatibility contract: every Android build must use a pinned
// dev.n2k02:updater stable >= 0.1.19 or the single verified immutable experimental pin.
// This task is also available standalone.
val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    group = "verification"
    description = "Reject missing, dynamic, or outdated shared Android updater dependencies"
    doLast {
        val updaterDependencies = configurations
            .filter { it.name == "implementation" || it.name == "api" || it.name.endsWith("Implementation") }
            .flatMap { it.dependencies }
            .filter { it.group == "dev.n2k02" && it.name == "updater" }
        check(updaterDependencies.isNotEmpty()) {
            "Missing dev.n2k02:updater dependency. Require the exact verified experiment or a pinned stable version >= 0.1.19."
        }
        updaterDependencies.forEach { dependency ->
            val version = dependency.version ?: error("dev.n2k02:updater must use the exact verified experiment or a pinned stable version >= 0.1.19")
            // Only the independently verified immutable experimental artifact is exempt;
            // verifyUpdaterArtifact still checks its SHA and all resolved classpaths.
            if (version == "0.1.0-exp-3de2e7f2c331") return@forEach
            check(Regex("""\d+(?:\.\d+){2,}""").matches(version)) { "Updater must be a pinned numeric release or the exact verified experiment." }
            val segments = version.split('.').map { it.toIntOrNull() }
            check(segments.size >= 3 && segments.all { it != null }) {
                "dev.n2k02:updater:$version is not a pinned numeric release version."
            }
            val different = segments.filterNotNull().zip(listOf(0, 1, 19))
                .firstOrNull { (actual, minimum) -> actual != minimum }
            check(different == null || different.first > different.second) {
                "dev.n2k02:updater:$version is outdated; require >= 0.1.19."
            }
        }
    }
}
// preBuild precedes both release and debug APK builds; check covers verification.
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifySharedUpdaterVersion)
}


// Material3's expressive APIs are alpha ABI. Check the selected module, not
// merely the declaration: a BOM or transitive dependency can silently change it.
val verifyComposeMaterial3RuntimeAbi by tasks.registering {
    group = "verification"
    doLast {
        val expected = "1.6.0-alpha03"
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val selected = configurations.getByName(name).incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
            val shared = selected.filter { it.group == "dev.n2k02" && it.name in setOf("theme", "updater") }
                .associate { it.name to it.version }
            check(shared == mapOf("theme" to "0.1.0-exp-bbf520932885", "updater" to "0.1.0-exp-3de2e7f2c331")) {
                "$name resolved shared packages $shared; expected published theme 0.1.0-exp-bbf520932885 and updater 0.1.0-exp-3de2e7f2c331."
            }
            val versions = selected.filter { it.group == "androidx.compose.material3" && it.name in setOf("material3", "material3-android") }
            check(versions.any { it.name == "material3" } && versions.all { it.version == expected }) {
                "$name resolved Material3 $versions; expected $expected. Review expressive ABI before changing the pin."
            }
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyComposeMaterial3RuntimeAbi)
}

// Set these only from the exact independently verified shared ARNE package.
val networkCoreVersion = "0.1.0-exp-504f687a4a62"
val networkCoreChecksum = "e2e1f938e16e81935f5ccb5c806e668531d63beed0df3abc8ba0ce0b1539f66a"
val verifyNetworkCoreArtifact = tasks.register("verifyNetworkCoreArtifact") {
    group = "verification"
    doLast {
        val dep = dependencies.create("dev.n2k02:networkcore:$networkCoreVersion@aar")
        val original = configurations.detachedConfiguration(dep).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256")
        original.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        check(sha == networkCoreChecksum) { "ARNE AAR checksum mismatch" }
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val versions = configurations.getByName(name).incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }.filter { it.group == "dev.n2k02" && it.name == "networkcore" }
                .map { it.version }.distinct()
            check(versions == listOf(networkCoreVersion)) { "$name must resolve the verified ARNE version: $versions" }
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach { dependsOn(verifyNetworkCoreArtifact) }

// Build our own bounded Rust module for each existing Android ABI. No prebuilt binaries are checked in.
val buildNativeApp by tasks.registering(Exec::class) {
    val source = rootProject.layout.projectDirectory.dir("native")
    val destination = layout.buildDirectory.dir("generated/nativeAppJni")
    workingDir(source.asFile)
    inputs.files(fileTree(source.asFile) { include("src/**", "Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "build-android.sh", "jni.c") })
    outputs.dir(destination)
    commandLine("bash", source.file("build-android.sh").asFile.absolutePath, destination.get().asFile.absolutePath)
}
tasks.matching { it.name == "preBuild" || it.name.matches(Regex("merge.*JniLibFolders")) }.configureEach {
    dependsOn(buildNativeApp)
}

// Hosted Linux unit tests must execute the real native module rather than only its fallback.
if (System.getProperty("os.name").startsWith("Linux")) {
    val hostNativeOutput = layout.buildDirectory.dir("generated/nativeHostTest")
    val buildHostNativeApp by tasks.registering(Exec::class) {
        dependsOn(buildNativeApp)
        val source = rootProject.layout.projectDirectory.dir("native")
        inputs.files(fileTree(source.asFile) { include("src/**", "Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "test-host.sh", "jni.c") })
        outputs.dir(hostNativeOutput)
        commandLine("bash", source.file("test-host.sh").asFile.absolutePath, hostNativeOutput.get().asFile.absolutePath)
    }
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        dependsOn(buildHostNativeApp)
        systemProperty("java.library.path", hostNativeOutput.get().asFile.absolutePath)
        systemProperty("n2k02.native.required", "true")
    }
}

// Verified exact immutable Maven artifact; no dynamic or general experimental version exception.
val verifiedUpdaterVersion = "0.1.0-exp-3de2e7f2c331"
val verifiedUpdaterChecksum = "e43e422e92539bf870eb2dd0bd4e2c20a121e082e5e4bb79f49e06c5e6b4451f"
val verifyUpdaterArtifact = tasks.register("verifyUpdaterArtifact") {
    group = "verification"
    doLast {
        val dep = dependencies.create("dev.n2k02:updater:$verifiedUpdaterVersion@aar")
        val original = configurations.detachedConfiguration(dep).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256")
        original.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        check(sha == verifiedUpdaterChecksum) { "Updater AAR checksum mismatch" }
        ZipFile(original).use { aar ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
                check(aar.getEntry("jni/$abi/libn2k02_updater_metadata.so") == null) { "Obsolete updater native metadata present: $abi" }
        }
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val result = configurations.getByName(name).incoming.resolutionResult
            val components = result.allComponents.mapNotNull { it.moduleVersion }
            check(components.none { it.group == "dev.n2k02" && it.name == "networkcore-updater" }) { "$name must retain full NetworkCore for product images" }
            check(components.none { it.group == "dev.rikka.shizuku" }) { "$name must not include obsolete updater Shizuku code" }
            val up = components.filter { it.group == "dev.n2k02" && it.name == "updater" }.map { it.version }.distinct()
            val core = components.filter { it.group == "dev.n2k02" && it.name == "networkcore" }.map { it.version }.distinct()
            check(up == listOf(verifiedUpdaterVersion)) { "$name must resolve exact verified updater: $up" }
            check(core == listOf(networkCoreVersion)) { "$name must resolve exact verified NetworkCore: $core" }
            // Updater declares implementation(networkcore), so its edge is exposed at runtime.
            if (name.endsWith("RuntimeClasspath")) {
                val edges = result.allDependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                    .filter { edge ->
                        val from = edge.from.moduleVersion
                        val requested = edge.requested as? org.gradle.api.artifacts.component.ModuleComponentSelector
                        from?.let { it.group == "dev.n2k02" && it.name == "updater" } == true &&
                            requested != null && requested.group == "dev.n2k02" && requested.module == "networkcore"
                    }
                check(edges.isNotEmpty() && edges.all { edge ->
                    val requested = edge.requested as org.gradle.api.artifacts.component.ModuleComponentSelector
                    requested.version == networkCoreVersion && edge.selected.moduleVersion?.let { it.group == "dev.n2k02" && it.name == "networkcore" && it.version == networkCoreVersion } == true
                }) { "$name must resolve updater's exact declared NetworkCore edge" }
                logger.lifecycle("$name verified updater's declared NetworkCore edge $networkCoreVersion")
            }
            logger.lifecycle("$name verified updater $verifiedUpdaterVersion and NetworkCore $networkCoreVersion")
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyUpdaterArtifact, verifyNetworkCoreArtifact)
}

verifySharedUpdaterVersion.configure { dependsOn(verifyUpdaterArtifact, verifyNetworkCoreArtifact) }


// Independently verified publication and signed consumer (Theme PR #26, run 53113117843).
// Only the reviewed theme and updater modules are forced; the NetworkCore/Material3 guards remain.
val dashboardThemeVersion = "0.1.0-exp-bbf520932885"
val dashboardThemeSha256 = "dcb9757972cdc9c35683446157456371b9269a3ceb307e1c4f830e2b3878b812"
configurations.configureEach {
    resolutionStrategy.force("dev.n2k02:theme:$dashboardThemeVersion", "dev.n2k02:updater:0.1.0-exp-3de2e7f2c331")
}
val verifyDashboardThemeArtifact = tasks.register("verifyDashboardThemeArtifact") {
    group = "verification"
    doLast {
        val artifact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:theme:$dashboardThemeVersion@aar")
        ).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == dashboardThemeSha256) { "Shared dashboard Theme AAR checksum mismatch" }
        println("Verified immutable dashboard Theme AAR $dashboardThemeVersion")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyDashboardThemeArtifact)
}
