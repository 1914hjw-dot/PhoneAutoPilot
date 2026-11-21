plugins {
    id("phoneautopilot.android.library")
}

android {
    namespace = "com.phoneautopilot.core.llm.api"
    buildFeatures {
        aidl = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.kotlinx.coroutines.core)
}
