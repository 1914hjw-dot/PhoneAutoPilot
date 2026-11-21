plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.confirmation"
}

dependencies {
    implementation(project(":core:policy"))
    testImplementation(project(":core:testing"))
}
