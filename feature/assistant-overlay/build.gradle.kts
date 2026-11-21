plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.overlay"
}

dependencies {
    implementation(project(":core:voice"))
    implementation(project(":core:datastore"))
    testImplementation(project(":core:testing"))
}
