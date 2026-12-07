package ru.skywige.swds

import android.content.Context
import android.net.Uri
import android.net.http.SslCertificate
import android.os.Bundle
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** TOFU для самоподписанных сертификатов SWDS: первый успешный обмен закрепляет сертификат за hostname. */
object ServerTrust {
    private fun host(baseOrUrl: String): String? = runCatching { Uri.parse(baseOrUrl).host?.lowercase() }.getOrNull()

    private fun fingerprint(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02X".format(it) }

    private fun fingerprint(cert: X509Certificate): String = fingerprint(cert.encoded)

    private fun peerFingerprint(session: SSLSession): String? = runCatching {
        val cert = session.peerCertificates.firstOrNull() as? X509Certificate ?: return null
        fingerprint(cert)
    }.getOrNull()

    /** Настраивает TLS только для конкретного адреса SWDS. Не отключает проверку сертификатов глобально. */
    fun configure(ctx: Context, base: String, connection: HttpsURLConnection, allowFirstUse: Boolean) {
        val h = host(base) ?: throw CertificateException("Некорректный адрес HTTPS-сервера")
        val prefs = Prefs(ctx)
        val systemTrust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as java.security.KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw CertificateException("Системный TrustManager недоступен")
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = systemTrust.acceptedIssuers
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                systemTrust.checkClientTrusted(chain, authType)
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) throw CertificateException("Сервер не прислал сертификат")
                try { chain[0].checkValidity() } catch (e: Exception) {
                    throw CertificateException("Сертификат SWDS просрочен или ещё не действует", e)
                }
                val actual = fingerprint(chain[0])
                val expected = prefs.serverPin(h)
                if (expected != null) {
                    if (constantEquals(expected, actual)) return
                    throw CertificateException("Сертификат SWDS изменился для $h. Проверьте сервер перед повторным доверием.")
                }
                try {
                    systemTrust.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    if (!allowFirstUse) throw e
                }
            }
        }
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf<javax.net.ssl.TrustManager>(trust), SecureRandom())
        connection.sslSocketFactory = ssl.socketFactory
        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        connection.hostnameVerifier = HostnameVerifier { requestedHost, session ->
            val expected = prefs.serverPin(h)
            val actual = peerFingerprint(session)
            // Pinning доказывает идентичность сертификата, но не заменяет проверку имени хоста.
            // И при первом TOFU-подключении сертификат должен быть выпущен для указанного адреса.
            val hostnameMatches = defaultVerifier.verify(requestedHost, session)
            when {
                !hostnameMatches -> false
                expected != null -> actual != null && constantEquals(expected, actual)
                allowFirstUse -> actual != null
                else -> false
            }
        }
    }

    /** Закрепляет сертификат только после успешного ответа известного сервера. */
    fun pinIfMissing(ctx: Context, base: String, connection: java.net.HttpURLConnection) {
        if (connection !is HttpsURLConnection) return
        val h = host(base) ?: return
        if (Prefs(ctx).serverPin(h) != null) return
        runCatching {
            val cert = connection.serverCertificates.firstOrNull() as? X509Certificate ?: return
            val pin = fingerprint(cert)
            Prefs(ctx).setServerPin(h, pin)
            Log.i("SWDS", "Закреплён TLS-сертификат сервера $h")
        }.onFailure { Log.w("SWDS", "Не удалось закрепить TLS-сертификат $h", it) }
    }

    /** WebView не использует HttpsURLConnection, поэтому проверяем его сертификат отдельно. */
    fun trustWebViewCertificate(ctx: Context, url: String, certificate: SslCertificate): Boolean {
        val h = host(url) ?: return false
        val prefs = Prefs(ctx)
        if (prefs.servers.none { host(it) == h }) return false
        val x509 = x509(certificate) ?: return false
        if (runCatching { x509.checkValidity() }.isFailure) {
            Log.w("SWDS", "Сертификат WebView просрочен или ещё не действует для $h")
            return false
        }
        if (!certificateMatchesHost(x509, h)) {
            Log.w("SWDS", "Сертификат WebView не подходит адресу $h")
            return false
        }
        val actual = fingerprint(x509)
        val expected = prefs.serverPin(h)
        if (expected != null) return constantEquals(expected, actual)
        prefs.setServerPin(h, actual)
        Log.i("SWDS", "Закреплён TLS-сертификат WebView для $h")
        return true
    }

    private fun x509(certificate: SslCertificate): X509Certificate? = runCatching {
        val state: Bundle = SslCertificate.saveState(certificate)
        val bytes = state.getByteArray("x509-certificate") ?: return null
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
    }.getOrNull()

    private fun certificateMatchesHost(cert: X509Certificate, host: String): Boolean {
        fun dnsMatches(patternValue: String, hostValue: String): Boolean {
            val pattern = patternValue.trimEnd('.').lowercase()
            val target = hostValue.trimEnd('.').lowercase()
            if (pattern == target) return true
            if (!pattern.startsWith("*.")) return false
            val suffix = pattern.substring(1)
            return target.endsWith(suffix) && target.removeSuffix(suffix).let { it.isNotEmpty() && '.' !in it }
        }
        val sans = runCatching { cert.subjectAlternativeNames }.getOrNull()
        if (!sans.isNullOrEmpty()) {
            return sans.any { entry ->
                val type = entry.getOrNull(0) as? Int ?: return@any false
                val value = entry.getOrNull(1)?.toString() ?: return@any false
                when (type) {
                    2 -> dnsMatches(value, host)
                    7 -> value.equals(host, ignoreCase = true)
                    else -> false
                }
            }
        }
        // Поддержка старых сертификатов без SAN: проверяем CN, не отключая проверку имени.
        val cn = Regex("(?i)(?:^|,)\\s*CN=([^,]+)").find(cert.subjectX500Principal.name)?.groupValues?.get(1)?.trim()
        return cn?.let { dnsMatches(it, host) } ?: false
    }

    private fun constantEquals(a: String, b: String): Boolean = MessageDigest.isEqual(
        a.uppercase().toByteArray(Charsets.US_ASCII), b.uppercase().toByteArray(Charsets.US_ASCII)
    )

    fun resetPin(ctx: Context, hostname: String) = Prefs(ctx).clearServerPin(hostname.lowercase())

    fun pinSummary(ctx: Context): JSONObject {
        val out = JSONObject()
        Prefs(ctx).serverPins.keys().forEach { key -> out.put(key, Prefs(ctx).serverPin(key)) }
        return out
    }
}
