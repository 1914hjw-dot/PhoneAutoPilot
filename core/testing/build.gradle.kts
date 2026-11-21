plugins {
    id("phoneautopilot.android.library")
}

android {
    namespace = "com.phoneautopilot.core.testing"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:agent"))
    implementation(project(":core:policy"))
    implementation(project(":core:datastore"))
    implementation(project(":core:database"))
    implementation(project(":core:llm-api"))
    implementation(libs.junit.jupiter.api)
    implementation(libs.junit4)
    implementation(libs.truth)
    implementation(libs.kotlinx.coroutines.test)
    implementation(libs.kotlinx.serialization.json)
}
