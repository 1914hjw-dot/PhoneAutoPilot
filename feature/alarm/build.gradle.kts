plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.alarm"
}

dependencies {
    implementation(project(":core:nlu"))
    implementation(project(":core:prompt"))
    testImplementation(project(":core:testing"))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
