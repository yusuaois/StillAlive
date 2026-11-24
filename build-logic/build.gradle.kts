import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "com.yusuaois.stillalive.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Implementation dependencies, so the newer Kotlin Gradle plugin wins over the one AGP depends on.
    implementation(libs.android.gradlePlugin)
    implementation(libs.kotlin.gradlePlugin)
    implementation(libs.compose.gradlePlugin)
    implementation(libs.serialization.gradlePlugin)
    implementation(libs.ksp.gradlePlugin)
    implementation(libs.hilt.gradlePlugin)

    testImplementation(libs.junit4)
    testImplementation(libs.truth)
}

gradlePlugin {
    plugins {
        register("root") {
            id = "stillalive.root"
            implementationClass = "com.yusuaois.stillalive.buildlogic.RootConventionPlugin"
        }
        register("jvmLibrary") {
            id = "stillalive.jvm.library"
            implementationClass = "com.yusuaois.stillalive.buildlogic.JvmLibraryConventionPlugin"
        }
        register("androidLibrary") {
            id = "stillalive.android.library"
            implementationClass = "com.yusuaois.stillalive.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidApplication") {
            id = "stillalive.android.application"
            implementationClass = "com.yusuaois.stillalive.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidCompose") {
            id = "stillalive.android.compose"
            implementationClass = "com.yusuaois.stillalive.buildlogic.AndroidComposeConventionPlugin"
        }
        register("hiltAndroid") {
            id = "stillalive.hilt.android"
            implementationClass = "com.yusuaois.stillalive.buildlogic.HiltAndroidConventionPlugin"
        }
        register("hiltJvm") {
            id = "stillalive.hilt.jvm"
            implementationClass = "com.yusuaois.stillalive.buildlogic.HiltJvmConventionPlugin"
        }
        register("serialization") {
            id = "stillalive.serialization"
            implementationClass = "com.yusuaois.stillalive.buildlogic.SerializationConventionPlugin"
        }
        register("plugin") {
            id = "stillalive.plugin"
            implementationClass = "com.yusuaois.stillalive.buildlogic.FeaturePluginConventionPlugin"
        }
    }
}
