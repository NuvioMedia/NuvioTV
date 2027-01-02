package com.nuvio.tv.core.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object HueModule {

    /**
     * Dedicated client for the Hue Bridge on the local network. The bridge serves HTTPS with a
     * Signify/self-signed certificate, so this client intentionally trusts it; it is only ever
     * used for the user-configured bridge address and carries no Nuvio credentials.
     *
     * No cache and no logging interceptor: the bridge application key is sent in a header.
     */
    @Provides
    @Singleton
    @Named("hueLocal")
    fun provideHueLocalHttpClient(): OkHttpClient {
        val trustAllManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustAllManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(LOCAL_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(LOCAL_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(LOCAL_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(LOCAL_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    /** Normal certificate-validating client for Hue cloud bridge discovery. */
    @Provides
    @Singleton
    @Named("hueDiscovery")
    fun provideHueDiscoveryHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(DISCOVERY_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(DISCOVERY_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(DISCOVERY_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

    private const val LOCAL_CONNECT_TIMEOUT_SECONDS = 4L
    private const val LOCAL_READ_TIMEOUT_SECONDS = 6L
    private const val LOCAL_WRITE_TIMEOUT_SECONDS = 6L
    private const val LOCAL_CALL_TIMEOUT_SECONDS = 10L

    private const val DISCOVERY_CONNECT_TIMEOUT_SECONDS = 4L
    private const val DISCOVERY_READ_TIMEOUT_SECONDS = 5L
    private const val DISCOVERY_CALL_TIMEOUT_SECONDS = 8L
}
