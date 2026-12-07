package eu.kanade.tachiyomi.network

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.koitharu.kotatsu.core.network.webview.WebViewExecutor
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Util for evaluating JavaScript in Mihon / Tachiyomi extensions, backed by Kotatsu's [WebViewExecutor].
 */
@Suppress("UNUSED", "UNCHECKED_CAST")
class JavaScriptEngine(
	@Suppress("UNUSED_PARAMETER") context: Context,
) {

	suspend fun <T> evaluate(script: String): T {
		val executor = Injekt.get<WebViewExecutor>()
		val raw = executor.evaluateJs(baseUrl = "", script = script, timeoutMs = 15_000L)
			?: return null as T
		val parsed = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
		return when (parsed) {
			null -> raw as T
			is JsonNull -> null as T
			is JsonPrimitive -> {
				if (parsed.isString) {
					parsed.content as T
				} else {
					val boolVal = parsed.booleanOrNull
					if (boolVal != null) {
						boolVal as T
					} else {
						val content = parsed.content
						if (content.contains('.')) {
							(content.toDoubleOrNull() ?: content) as T
						} else {
							(content.toIntOrNull() ?: content.toLongOrNull() ?: content.toDoubleOrNull() ?: content) as T
						}
					}
				}
			}

			else -> raw as T
		}
	}
}
