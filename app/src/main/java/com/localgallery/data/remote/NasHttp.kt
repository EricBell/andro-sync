package com.localgallery.data.remote

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Thrown from the trust manager so the failing certificate can be shown to the user. */
internal class UntrustedCertificateException(val certificate: X509Certificate, cause: Throwable?) :
    CertificateException("Server certificate is not trusted", cause)

/**
 * Normal certificate validation, plus one exception: a certificate whose SHA-256 fingerprint the user explicitly
 * trusted is accepted as-is (self-signed, expired or not). There is deliberately no "trust everything" mode, and
 * a changed certificate is rejected again.
 */
internal class PinningTrustManager(
    pinnedFingerprint: String?,
    private val delegate: X509TrustManager,
) : X509TrustManager {
    private val pinned = pinnedFingerprint?.let(::normalizeFingerprint)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("The server sent no certificate")
        if (pinned != null && normalizeFingerprint(leaf.fingerprint()) == pinned) return
        try {
            delegate.checkServerTrusted(chain, authType)
        } catch (e: CertificateException) {
            throw UntrustedCertificateException(leaf, e)
        }
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        delegate.checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
}

internal object NasHttp {
    /**
     * Builds the HTTP client for one NAS profile. Redirects are not followed (credentials must only ever go to
     * the configured host) and the Authorization header is added only for that host.
     */
    fun newClient(config: NasConfig, base: OkHttpClient = OkHttpClient()): OkHttpClient {
        val baseUrl = config.baseUrl.toHttpUrlOrNull()
        val systemTrust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(null as KeyStore?)
            trustManagers.filterIsInstance<X509TrustManager>().first()
        }
        val trust = PinningTrustManager(config.trustedFingerprint, systemTrust)
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val defaultVerifier = base.hostnameVerifier
        val pin = config.trustedFingerprint?.let(::normalizeFingerprint)
        // A pinned certificate is its own proof of identity, so a NAS reached by IP address (no matching name
        // in the certificate) still works. Without a pin, normal hostname verification applies.
        val verifier = HostnameVerifier { host, session ->
            val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
            (pin != null && leaf != null && normalizeFingerprint(leaf.fingerprint()) == pin) ||
                defaultVerifier.verify(host, session)
        }
        val credential = Credentials.basic(config.username, config.password, StandardCharsets.UTF_8)
        return base.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trust)
            .hostnameVerifier(verifier)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                val sameHost = baseUrl != null && request.url.host == baseUrl.host &&
                    request.url.port == baseUrl.port && request.url.scheme == baseUrl.scheme
                chain.proceed(if (sameHost) request.newBuilder().header("Authorization", credential).build() else request)
            }
            .build()
    }

    fun mapException(e: Exception, pinnedFingerprint: String?, nowMillis: Long): NasError {
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<UntrustedCertificateException>().firstOrNull()
            ?.let { return NasError.UntrustedCertificate(it.certificate.toInfo(nowMillis), pinChanged = pinnedFingerprint != null) }
        return when (e) {
            is InterruptedIOException -> NasError.Timeout // includes SocketTimeoutException
            is UnknownHostException, is ConnectException, is NoRouteToHostException, is PortUnreachableException ->
                NasError.Unreachable(e.message)
            is SSLException -> NasError.Other("The secure connection failed: ${e.message ?: e.javaClass.simpleName}")
            is IOException -> NasError.Unreachable(e.message)
            else -> NasError.Other(e.message ?: e.javaClass.simpleName)
        }
    }
}
