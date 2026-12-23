package com.localgallery.data.remote

import java.security.MessageDigest
import java.security.cert.X509Certificate

/**
 * Connection settings for one NAS profile. [baseUrl] is the sync root: the folder the credentials map to.
 * Nothing in the app assumes a fixed folder name below it.
 */
data class NasConfig(
    val baseUrl: String,
    val username: String,
    val password: String,
    /** Allow plain `http://`. Off by default because the password would cross the network unencrypted. */
    val allowCleartext: Boolean = false,
    /** SHA-256 fingerprint of the one self-signed certificate the user chose to trust, if any. */
    val trustedFingerprint: String? = null,
) {
    // Keep the password out of logs and crash reports.
    override fun toString() = "NasConfig(baseUrl=$baseUrl, username=$username, password=***, " +
        "allowCleartext=$allowCleartext, trustedFingerprint=$trustedFingerprint)"
}

fun ByteArray.sha256Fingerprint(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString(":") { "%02X".format(it) }

fun X509Certificate.fingerprint(): String = encoded.sha256Fingerprint()

fun X509Certificate.toInfo(nowMillis: Long): CertificateInfo = CertificateInfo(
    sha256 = fingerprint(),
    subject = subjectX500Principal.name,
    notBeforeMillis = notBefore.time,
    notAfterMillis = notAfter.time,
    expired = notAfter.time < nowMillis || notBefore.time > nowMillis,
    selfSigned = subjectX500Principal == issuerX500Principal,
)

/** Normalises user-typed fingerprints (case, separators, spaces) for comparison. */
fun normalizeFingerprint(value: String): String =
    value.filter { it.isLetterOrDigit() }.uppercase().chunked(2).joinToString(":")
