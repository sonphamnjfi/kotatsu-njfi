package org.koitharu.kotatsu.mihon.repo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.koitharu.kotatsu.mihon.model.MihonRepoExtension
import org.koitharu.kotatsu.mihon.model.MihonRepoIndex
import org.koitharu.kotatsu.mihon.model.MihonRepoSource
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.util.zip.GZIPInputStream

/**
 * Pure Kotlin parser for Mihon / Tachiyomi extension repositories.
 * Supports:
 * 1. Modern TachiyomiX / Keiyoushi Protobuf `index.pb` (gzipped or plain)
 * 2. Modern TachiyomiX JSON `Index` format (gzipped or plain)
 * 3. Legacy Tachiyomi `index.min.json` / `index.json` array format (with placeholder detection)
 */
object MihonRepoIndexParser {

	private val json = Json {
		ignoreUnknownKeys = true
		isLenient = true
	}

	fun parse(rawBytes: ByteArray, indexUrl: String): MihonRepoIndex {
		val data = maybeGunzip(rawBytes)
		val firstByte = firstNonWhitespaceByte(data)
			?: return MihonRepoIndex()
		return when (firstByte) {
			'[' -> parseLegacyJsonArray(data.decodeToString(), indexUrl)
			'{' -> parseModernJsonObject(data.decodeToString(), indexUrl)
			else -> parseProtobufIndex(data, indexUrl)
		}
	}

	fun parseExtensionList(rawBytes: ByteArray, indexUrl: String): List<MihonRepoExtension> {
		val data = maybeGunzip(rawBytes)
		val firstByte = firstNonWhitespaceByte(data) ?: return emptyList()
		return when (firstByte) {
			'[' -> parseLegacyJsonArray(data.decodeToString(), indexUrl).extensions
			'{' -> {
				val root = json.parseToJsonElement(data.decodeToString()).jsonObject
				val arr = root["extensions"]?.jsonArray ?: JsonArray(emptyList())
				arr.mapNotNull { parseModernJsonExtension(it, indexUrl) }
			}

			else -> parseProtobufExtensionList(data, indexUrl)
		}
	}

	fun normalizeRepoUrl(rawUrl: String): String {
		val trimmed = rawUrl.trim()
		if (trimmed.isEmpty()) return trimmed
		val noFragment = trimmed.substringBefore('#')
		return when {
			noFragment.endsWith("/") -> "${noFragment}index.pb"
			noFragment.substringAfterLast('/').contains('.') -> noFragment
			else -> "$noFragment/index.pb"
		}
	}

	fun fallbackProtobufUrl(indexUrl: String): String? {
		val base = indexUrl.substringBefore('?').substringBefore('#')
		val suffix = indexUrl.removePrefix(base)
		return when {
			base.endsWith("/index.min.json", ignoreCase = true) ->
				base.removeSuffix("index.min.json") + "index.pb" + suffix

			base.endsWith("/index.json", ignoreCase = true) ->
				base.removeSuffix("index.json") + "index.pb" + suffix

			else -> null
		}
	}

	fun fallbackLegacyJsonUrl(indexUrl: String): String? {
		val base = indexUrl.substringBefore('?').substringBefore('#')
		val suffix = indexUrl.removePrefix(base)
		return when {
			base.endsWith("/index.pb", ignoreCase = true) ->
				base.removeSuffix("index.pb") + "index.min.json" + suffix

			else -> null
		}
	}

