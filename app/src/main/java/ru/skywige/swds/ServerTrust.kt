package ru.skywige.swds

import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.*

/** Only explicit pairing can enrol a new self-signed server. Other unpinned URLs use system TLS. */
internal object ServerTrust {
    fun origin(value:String):String {
        val u=URL(value)
        require(u.protocol in setOf("https","http") && u.host.isNotBlank() && u.userInfo==null)
        val port=if(u.port<0)u.defaultPort else u.port
        return "${u.protocol}://${u.host.lowercase(Locale.ROOT)}:$port"
    }
    fun known(url:String,servers:List<String>):Boolean {
        val target=runCatching{origin(url)}.getOrNull()?:return false
        return servers.any{runCatching{origin(it)}.getOrNull()==target}
    }
    fun keyOf(cert:Certificate)=MessageDigest.getInstance("SHA-256")
        .digest(cert.publicKey.encoded).joinToString(""){"%02x".format(it)}
    fun matches(cert:X509Certificate,pin:String?):Boolean =
        pin!=null && runCatching { cert.checkValidity();keyOf(cert)==pin }.getOrDefault(false)

    fun configure(conn:HttpURLConnection,pin:String?,pairing:Boolean=false){
        if(conn !is HttpsURLConnection || (pin==null && !pairing))return
        val factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as java.security.KeyStore?)
        val platform=factory.trustManagers.filterIsInstance<X509TrustManager>().first()
        val trust=object:X509TrustManager{
            override fun getAcceptedIssuers()=platform.acceptedIssuers
            override fun checkClientTrusted(chain:Array<out X509Certificate>,authType:String)=
                platform.checkClientTrusted(chain,authType)
            override fun checkServerTrusted(chain:Array<out X509Certificate>,authType:String){
                val leaf=chain.firstOrNull()?:throw CertificateException("Нет сертификата")
                leaf.checkValidity()
                if(pin!=null){
                    if(!matches(leaf,pin))throw CertificateException("Сменился ключ SWDS")
                }else if(pairing && chain.size==1 && leaf.subjectX500Principal==leaf.issuerX500Principal){
                    leaf.verify(leaf.publicKey)
                }else platform.checkServerTrusted(chain,authType)
            }
        }
        val ssl=SSLContext.getInstance("TLS")
        ssl.init(null,arrayOf<TrustManager>(trust),null)
        conn.sslSocketFactory=ssl.socketFactory
        val system=HttpsURLConnection.getDefaultHostnameVerifier()
        conn.hostnameVerifier=HostnameVerifier{host,session->
            val cert=runCatching{session.peerCertificates.first() as X509Certificate}.getOrNull()
            cert!=null && host.equals(conn.url.host,true) &&
                (matches(cert,pin) || (pairing && cert.subjectX500Principal==cert.issuerX500Principal) ||
                    (pin==null && system.verify(host,session)))
        }
    }
}
