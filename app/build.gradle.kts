import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Hermes shell-only build: no bundled environment, images or packages.
// The runtime is installed on first launch by the in-app引导 into official Hermes.
val localInputs = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val releaseSigningFile = rootProject.file(providers.gradleProperty("releaseSigningProperties").orNull
    ?: providers.environmentVariable("HERMES_RELEASE_SIGNING_PROPERTIES").orNull
    ?: "signing/release.properties")
val releaseSigning = Properties().apply {
    if (releaseSigningFile.isFile) releaseSigningFile.inputStream().use { load(it) }
}
val nativeLibs = (providers.gradleProperty("nativeLibsDir").orNull ?: localInputs.getProperty("nativeLibsDir"))?.let { file(it) }

// Empty by default: 首启引导负责安装官方 Hermes 发行版；这些 BuildConfig 字段保留仅为源码兼容。
val updateCatalogUrl = providers.gradleProperty("updateCatalogUrl")
    .getOrElse("https://api.github.com/repos/NousResearch/hermes-agent/releases/latest")
val managerCatalogUrl = providers.gradleProperty("managerCatalogUrl")
    .getOrElse("https://api.github.com/repos/zengxu7766-hub/Hermes-mobile/releases/latest")
val appVersionCode = providers.gradleProperty("appVersionCode").getOrElse("10001").toInt()
val appVersionName = providers.gradleProperty("appVersionName").getOrElse("1.0.0-shell")
require(appVersionCode > 0 && appVersionName.matches(Regex("[a-zA-Z0-9._+-]{1,100}"))) { "Invalid app release version" }

android {
    namespace = "io.hermes.android"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.hermes.android" + providers.gradleProperty("verificationSuffix").getOrElse("")
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        manifestPlaceholders["appLabel"] = "@string/app_name"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "UPDATE_CATALOG_URL", "\"${updateCatalogUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        buildConfigField("String", "UPDATE_PUBLIC_KEY", "\"\"")
        buildConfigField("String", "MANAGER_CATALOG_URL", "\"${managerCatalogUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        buildConfigField("String", "HERMES_INSTALL_CHANNEL", "\"stable\"")
        buildConfigField("String", "HERMES_INSTALL_URL", "\"https://hermes-agent.nousresearch.com/install.sh\"")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    bundle.language.enableSplit = false
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    if (releaseSigning.isNotEmpty()) {
        val required = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        require(required.all { !releaseSigning.getProperty(it).isNullOrBlank() }) { "Signing config incomplete" }
        val keyStore = releaseSigningFile.parentFile.resolve(releaseSigning.getProperty("storeFile"))
        require(keyStore.isFile) { "Release keystore not found" }
        val identity = signingConfigs.create("managerRelease") {
            storeFile = keyStore
            storeType = "PKCS12"
            storePassword = releaseSigning.getProperty("storePassword")
            keyAlias = releaseSigning.getProperty("keyAlias")
            keyPassword = releaseSigning.getProperty("keyPassword")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        buildTypes.getByName("release").signingConfig = identity
    }
    packaging {
        jniLibs.useLegacyPackaging = true
        resources.merges += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/NOTICE")
    }
    androidResources { noCompress += "bin" }
    // 单一 flavor：不再有 bundled 离线镜像。BUNDLED_RUNTIME 恒为 false，
    // UI 因此停留在"等待初始化"引导态；首启引导安装官方 Hermes。
    flavorDimensions += "runtime"
    productFlavors {
        create("bootstrap") {
            dimension = "runtime"
            buildConfigField("boolean", "BUNDLED_RUNTIME", "false")
            manifestPlaceholders["appLabel"] = "Hermes"
        }
    }
    sourceSets.getByName("main").assets.srcDir("src/main/assets")
    nativeLibs?.let { sourceSets.getByName("main").jniLibs.setSrcDirs(listOf(it)) }
    providers.gradleProperty("onlineVerificationResources").orNull?.let {
        sourceSets.getByName("debug").res.srcDir(file(it))
    }
    providers.gradleProperty("managerVerificationAssets").orNull?.let {
        sourceSets.getByName("androidTest").assets.srcDir(file(it))
    }
}

// 不再校验已删除的离线镜像 / lock / npm 包完整性。
tasks.named("preBuild").configure { doLast { /* shell-only: no offline assets to verify */ } }

tasks.register("collectReleaseDependencyMetadata") {
    val destination = layout.buildDirectory.dir("distribution/android-dependencies")
    outputs.dir(destination)
    outputs.upToDateWhen { false }
    doLast {
        val target = destination.get().asFile.apply { mkdirs() }
        val artifacts = configurations.getByName("bootstrapReleaseRuntimeClasspath").resolvedConfiguration.resolvedArtifacts
        val records = artifacts.sortedBy { it.moduleVersion.id.toString() + it.name }.map { artifact ->
            val id = artifact.moduleVersion.id
            val hash = MessageDigest.getInstance("SHA-256").digest(artifact.file.readBytes())
                .joinToString("") { "%02x".format(it) }
            listOf(id.group, id.name, id.version, artifact.extension, hash).joinToString("\t")
        }.distinct()
        target.resolve("artifacts.tsv").writeText(records.joinToString("\n", postfix = "\n"))
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.commonmark:commonmark:0.24.0")
    implementation("org.apache.sshd:sshd-core:2.20.0")
    implementation("org.slf4j:slf4j-nop:2.0.17")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
}
