package com.qrf.app.domain.model

/**
 * A distinct messaging app instance or OS user profile (e.g., Main WhatsApp vs Dual WhatsApp).
 */
data class SourceAccount(
    val id: Long,
    val packageName: String,
    val profileId: Int,
    val label: String,
    val badge: String,
    val captureEnabled: Boolean,
    val dismissOriginal: Boolean
)
