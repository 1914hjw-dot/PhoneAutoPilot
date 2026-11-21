plugins {
    id("phoneautopilot.android.library")
    id("phoneautopilot.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.phoneautopilot.core.agent"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:nlu"))
    implementation(project(":core:prompt"))
    implementation(project(":core:policy"))
    implementation(project(":core:audit"))
    implementation(project(":core:memory"))
    implementation(project(":core:llm-api"))
    implementation(project(":core:datastore"))
    implementation(project(":core:database"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
    testImplementation(project(":core:testing"))
}
