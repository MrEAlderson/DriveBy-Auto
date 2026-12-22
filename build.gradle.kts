// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
}

/**
 * Version of :app and of the :aahook it bundles. The release workflow passes the release's tag as
 * appVersion (see .github/workflows/build.yml); the app compares its version with the tag of the
 * latest release to find updates.
 */
val versionName = providers.gradleProperty("appVersion").orNull?.removePrefix("v")?.ifBlank { null }
    ?: providers.gradleProperty("testauto.versionName").get()
extra["appVersionName"] = versionName
// 1.2.3 -> 10203
extra["appVersionCode"] = versionName.substringBefore('-').split('.')
    .let { parts -> (0..2).fold(0) { code, i -> code * 100 + (parts.getOrNull(i)?.toIntOrNull() ?: 0) } }

/**
 * With a keystore.properties (not in git), debug and release builds are signed with that key, so they
 * install over each other. That includes :aahook, whose APK :app bundles and compares with the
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
