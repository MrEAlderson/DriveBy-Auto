// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
}

/**
 * With a keystore.properties (not in git), debug builds are signed with that key, so they install
 * over signed builds and back. That includes :aahook, whose APK :app bundles and compares with the
 * installed one. Without the file, or with a value left empty, Android's debug key signs them.
 */
val keystoreFile = file("keystore.properties")
val keystore = java.util.Properties().apply {
    if (keystoreFile.exists()) keystoreFile.reader().use(::load)
}
val keystoreKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")

if (keystoreKeys.all { !keystore.getProperty(it).isNullOrBlank() }) {
    subprojects {
        plugins.withId("com.android.application") {
            extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
                signingConfigs.getByName("debug") {
                    storeFile = rootProject.file(keystore.getProperty("storeFile"))
                    storePassword = keystore.getProperty("storePassword")
                    keyAlias = keystore.getProperty("keyAlias")
                    keyPassword = keystore.getProperty("keyPassword")
                }
            }
        }
    }
} else if (keystoreFile.exists()) {
    logger.warn("keystore.properties is incomplete: signing with Android's debug key.")
}
