plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
}

android {
    namespace = "com.phoneautopilot.core.memory"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:nlu"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)
    testImplementation(project(":core:testing"))
}
