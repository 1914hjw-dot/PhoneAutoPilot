plugins {
    id("phoneautopilot.android.feature")
}

android {
    namespace = "com.phoneautopilot.feature.tasks"
}

dependencies {
    implementation(project(":core:nlu"))
    implementation(project(":core:prompt"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    testImplementation(project(":core:testing"))
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.room.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
