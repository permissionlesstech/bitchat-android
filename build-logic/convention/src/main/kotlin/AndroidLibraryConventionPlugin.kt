import com.android.build.api.dsl.LibraryExtension
import com.bitchat.convention.int
import com.bitchat.convention.libs
import com.bitchat.convention.version
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Baseline Android library configuration matching :app's SDK, build-tools, Java 11 bytecode,
 * and JDK 21 toolchain pins so reproducible container builds stay identical.
 */
class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")

        extensions.configure<LibraryExtension> {
            compileSdk = libs.int("compileSdk")
            buildToolsVersion = libs.version("buildTools")
            defaultConfig {
                minSdk = libs.int("minSdk")
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_11
                targetCompatibility = JavaVersion.VERSION_11
            }
            lint {
                lintConfig = rootProject.file("lint.xml")
                abortOnError = true
                checkReleaseBuilds = false
            }
        }

        extensions.configure<KotlinAndroidProjectExtension> {
            jvmToolchain(21)
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_11)
                freeCompilerArgs.addAll(STRICT_KOTLIN_WARNING_ARGS)
            }
        }
    }

    private companion object {
        val STRICT_KOTLIN_WARNING_ARGS = listOf(
            "-Xwarning-level=ARRAY_EQUALITY_OPERATOR_CAN_BE_REPLACED_WITH_CONTENT_EQUALS:error",
            "-Xwarning-level=EXTENSION_SHADOWED_BY_MEMBER:error",
            "-Xwarning-level=SENSELESS_COMPARISON:error",
            "-Xwarning-level=SENSELESS_NULL_IN_WHEN:error",
            "-Xwarning-level=UNUSED_EXPRESSION:error",
            "-Xwarning-level=UNREACHABLE_CODE:error",
            "-Xwarning-level=USELESS_ELVIS:error",
            "-Xwarning-level=UNNECESSARY_NOT_NULL_ASSERTION:error",
            "-Xwarning-level=UNNECESSARY_SAFE_CALL:error",
            "-Xwarning-level=USELESS_CAST:error",
            "-Xwarning-level=CAST_NEVER_SUCCEEDS:error",
            "-Xwarning-level=UNCHECKED_CAST:error",
            "-Xwarning-level=REDUNDANT_CALL_OF_CONVERSION_METHOD:error",
        )
    }
}
