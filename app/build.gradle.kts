plugins {
    id("stillalive.android.application")
    id("stillalive.android.compose")
    id("stillalive.hilt.android")
    id("stillalive.serialization")
}

android {
    namespace = "com.yusuaois.stillalive"

    defaultConfig {
        applicationId = "com.yusuaois.stillalive"
        versionCode = 1
        versionName = "0.1.0"
    }

    androidResources {
        generateLocaleConfig = true
    }

    packaging {
        resources {
            excludes += setOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties")
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.pluginApi)
    implementation(projects.core.ml)
    implementation(projects.core.sensing)
    implementation(projects.core.datahub)
    implementation(projects.core.notify)
    implementation(projects.core.pluginHost)
    implementation(projects.core.scripting)
    implementation(projects.core.runtime)
    implementation(projects.core.database)
    implementation(projects.core.permissions)
    implementation(projects.core.platform)
    implementation(projects.core.ui)

    implementation(projects.feature.sedentary)
    implementation(projects.feature.hydration)
    implementation(projects.feature.activity)
    implementation(projects.feature.export)
    implementation(projects.feature.safety)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.compose.material.icons.core)

    testImplementation(projects.core.testing)
}

val dataContract = layout.projectDirectory.file("../docs/data-contract.md")
val appAssets = layout.projectDirectory.dir("src/main/assets")
tasks.withType<Test>().configureEach {
    inputs.file(dataContract).withPropertyName("dataContract").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("stillalive.dataContract", dataContract.asFile.absolutePath)
    systemProperty("stillalive.assetsDir", appAssets.asFile.absolutePath)
}
