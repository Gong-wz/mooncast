package com.mooncast.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.mooncast.app.data.PrefsStore
import com.mooncast.app.debug.DiagnosticLog
import com.mooncast.core.BuildConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 月映 Application。
 *
 * 首次安装本地订阅为空时，静默写入构建期注入的默认明文订阅地址，
 * 保证开箱即连、零弹窗、零 Toast；同时为 Coil 注入同域鉴权请求头，
 * 确保开启强制登录后移动端与 TV 端海报均可正常加载。
 */
class MoonCastApp : Application(), ImageLoaderFactory {

    lateinit var prefs: PrefsStore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        DiagnosticLog.init(this)
        prefs = PrefsStore(this)
        seedDefaultSubscriptionIfNeeded()
    }

    override fun newImageLoader(): ImageLoader {
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val baseHost = prefs.resolveEffectiveBaseUrl().toHttpUrlOrNull()?.host
                val reqHost = req.url.host
                if (!baseHost.isNullOrBlank() && reqHost.equals(baseHost, ignoreCase = true)) {
                    val builder = req.newBuilder()
                    val token = prefs.authToken
                    val cookie = prefs.cookieHeader
                    if (token.isNotBlank() && req.header("Authorization") == null) {
                        builder.header("Authorization", "Bearer $token")
                    }
                    if (cookie.isNotBlank() && req.header("Cookie") == null) {
                        builder.header("Cookie", cookie)
                    }
                    chain.proceed(builder.build())
                } else {
                    chain.proceed(req)
                }
            }
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(true)
            .build()
    }

    /**
     * 仅在本地订阅 URL 为空、且 APK 构建时注入了 DEFAULT_SUB_URL 时写入。
     * 用户一旦改过订阅，以后启动不再覆盖。
     */
    private fun seedDefaultSubscriptionIfNeeded() {
        if (prefs.subscriptionUrl.isNotBlank()) return
        val defaultUrl = BuildConfig.DEFAULT_SUB_URL.trim()
        if (defaultUrl.isBlank()) {
            DiagnosticLog.e("boot", "APK 未注入 DEFAULT_SUB_URL，首次安装仍会要手填")
            return
        }
        prefs.subscriptionUrl = defaultUrl
        DiagnosticLog.i("boot", "seeded default subscription from BuildConfig")
    }

    companion object {
        lateinit var instance: MoonCastApp
            private set
    }
}
