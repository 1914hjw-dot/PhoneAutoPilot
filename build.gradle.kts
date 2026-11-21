plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false
}

// Enforce module boundary rules from PLAN.md §6
tasks.register("verifyModuleBoundaries") {
    group = "verification"
    description = "Verifies architectural module dependency rules"
    doLast {
        val buildFiles = fileTree(rootDir) {
            include("core/**/build.gradle.kts", "feature/**/build.gradle.kts")
        }
        val errors = mutableListOf<String>()
        buildFiles.forEach { file ->
            val rel = file.relativeTo(rootDir).path.replace("\\", "/")
            val text = file.readText()
            if (rel.startsWith("feature/")) {
                val crossFeatureRegex = Regex("""project\(":feature:[^"]+"\)""")
                crossFeatureRegex.findAll(text).forEach { match ->
                    errors += "$rel must not depend on another feature module: ${match.value}"
                }
            }
            if (rel == "core/policy/build.gradle.kts") {
                if (text.contains("\":feature:")) {
                    errors += "$rel must not depend on any feature module"
                }
            }
            if (rel == "core/model/build.gradle.kts") {
                if (text.contains("com.android")) {
                    errors += "$rel must stay pure Kotlin without Android dependencies"
                }
            }
        }
        if (errors.isNotEmpty()) {
            throw GradleException("Module boundary violations:\n" + errors.joinToString("\n"))
        }
    }
}
