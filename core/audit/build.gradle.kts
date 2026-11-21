plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
}

android {
    namespace = "com.phoneautopilot.core.audit"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
    testImplementation(project(":core:testing"))
}
