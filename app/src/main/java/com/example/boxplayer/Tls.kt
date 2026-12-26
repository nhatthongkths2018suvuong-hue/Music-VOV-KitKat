package com.example.boxplayer

import android.content.Context
import org.conscrypt.Conscrypt
import java.security.KeyStore
import java.security.Security
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Android 4.4: bật TLS 1.2/1.3 và dùng bộ chứng chỉ gốc mới kèm trong app. */
object Tls {
    private var done = false
    fun install(ctx: Context) {
        if (done || android.os.Build.VERSION.SDK_INT >= 24) return
        try {
            val provider = Conscrypt.newProvider()
            Security.insertProviderAt(provider, 1)
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            ctx.resources.openRawResource(R.raw.cacerts).use { input ->
                CertificateFactory.getInstance("X.509").generateCertificates(input)
                    .forEachIndexed { i, c -> ks.setCertificateEntry("ca$i", c) }
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(ks)
            val ssl = SSLContext.getInstance("TLS", provider)
            ssl.init(null, tmf.trustManagers, null)
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
            done = true
        } catch (e: Throwable) {
            android.util.Log.w("Tls", e)
        }
    }
}
