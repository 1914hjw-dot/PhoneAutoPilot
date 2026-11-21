plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.calendar"
}

dependencies {
    implementation(project(":core:nlu"))
    implementation(project(":core:prompt"))
    implementation(project(":core:datastore"))
    testImplementation(project(":core:testing"))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
