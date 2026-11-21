import com.android.build.gradle.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        pluginManager.apply("org.jetbrains.kotlin.android")

        extensions.configure<LibraryExtension> {
            compileSdk = libs.findVersion("compileSdk").get().toString().toInt()
            defaultConfig {
                minSdk = libs.findVersion("minSdk").get().toString().toInt()
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_21
                targetCompatibility = JavaVersion.VERSION_21
            }
            testOptions {
                unitTests.isIncludeAndroidResources = true
            }
            lint {
                warningsAsErrors = true
                abortOnError = true
                disable.addAll(
                    listOf(
                        "GradleDependency",
                        "NewerVersionAvailable",
                        "AndroidGradlePluginVersion",
                        "ObsoleteSdkInt",
                    ),
                )
            }
        }
        configureQualityAndTesting(isAndroid = true)
    }
}
