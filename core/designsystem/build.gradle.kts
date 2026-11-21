plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.compose")
}

android {
    namespace = "com.phoneautopilot.core.designsystem"
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)
}
