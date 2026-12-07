package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.koitharu.kotatsu.core.network.cookies.MutableCookieJar

class AndroidCookieJar internal constructor(
	delegateProvider: (() -> MutableCookieJar?)? = null,
) : CookieJar {

	constructor() : this(null)

	constructor(delegate: MutableCookieJar?) : this({ delegate })

	private val delegate: MutableCookieJar? by lazy {
		delegateProvider?.invoke()
	}

	private val manager: CookieManager? by lazy {
		runCatching { CookieManager.getInstance() }.getOrNull()
	}

	override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
		val d = delegate
		if (d != null) {
			d.saveFromResponse(url, cookies)
			return
		}
		val m = manager ?: return
		val urlString = url.toString()
		cookies.forEach { m.setCookie(urlString, it.toString()) }
	}

	override fun loadForRequest(url: HttpUrl): List<Cookie> = get(url)

	fun get(url: HttpUrl): List<Cookie> {
		val d = delegate
		if (d != null) {
			return d.loadForRequest(url)
		}
		val cookies = manager?.getCookie(url.toString())
		return if (!cookies.isNullOrEmpty()) {
			cookies.split(";").mapNotNull { Cookie.parse(url, it) }
		} else {
			emptyList()
		}
	}

	fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
		val d = delegate
		if (d != null) {
			val existing = d.loadForRequest(url)
			val toRemove = if (cookieNames != null) {
				existing.count { it.name in cookieNames }
			} else {
				existing.size
			}
			d.removeCookies(url) { cookie ->
				cookieNames == null || cookie.name in cookieNames
			}
			return toRemove
		}
		val m = manager ?: return 0
		val urlString = url.toString()
		val cookies = m.getCookie(urlString) ?: return 0

		fun List<String>.filterNames(): List<String> {
			return if (cookieNames != null) {
				this.filter { it in cookieNames }
			} else {
				this
			}
		}

		return cookies.split(";")
			.map { it.substringBefore("=").trim() }
			.filter { it.isNotEmpty() }
			.filterNames()
			.onEach { m.setCookie(urlString, "$it=;Max-Age=$maxAge") }
			.count()
	}

	fun removeAll() {
		manager?.removeAllCookies {}
	}
}
