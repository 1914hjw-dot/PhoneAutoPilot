import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    id("phoneautopilot.android.application")
    id("phoneautopilot.android.compose")
    id("phoneautopilot.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.phoneautopilot"

    defaultConfig {
        applicationId = "com.phoneautopilot"
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Uses debug keystore for local sideload verification unless keystore.properties is configured.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // eval/ 골든셋(JSONL)은 실기기 LLM 판단 벤치마크 테스트에서만 쓰는 테스트 자산이다(APK 미포함).
    sourceSets.getByName("androidTest") {
        assets.srcDir(rootProject.file("eval"))
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:security"))
    implementation(project(":core:llm-api"))
    implementation(project(":core:llm-runtime"))
    implementation(project(":core:nlu"))
    implementation(project(":core:prompt"))
    implementation(project(":core:agent"))
    implementation(project(":core:policy"))
    implementation(project(":core:audit"))
    implementation(project(":core:memory"))
    implementation(project(":core:a11y"))
    implementation(project(":core:voice"))
    implementation(project(":core:designsystem"))

    implementation(project(":feature:chat"))
    implementation(project(":feature:assistant-overlay"))
    implementation(project(":feature:confirmation"))
    implementation(project(":feature:calendar"))
    implementation(project(":feature:tasks"))
    implementation(project(":feature:alarm"))
    implementation(project(":feature:kakao"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:diagnostics"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.google.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)

    testImplementation(project(":core:testing"))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.uiautomator)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(libs.androidx.room.ktx)
    androidTestImplementation(libs.truth)
}

// ADR-007: Enforce model-download-only HTTPS isolation across manifests, sources, and dependencies.
val verifyNetworkIsolation = tasks.register("verifyNetworkIsolation") {
    group = "verification"
    description = "Verifies ADR-007 network isolation: HTTPS-only, single ModelDownloadHttpClient, zero HTTP/telemetry SDKs."
    dependsOn("processDebugMainManifest", "processReleaseMainManifest")
    val projectRoot = rootProject.projectDir
    val debugManifestFile = layout.buildDirectory
        .file("intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
    val releaseManifestFile = layout.buildDirectory
        .file("intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml")
    doLast {
        val violations = mutableListOf<String>()
        val forbiddenPerms = setOf(
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_WIFI_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
        )
        listOf(debugManifestFile.get().asFile, releaseManifestFile.get().asFile).forEach { manifestFile ->
            if (!manifestFile.exists()) {
                throw GradleException("Merged manifest missing at ${manifestFile.absolutePath}")
            }
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
            val perms = doc.getElementsByTagName("uses-permission")
            for (i in 0 until perms.length) {
                val name = perms.item(i).attributes?.getNamedItem("android:name")?.nodeValue
                if (name != null && name in forbiddenPerms) {
                    violations += "${manifestFile.name}: forbidden network permission $name"
                }
            }
            val appNode = doc.getElementsByTagName("application").item(0)
            val cleartextAttr = appNode?.attributes?.getNamedItem("android:usesCleartextTraffic")?.nodeValue
            val secConfigAttr = appNode?.attributes?.getNamedItem("android:networkSecurityConfig")?.nodeValue
            if (cleartextAttr != "false") {
                violations += "${manifestFile.name}: android:usesCleartextTraffic must be false"
            }
            if (secConfigAttr.isNullOrBlank()) {
                violations += "${manifestFile.name}: android:networkSecurityConfig must be configured"
            }
        }

        val forbiddenPatterns = listOf("import java.net.", "import javax.net.", "HttpURLConnection")
        val alwaysForbidden = listOf("import okhttp3.", "import retrofit2.", "kotlinx.coroutines.GlobalScope")
        projectRoot.walkTopDown()
            .filter { file ->
                file.isFile &&
                    file.extension == "kt" &&
                    file.path.replace("\\", "/").contains("/src/main/") &&
                    !file.path.replace("\\", "/").contains("/build/")
            }
            .forEach { ktFile ->
                val rel = ktFile.relativeTo(projectRoot).path.replace("\\", "/")
                val text = ktFile.readText()
                alwaysForbidden.forEach { pattern ->
                    if (text.contains(pattern)) violations += "$rel contains forbidden symbol: $pattern"
                }
                if (!rel.endsWith("/ModelDownloadHttpClient.kt")) {
                    forbiddenPatterns.forEach { pattern ->
                        if (text.contains(pattern)) violations += "$rel must not perform network I/O ($pattern)"
                    }
                }
            }

        val bannedGroups = setOf(
            "com.squareup.okhttp3",
            "com.squareup.retrofit2",
            "io.ktor",
            "com.android.volley",
            "com.google.firebase",
        )
        listOf("debugRuntimeClasspath", "releaseRuntimeClasspath").forEach { configName ->
            configurations.getByName(configName).incoming.resolutionResult.allComponents.forEach { component ->
                val modId = component.id as? ModuleComponentIdentifier
                if (modId != null && modId.group in bannedGroups) {
                    violations += "$configName contains banned network/telemetry artifact: ${modId.group}:${modId.module}:${modId.version}"
                }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException("ADR-007 network isolation verification failed:\n" + violations.joinToString("\n"))
        }
    }
}

tasks.named("check").configure {
    dependsOn(verifyNetworkIsolation)
    dependsOn(rootProject.tasks.named("verifyModuleBoundaries"))
}
