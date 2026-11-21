plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.phoneautopilot.core.datastore"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
