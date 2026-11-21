plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
}

android {
    namespace = "com.phoneautopilot.core.common"
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)
}
