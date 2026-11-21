plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.phoneautopilot.core.policy"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:datastore"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
}
