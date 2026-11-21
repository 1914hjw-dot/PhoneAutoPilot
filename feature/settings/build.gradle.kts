plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.settings"
}

dependencies {
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:security"))
    implementation(project(":core:audit"))
    implementation(project(":core:memory"))
    implementation(project(":core:llm-api"))
    implementation(project(":core:llm-runtime"))
    implementation(project(":core:voice"))
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    testImplementation(project(":core:testing"))
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.room.ktx)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
