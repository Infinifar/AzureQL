package com.autopanel.core.data.di

import com.autopanel.core.data.remote.AutoPanelApiService
import com.autopanel.core.data.remote.AutoPanelRetrofitClient
import com.autopanel.core.data.remote.LocalNetworkAccess
import com.autopanel.core.data.session.SessionManager
import com.autopanel.core.data.session.AuthMode
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(sessionManager: SessionManager, localNetworkAccess: LocalNetworkAccess): OkHttpClient {
        return localNetworkAccess.configure(OkHttpClient.Builder())
            .addInterceptor { chain ->
                val original = chain.request()
                val session = sessionManager.currentSession
                val token = session.token
                val authenticated = token != null && original.header(AutoPanelApiService.NO_AUTH_HEADER) != "true"
                val application = session.authMode == AuthMode.CLIENT_CREDENTIALS
                val requestBuilder = original.newBuilder()
                    .removeHeader(AutoPanelApiService.LONG_RUNNING_HEADER)
                    .removeHeader(AutoPanelApiService.NO_AUTH_HEADER)
                if (authenticated) {
                    requestBuilder.header("Authorization", "Bearer $token")
                    if (application) {
                        // Only change the API prefix. Preserve reverse-proxy paths and encoded filenames.
                        val base = session.host?.trim()?.trimEnd('/')?.toHttpUrlOrNull()
                        val root = base?.encodedPath.orEmpty().trimEnd('/')
                        val path = original.url.encodedPath
                        if (path.startsWith("$root/api/")) {
                            val target = "$root/open/" + path.removePrefix("$root/api/")
                            requestBuilder.url(original.url.newBuilder().encodedPath(target).build())
                        }
                    }
                }
                val request = requestBuilder.build()
                val scopedChain = if (
                    original.header(AutoPanelApiService.LONG_RUNNING_HEADER) == "true"
                ) {
                    chain
                        .withReadTimeout(24, TimeUnit.HOURS)
                        .withWriteTimeout(24, TimeUnit.HOURS)
                } else {
                    chain
                }
                val response = scopedChain.proceed(request)
                when {
                    !authenticated || response.code != 401 -> response
                    application && !response.expiredApplicationToken() ->
                        response.newBuilder().code(403).message("Application access denied").build()
                    else -> {
                        if (sessionManager.currentSession === session) sessionManager.expireSessionFromNetwork()
                        response
                    }
                }
            }
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    fun provideAutoPanelApiService(client: AutoPanelRetrofitClient): AutoPanelApiService {
        return client.apiService
    }
}

// QingLong uses 401 for both insufficient scope and expiry. Only explicit expiry signs an app out.
private fun Response.expiredApplicationToken(): Boolean = runCatching {
    val message = Json.parseToJsonElement(peekBody(4096).string()).jsonObject["message"]?.jsonPrimitive?.content
    message == "Token 已失效" || message.equals("Token expired", ignoreCase = true)
}.getOrDefault(false)
