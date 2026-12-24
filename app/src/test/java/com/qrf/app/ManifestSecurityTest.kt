package com.qrf.app

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class ManifestSecurityTest {
    private val debugManifest = File("build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml")
    private val releaseManifest = File("build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")

    private fun manifestsToCheck(): List<Pair<String, File>> {
        require(debugManifest.exists()) { "Run processDebugManifest before ManifestSecurityTest" }
        require(releaseManifest.exists()) { "Run processReleaseManifest before ManifestSecurityTest" }
        return listOf(
            "debug" to debugManifest,
            "release" to releaseManifest
        )
    }

    @Test
    fun `merged manifest never declares INTERNET permission`() {
        for ((variant, manifest) in manifestsToCheck()) {
            assertFalse(
                "INTERNET permission must never be present in QRF ($variant)",
                manifest.readText().contains("android.permission.INTERNET")
            )
        }
    }

    @Test
    fun `merged manifest never declares READ_PHONE_STATE permission`() {
        for ((variant, manifest) in manifestsToCheck()) {
            assertFalse(
                "READ_PHONE_STATE permission must never be present in QRF ($variant)",
                manifest.readText().contains("android.permission.READ_PHONE_STATE")
            )
        }
    }
}
