plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
}

android {
    namespace = "com.phoneautopilot.core.voice"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:nlu"))
    implementation(project(":core:datastore"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
