package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Cache
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.network.cookies.MutableCookieJar
import org.koitharu.kotatsu.parsers.network.UserAgents
import java.io.File
import java.util.concurrent.TimeUnit

@Suppress("UNUSED")
class NetworkHelper(
	private val context: Context,
	private val clientConfigurator: (OkHttpClient.Builder.() -> Unit)? = null,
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
		val cache = runCatching {
			Cache(File(context.cacheDir, "mihon_network_cache"), 5L * 1024L * 1024L)
		}.getOrNull()
		buildDefaultClientBuilder(
			cookieJar = cookieJar,
			cache = cache,
			defaultUserAgentProvider = ::defaultUserAgentProvider,
			clientConfigurator = clientConfigurator,
		).build()
	}

	@Deprecated("The regular client handles Cloudflare by default")
	val cloudflareClient: OkHttpClient
		get() = client

	fun defaultUserAgentProvider(): String {
		val custom = userAgentProvider?.invoke()?.trim()
		return if (!custom.isNullOrEmpty()) custom else fallbackUserAgent
	}

	internal companion object {

		fun buildDefaultClientBuilder(
			cookieJar: CookieJar,
			cache: Cache?,
			defaultUserAgentProvider: () -> String,
			clientConfigurator: (OkHttpClient.Builder.() -> Unit)? = null,
		): OkHttpClient.Builder = OkHttpClient.Builder()
			.cookieJar(cookieJar)
			.connectTimeout(30, TimeUnit.SECONDS)
			.readTimeout(30, TimeUnit.SECONDS)
			.callTimeout(2, TimeUnit.MINUTES)
			.apply {
				if (cache != null) {
					cache(cache)
				}
			}
			.addInterceptor(UncaughtExceptionInterceptor())
			.addInterceptor(UserAgentInterceptor(defaultUserAgentProvider))
			.apply {
				clientConfigurator?.invoke(this)
			}
			.addInterceptor(CloudflareInterceptor())
	}
}
