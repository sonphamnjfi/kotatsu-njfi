package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.koitharu.kotatsu.core.network.cookies.MutableCookieJar
import org.koitharu.kotatsu.parsers.network.UserAgents
import java.io.File
import java.util.concurrent.TimeUnit

@Suppress("UNUSED")
class NetworkHelper(
	private val context: Context,
	private val baseClientProvider: (() -> OkHttpClient)? = null,
	mutableCookieJarProvider: (() -> MutableCookieJar?)? = null,
	private val userAgentProvider: (() -> String)? = null,
) {

	constructor(context: Context) : this(context, null, null, null)

	val cookieJar = AndroidCookieJar { mutableCookieJarProvider?.invoke() }

	private val fallbackUserAgent: String by lazy {
		runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
			?.takeIf { it.isNotBlank() }
			?: UserAgents.CHROME_MOBILE
	}

	val client: OkHttpClient by lazy {
		val base = baseClientProvider?.invoke()
		val builder = base?.newBuilder() ?: OkHttpClient.Builder()
			.cookieJar(cookieJar)
			.connectTimeout(30, TimeUnit.SECONDS)
			.readTimeout(30, TimeUnit.SECONDS)
			.callTimeout(2, TimeUnit.MINUTES)
			.cache(okhttp3.Cache(File(context.cacheDir, "mihon_network_cache"), 5L * 1024L * 1024L))
		builder
			.addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
			.build()
	}

	@Deprecated("The regular client handles Cloudflare by default")
	val cloudflareClient: OkHttpClient
		get() = client

	fun defaultUserAgentProvider(): String {
		val custom = userAgentProvider?.invoke()?.trim()
		return if (!custom.isNullOrEmpty()) custom else fallbackUserAgent
	}

	private class UserAgentInterceptor(
		private val defaultUserAgentProvider: () -> String,
	) : Interceptor {

		override fun intercept(chain: Interceptor.Chain): Response {
			val request = chain.request()
			if (request.header("User-Agent") != null) {
				return chain.proceed(request)
			}
			val ua = defaultUserAgentProvider()
			val newRequest = request.newBuilder()
				.header("User-Agent", ua)
				.build()
			return chain.proceed(newRequest)
		}
	}
}
