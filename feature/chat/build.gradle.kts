plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.chat"
}

dependencies {
    implementation(project(":core:audit"))
    implementation(project(":core:database"))
    implementation(project(":core:memory"))
    implementation(project(":core:voice"))
    implementation(project(":core:datastore"))
    testImplementation(project(":core:testing"))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
