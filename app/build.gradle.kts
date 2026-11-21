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

// P0-7: Fail build immediately if any network permission creeps into the merged manifest.
val verifyNoNetworkPermission = tasks.register("verifyNoNetworkPermission") {
    group = "verification"
    description = "Fails the build if merged manifests contain INTERNET or ACCESS_NETWORK_STATE."
    dependsOn("processDebugMainManifest", "processReleaseMainManifest")
    doLast {
        val forbidden = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )
        val manifestDirs = listOf(
            layout.buildDirectory
                .file("intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
                .get()
                .asFile,
            layout.buildDirectory
                .file("intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml")
                .get()
                .asFile,
        )
        val violations = mutableListOf<String>()
        manifestDirs.forEach { manifestFile ->
            if (!manifestFile.exists()) {
                throw GradleException("Merged manifest missing at ${manifestFile.absolutePath}")
            }
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
            val perms = doc.getElementsByTagName("uses-permission")
            for (i in 0 until perms.length) {
                val name = perms.item(i).attributes?.getNamedItem("android:name")?.nodeValue
                if (name != null && name in forbidden) {
                    violations += "${manifestFile.name}: forbidden permission $name"
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException("Zero-network verification failed:\n" + violations.joinToString("\n"))
        }
    }
}

tasks.named("check").configure {
    dependsOn(verifyNoNetworkPermission)
    dependsOn(rootProject.tasks.named("verifyModuleBoundaries"))
}
