plugins {
    id("phoneautopilot.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:nlu"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.javax.inject)
}
