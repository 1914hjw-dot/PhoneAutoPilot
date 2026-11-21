plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.diagnostics"
}

dependencies {
    implementation(project(":core:a11y"))
    implementation(project(":core:llm-api"))
    implementation(project(":core:llm-runtime"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    testImplementation(project(":core:testing"))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
