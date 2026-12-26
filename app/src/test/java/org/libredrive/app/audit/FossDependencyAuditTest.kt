package org.libredrive.app.audit

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FossDependencyAuditTest {

    @Test
    fun buildFilesContainZeroProprietaryPlayServicesOrFirebaseDependencies() {
        val projectDir = resolveProjectRoot()
        val versionCatalog = File(projectDir, "gradle/libs.versions.toml")
        val appBuild = File(projectDir, "app/build.gradle.kts")

        assertTrue("gradle/libs.versions.toml must exist at ${versionCatalog.absolutePath}", versionCatalog.exists())
        assertTrue("app/build.gradle.kts must exist", appBuild.exists())

        val combined = versionCatalog.readText() + "\n" + appBuild.readText()
        val forbiddenTokens = listOf(
            "com.google.android.gms",
            "com.google.firebase",
            "play-services",
            "crashlytics",
            "com.google.android.play",
            "firebase-analytics",
        )
        forbiddenTokens.forEach { token ->
            assertFalse(
                "Forbidden proprietary dependency token '$token' found in build configuration!",
                combined.contains(token, ignoreCase = true),
            )
        }
    }

    private fun resolveProjectRoot(): File {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            if (File(dir, "gradle/libs.versions.toml").exists()) return dir
            dir = dir.parentFile
        }
        return File(".").canonicalFile
    }
}