	private fun maybeGunzip(bytes: ByteArray): ByteArray {
		if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
			return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
		}
		return bytes
	}

	private fun firstNonWhitespaceByte(bytes: ByteArray): Char? {
		for (b in bytes) {
			val ch = b.toInt().and(0xFF)
			if (ch != ' '.code && ch != '\t'.code && ch != '\r'.code && ch != '\n'.code && ch != 0xEF && ch != 0xBB && ch != 0xBF) {
				return ch.toChar()
			}
		}
		return null
	}

	private fun baseDirOf(indexUrl: String): String {
		val noQuery = indexUrl.substringBefore('?').substringBefore('#')
		return noQuery.substringBeforeLast('/', noQuery)
	}

	private fun resolveRelativeUrl(candidate: String, baseDir: String, subFolder: String? = null): String {
		if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
			return candidate
		}
		val trimmed = candidate.trimStart('/')
		return if (subFolder != null && !trimmed.contains('/')) {
			"$baseDir/$subFolder/$trimmed"
		} else {
			"$baseDir/$trimmed"
		}
	}

	private fun resolveLang(sources: List<MihonRepoSource>, pkgName: String): String {
		val langs = sources.map { it.lang.trim() }.filter { it.isNotEmpty() }.distinct()
		return when (langs.size) {
			0 -> {
				val marker = "extension."
				val idx = pkgName.indexOf(marker)
				if (idx >= 0) {
					pkgName.substring(idx + marker.length).substringBefore('.')
				} else {
					""
				}
			}

			1 -> langs.first()
			else -> "all"
		}
	}

	private fun isOutdatedStubList(extensions: List<MihonRepoExtension>): Boolean {
		if (extensions.isEmpty() || extensions.size > 4) return false
		return extensions.all { ext ->
			ext.name.contains("Outdated", ignoreCase = true) ||
				ext.sources.any {
					it.name.contains("Update to", ignoreCase = true) ||
						it.name.contains("Outdated", ignoreCase = true)
				}
		}
	}

	// ---- Legacy Tachiyomi index.min.json ----

	private fun parseLegacyJsonArray(text: String, indexUrl: String): MihonRepoIndex {
		val baseDir = baseDirOf(indexUrl)
		val array = json.parseToJsonElement(text).jsonArray
		val extensions = array.mapNotNull { elem ->
			val obj = elem as? JsonObject ?: return@mapNotNull null
			val pkgName = obj["pkg"]?.jsonPrimitive?.contentOrNull.orEmpty()
			if (pkgName.isEmpty()) return@mapNotNull null
			val rawApk = obj["apk"]?.jsonPrimitive?.contentOrNull.orEmpty()
			val apkUrl = if (rawApk.isNotEmpty()) resolveRelativeUrl(rawApk, baseDir, "apk") else ""
			val rawIcon = obj["icon"]?.jsonPrimitive?.contentOrNull
			val iconUrl = if (!rawIcon.isNullOrEmpty()) {
				resolveRelativeUrl(rawIcon, baseDir, "icon")
			} else {
				"$baseDir/icon/$pkgName.png"
			}
			val isNsfw = (obj["nsfw"] as? JsonPrimitive)?.let {
				it.booleanOrNull ?: ((it.intOrNull ?: 0) != 0)
			} ?: false
			val sources = (obj["sources"] as? JsonArray)?.mapNotNull { sElem ->
				val sObj = sElem as? JsonObject ?: return@mapNotNull null
				val id = (sObj["id"] as? JsonPrimitive)?.let {
					it.longOrNull ?: it.contentOrNull?.toLongOrNull()
				} ?: return@mapNotNull null
				val name = sObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
				val lang = sObj["lang"]?.jsonPrimitive?.contentOrNull.orEmpty()
				val baseUrl = sObj["baseUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
				MihonRepoSource(id = id, name = name, lang = lang, baseUrl = baseUrl)
			}.orEmpty()
			val lang = obj["lang"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
				?: resolveLang(sources, pkgName)
			MihonRepoExtension(
				name = obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("Tachiyomi: ")?.removePrefix("Mihon: ") ?: pkgName,
				pkgName = pkgName,
				apkUrl = apkUrl,
				iconUrl = iconUrl,
				lang = lang,
				versionCode = obj["code"]?.jsonPrimitive?.longOrNull ?: 0L,
				versionName = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
				isNsfw = isNsfw,
				sources = sources,
				repoUrl = indexUrl,
			)
		}
		return MihonRepoIndex(
			extensions = extensions,
			isOutdatedPlaceholder = isOutdatedStubList(extensions),
		)
	}

	// ---- Modern TachiyomiX JSON ----

	private fun parseModernJsonObject(text: String, indexUrl: String): MihonRepoIndex {
		val obj = json.parseToJsonElement(text).jsonObject
		val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
		val badgeLabel = obj["badgeLabel"]?.jsonPrimitive?.contentOrNull.orEmpty()
		val signingKey = obj["signingKey"]?.jsonPrimitive?.contentOrNull.orEmpty()
		val iconUrl = obj["iconUrl"]?.jsonPrimitive?.contentOrNull
		val extensionListUrl = obj["extensionListUrl"]?.jsonPrimitive?.contentOrNull
		val listObj = obj["extensionList"] as? JsonObject
		val extArray = listObj?.get("extensions") as? JsonArray
			?: obj["extensions"] as? JsonArray
			?: JsonArray(emptyList())
		val extensions = extArray.mapNotNull { parseModernJsonExtension(it, indexUrl) }
		return MihonRepoIndex(
			name = name,
			badgeLabel = badgeLabel,
			signingKey = signingKey,
			iconUrl = iconUrl,
			extensionListUrl = extensionListUrl,
			extensions = extensions,
			isOutdatedPlaceholder = isOutdatedStubList(extensions),
		)
	}

	private fun parseModernJsonExtension(elem: JsonElement, indexUrl: String): MihonRepoExtension? {
		val obj = elem as? JsonObject ?: return null
		val pkgName = (obj["packageName"] ?: obj["pkg"])?.jsonPrimitive?.contentOrNull.orEmpty()
		if (pkgName.isEmpty()) return null
		val baseDir = baseDirOf(indexUrl)
		val resources = obj["resources"] as? JsonObject
		val apkUrl = resources?.get("apkUrl")?.jsonPrimitive?.contentOrNull
			?: obj["apkUrl"]?.jsonPrimitive?.contentOrNull
			?: ""
		val iconUrl = resources?.get("iconUrl")?.jsonPrimitive?.contentOrNull
			?: obj["iconUrl"]?.jsonPrimitive?.contentOrNull
			?: "$baseDir/icon/$pkgName.png"
		val warningPrim = obj["contentWarning"] as? JsonPrimitive
		val isNsfw = when {
			warningPrim == null -> false
			warningPrim.intOrNull == 3 -> true
			warningPrim.contentOrNull.equals("CONTENT_WARNING_NSFW", ignoreCase = true) -> true
			warningPrim.contentOrNull.equals("NSFW", ignoreCase = true) -> true
			else -> false
		}
		val sources = (obj["sources"] as? JsonArray)?.mapNotNull { sElem ->
			val sObj = sElem as? JsonObject ?: return@mapNotNull null
			val id = (sObj["id"] as? JsonPrimitive)?.let {
				it.longOrNull ?: it.contentOrNull?.toLongOrNull()
			} ?: return@mapNotNull null
			MihonRepoSource(
				id = id,
				name = sObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
				lang = (sObj["language"] ?: sObj["lang"])?.jsonPrimitive?.contentOrNull.orEmpty(),
				baseUrl = (sObj["homeUrl"] ?: sObj["baseUrl"])?.jsonPrimitive?.contentOrNull.orEmpty(),
			)
		}.orEmpty()
		return MihonRepoExtension(
			name = obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("Tachiyomi: ")?.removePrefix("Mihon: ") ?: pkgName,
			pkgName = pkgName,
			apkUrl = if (apkUrl.isNotEmpty()) resolveRelativeUrl(apkUrl, baseDir) else "",
			iconUrl = resolveRelativeUrl(iconUrl, baseDir),
			lang = resolveLang(sources, pkgName),
			versionCode = obj["versionCode"]?.jsonPrimitive?.longOrNull ?: 0L,
			versionName = obj["versionName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
			extensionLib = obj["extensionLib"]?.jsonPrimitive?.contentOrNull.orEmpty(),
			isNsfw = isNsfw,
			sources = sources,
			repoUrl = indexUrl,
		)
	}

	// ---- Protobuf (index.proto) Wire Decoder ----

	private fun parseProtobufIndex(data: ByteArray, indexUrl: String): MihonRepoIndex {
		val reader = ProtoReader(data)
		var name = ""
		var badgeLabel = ""
		var signingKey = ""
		var iconUrl: String? = null
		var extensionListUrl: String? = null
		var extensions: List<MihonRepoExtension> = emptyList()

		while (reader.hasRemaining()) {
			val tag = reader.readVarint().toInt()
			val fieldNumber = tag ushr 3
			val wireType = tag and 7
			when {
				fieldNumber == 1 && wireType == 2 -> name = reader.readString()
				fieldNumber == 2 && wireType == 2 -> badgeLabel = reader.readString()
				fieldNumber == 3 && wireType == 2 -> signingKey = reader.readString()
				fieldNumber == 5 && wireType == 2 -> iconUrl = reader.readString()
				fieldNumber == 101 && wireType == 2 -> extensions = parseProtobufExtensionList(reader.readBytes(), indexUrl)
				fieldNumber == 102 && wireType == 2 -> extensionListUrl = reader.readString()
				else -> reader.skipField(wireType)
			}
		}

		return MihonRepoIndex(
			name = name,
			badgeLabel = badgeLabel,
			signingKey = signingKey,
			iconUrl = iconUrl,
			extensionListUrl = extensionListUrl,
			extensions = extensions,
			isOutdatedPlaceholder = isOutdatedStubList(extensions),
		)
	}

	private fun parseProtobufExtensionList(data: ByteArray, indexUrl: String): List<MihonRepoExtension> {
		val reader = ProtoReader(data)
		val result = ArrayList<MihonRepoExtension>()
		while (reader.hasRemaining()) {
			val tag = reader.readVarint().toInt()
			val fieldNumber = tag ushr 3
			val wireType = tag and 7
			if (fieldNumber == 1 && wireType == 2) {
				parseProtobufExtension(reader.readBytes(), indexUrl)?.let { result.add(it) }
			} else {
				reader.skipField(wireType)
			}
		}
		return result
	}

	private fun parseProtobufExtension(data: ByteArray, indexUrl: String): MihonRepoExtension? {
		val reader = ProtoReader(data)
		var name = ""
		var pkgName = ""
		var apkUrl = ""
		var iconUrl = ""
		var extensionLib = ""
		var versionCode = 0L
		var versionName = ""
		var contentWarning = 0
		val sources = ArrayList<MihonRepoSource>()

		while (reader.hasRemaining()) {
			val tag = reader.readVarint().toInt()
			val fieldNumber = tag ushr 3
			val wireType = tag and 7
			when {
				fieldNumber == 1 && wireType == 2 -> name = reader.readString()
				fieldNumber == 2 && wireType == 2 -> pkgName = reader.readString()
				fieldNumber == 3 && wireType == 2 -> {
					val res = parseProtobufResources(reader.readBytes())
					apkUrl = res.first
					iconUrl = res.second
				}

				fieldNumber == 4 && wireType == 2 -> extensionLib = reader.readString()
				fieldNumber == 5 && wireType == 0 -> versionCode = reader.readVarint()
				fieldNumber == 6 && wireType == 2 -> versionName = reader.readString()
				fieldNumber == 7 && wireType == 0 -> contentWarning = reader.readVarint().toInt()
				fieldNumber == 8 && wireType == 2 -> parseProtobufSource(reader.readBytes())?.let { sources.add(it) }
				else -> reader.skipField(wireType)
			}
		}

		if (pkgName.isEmpty()) return null
		val baseDir = baseDirOf(indexUrl)
		return MihonRepoExtension(
			name = name.ifEmpty { pkgName }.removePrefix("Tachiyomi: ").removePrefix("Mihon: "),
			pkgName = pkgName,
			apkUrl = if (apkUrl.isNotEmpty()) resolveRelativeUrl(apkUrl, baseDir) else "",
			iconUrl = if (iconUrl.isNotEmpty()) resolveRelativeUrl(iconUrl, baseDir) else "$baseDir/icon/$pkgName.png",
			lang = resolveLang(sources, pkgName),
			versionCode = versionCode,
			versionName = versionName,
			extensionLib = extensionLib,
			isNsfw = contentWarning == 3,
			sources = sources,
			repoUrl = indexUrl,
		)
	}

	private fun parseProtobufResources(data: ByteArray): Pair<String, String> {
		val reader = ProtoReader(data)
		var apkUrl = ""
		var iconUrl = ""
		while (reader.hasRemaining()) {
			val tag = reader.readVarint().toInt()
			val fieldNumber = tag ushr 3
			val wireType = tag and 7
			when {
				fieldNumber == 1 && wireType == 2 -> apkUrl = reader.readString()
				fieldNumber == 2 && wireType == 2 -> iconUrl = reader.readString()
				else -> reader.skipField(wireType)
			}
		}
		return apkUrl to iconUrl
	}

	private fun parseProtobufSource(data: ByteArray): MihonRepoSource? {
		val reader = ProtoReader(data)
		var id: Long? = null
		var name = ""
		var language = ""
		var homeUrl = ""
		while (reader.hasRemaining()) {
			val tag = reader.readVarint().toInt()
			val fieldNumber = tag ushr 3
			val wireType = tag and 7
			when {
				fieldNumber == 1 && wireType == 0 -> id = reader.readVarint()
				fieldNumber == 2 && wireType == 2 -> name = reader.readString()
				fieldNumber == 3 && wireType == 2 -> language = reader.readString()
				fieldNumber == 4 && wireType == 2 -> homeUrl = reader.readString()
				else -> reader.skipField(wireType)
			}
		}
		val resolvedId = id ?: return null
		return MihonRepoSource(
			id = resolvedId,
			name = name,
			lang = language,
			baseUrl = homeUrl,
		)
	}

	private class ProtoReader(private val buf: ByteArray) {
		private var pos = 0

		fun hasRemaining(): Boolean = pos < buf.size

		fun readVarint(): Long {
			var result = 0L
			var shift = 0
			while (true) {
				if (pos >= buf.size) throw EOFException("Unexpected EOF reading varint")
				val b = buf[pos++].toInt() and 0xFF
				result = result or ((b and 0x7F).toLong() shl shift)
				if ((b and 0x80) == 0) return result
				shift += 7
				if (shift >= 64) throw IllegalStateException("Malformed varint")
			}
		}

		fun readBytes(): ByteArray {
			val len = readVarint().toInt()
			if (len < 0 || pos + len > buf.size) {
				throw EOFException("Invalid length-delimited field length: $len")
			}
			val slice = buf.copyOfRange(pos, pos + len)
			pos += len
			return slice
		}

		fun readString(): String = readBytes().decodeToString()

		fun skipField(wireType: Int) {
			when (wireType) {
				0 -> readVarint()
				1 -> {
					if (pos + 8 > buf.size) throw EOFException("Unexpected EOF skipping 64-bit field")
					pos += 8
				}

				2 -> {
					val len = readVarint().toInt()
					if (len < 0 || pos + len > buf.size) throw EOFException("Unexpected EOF skipping bytes field")
					pos += len
				}

				5 -> {
					if (pos + 4 > buf.size) throw EOFException("Unexpected EOF skipping 32-bit field")
					pos += 4
				}

				else -> throw IllegalStateException("Unsupported protobuf wireType: $wireType")
			}
		}
	}
}
