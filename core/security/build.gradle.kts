plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
}

android {
    namespace = "com.phoneautopilot.core.security"
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.timber)
}
