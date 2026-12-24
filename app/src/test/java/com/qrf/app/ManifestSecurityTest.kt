package com.qrf.app

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class ManifestSecurityTest {
    @Test
    fun `merged manifest never declares INTERNET permission`() {
        val merged = File("build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml")
        require(merged.exists()) { "Run processDebugManifest before ManifestSecurityTest" }
        assertFalse(
            "INTERNET permission must never be present in QRF",
            merged.readText().contains("android.permission.INTERNET")
        )
    }

    @Test
    fun `merged manifest never declares READ_PHONE_STATE permission`() {
        val merged = File("build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml")
        require(merged.exists()) { "Run processDebugManifest before ManifestSecurityTest" }
        assertFalse(
            "READ_PHONE_STATE permission must never be present in QRF",
            merged.readText().contains("android.permission.READ_PHONE_STATE")
        )
    }
}
