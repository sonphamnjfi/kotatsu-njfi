package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import org.koitharu.kotatsu.core.exceptions.CloudFlareBlockedException
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.network.CloudFlareHelper
import java.io.IOException

/**
 * Cloudflare detection interceptor compatible with Mihon / Keiyoushi extensions.
 * Throws [CloudFlareProtectedException] or [CloudFlareBlockedException] (both [IOException]s)
 * so Kotatsu can prompt or solve challenges via WebView.
 */
class CloudflareInterceptor : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		val request = chain.request()
		val response = chain.proceed(request)
		val cfProtection = CloudFlareHelper.checkResponseForProtection(response)
		val isMitigatedChallenge = response.header("cf-mitigated").equals("challenge", ignoreCase = true) &&
			(response.header("Server")?.contains("cloudflare", ignoreCase = true) == true)

		return when {
			cfProtection == CloudFlareHelper.PROTECTION_BLOCKED -> response.closeThrowing(
				CloudFlareBlockedException(
					url = request.url.toString(),
					source = request.tag(MangaSource::class.java),
				),
			)

			cfProtection == CloudFlareHelper.PROTECTION_CAPTCHA || isMitigatedChallenge -> response.closeThrowing(
				CloudFlareProtectedException(
					url = request.url.toString(),
					source = request.tag(MangaSource::class.java),
					headers = request.headers,
				),
			)

			else -> response
		}
	}

	private fun Response.closeThrowing(error: IOException): Nothing {
		try {
			close()
		} catch (e: Exception) {
			error.addSuppressed(e)
		}
		throw error
	}
}
