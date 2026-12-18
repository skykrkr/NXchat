plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// ── 许可文本 assets：唯一来源是仓库根的 LICENSE 与 THIRD-PARTY-NOTICES.md ─────────────────────
// 构建时把两份根文件同步到 layout.buildDirectory 下的生成目录，再通过 android sourceSets 接进
// assets；不在 app/src/main/assets 提交副本，根文件一改（例如润色第三方声明文案）打包产物自动跟随。
val licenseAssetsDir = layout.buildDirectory.dir("generated/licenseAssets")

val syncLicenseAssets = tasks.register<Sync>("syncLicenseAssets") {
    group = "build"
    description = "把仓库根的 LICENSE 与 THIRD-PARTY-NOTICES.md 同步到生成的 assets/licenses 目录"
    from(rootProject.file("LICENSE")) {
        into("licenses")
    }
    from(rootProject.file("THIRD-PARTY-NOTICES.md")) {
        into("licenses")
    }
    into(licenseAssetsDir)
}

// ── 发布签名 ────────────────────────────────────────────────────────────────
// 发布签名仅在提供 NXCHAT_* 环境变量时启用：密钥库路径与口令都非空才创建 release signingConfig。
// 密钥与口令不入库（也不要写进 gradle.properties 或 local.properties）；未提供时 assembleRelease
// 仍可执行并产出未签名 APK，assembleDebug 不受影响。
val nxReleaseKeystorePath: String? = System.getenv("NXCHAT_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val nxReleaseKeystorePassword: String? = System.getenv("NXCHAT_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val nxReleaseKeyAlias: String = System.getenv("NXCHAT_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "nxchat"
val nxReleaseKeyPassword: String = System.getenv("NXCHAT_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: nxReleaseKeystorePassword.orEmpty()

android {
    namespace = "com.namezx.nxchat"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.namezx.nxchat"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        if (nxReleaseKeystorePath != null && nxReleaseKeystorePassword != null) {
            create("release") {
                storeFile = file(nxReleaseKeystorePath)
                storePassword = nxReleaseKeystorePassword
                keyAlias = nxReleaseKeyAlias
                keyPassword = nxReleaseKeyPassword
                // 明确启用 v2 与 v3 签名方案（Android 8.0+ 设备可校验 v2，较新系统同时校验 v3）。
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
        // 开发期抓取（ChatDump）的目录要拼外部私有路径，靠 BuildConfig.APPLICATION_ID 拿包名，
        // 省得在源码里再写一遍 applicationId。抓取实现本身只在 debug 源集里编译。
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }

    // 生成目录作为 assets 源：关于页从 assets/licenses/ 读取 LICENSE 与 THIRD-PARTY-NOTICES.md。
    sourceSets["main"].assets.srcDir(licenseAssetsDir)
}

// 生成 assets 必须在读取 assets 的任务之前跑完：打包（merge*Assets）、预构建与 JVM 单测
// （单测里校验生成副本与仓库根文件逐字一致）。
tasks.named("preBuild") { dependsOn(syncLicenseAssets) }
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(syncLicenseAssets)
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach { dependsOn(syncLicenseAssets) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // schema 迁移验证用：JVM 单测里跑真 SQLite（Room 自己的 migrate 要用 android.database，
    // 没有 Robolectric 跑不起来；驱动换成同一个引擎，跑的仍是 ChatDb 里那批 SQL 字符串）。
    testImplementation("org.xerial:sqlite-jdbc:3.46.1.3")
}
