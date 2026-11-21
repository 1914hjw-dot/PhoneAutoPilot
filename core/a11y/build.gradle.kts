plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.phoneautopilot.core.a11y"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
}
