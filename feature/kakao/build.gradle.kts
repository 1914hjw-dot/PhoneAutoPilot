plugins {
    id("phoneautopilot.android.feature")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.phoneautopilot.feature.kakao"
}

dependencies {
    implementation(project(":core:a11y"))
    implementation(project(":core:nlu"))
    implementation(project(":core:memory"))
    implementation(project(":core:database"))
    implementation(project(":core:llm-api"))
    implementation(project(":core:prompt"))
    implementation(project(":core:datastore"))
    implementation(libs.androidx.core.ktx)
    testImplementation(project(":core:testing"))
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.room.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
