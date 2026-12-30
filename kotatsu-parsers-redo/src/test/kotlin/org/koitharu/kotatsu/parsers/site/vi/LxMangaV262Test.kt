package org.koitharu.kotatsu.parsers.site.vi

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Response
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.SourceConfigMock
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.network.UserAgents
import java.util.Base64

class LxMangaV262Test {

	private fun wrapHexXor(inner: String, key: ByteArray): String {
		val plain = inner.toByteArray(Charsets.UTF_8)
		val combined = ByteArray(32 + plain.size)
		key.copyInto(combined, 0)
		for (i in plain.indices) {
			combined[32 + i] = (plain[i].toInt() xor key[i % key.size].toInt()).toByte()
		}
		val hex = combined.joinToString("") { "%02x".format(it) }
		val chunks = hex.chunked(64).joinToString(",") { "\"$it\"" }
		return "<script>var _a = [$chunks];</script>"
	}

	private fun encodeV262(plain: String, params: LxManga.ViewerParams): ByteArray {
		val raw = plain.toByteArray(Charsets.UTF_8)
		val kb = params.mfKey.toByteArray(Charsets.UTF_8)
		return ByteArray(raw.size) { i ->
			val k = kb[(i * params.a + params.b) % kb.size].toInt() and 0xFF
			val m = (i * params.c + params.d) and 0xFF
			((raw[i].toInt() and 0xFF) xor k xor m).toByte()
		}
	}

	@Test
	fun extractAndDecryptSingleLayerV262() {
		val prelude = """
			var __lxV = {};
			var __lxP = {};
			var _k1 = String.fromCharCode(116,101,115,116);
			var _k2 = "yek";
			__lxV.m = _k1 + _k2.split("").reverse().join("");
			__lxP.a = parseInt("5", 10);
			__lxP.b = parseInt("2", 10);
			__lxP.c = parseInt("19", 10);
			__lxP.d = parseInt("9", 10);
			var __lxMfkid = "kid_abc_1";
			(function(){})();
		""".trimIndent()
		val html = wrapHexXor(prelude, ByteArray(32) { (it * 7 + 3).toByte() })

		val params = LxManga.extractViewerParams(html)
		assertNotNull(params)
		assertTrue(params!!.isV262)
		assertEquals("testkey", params.mfKey)
		assertEquals(5, params.a)
		assertEquals(2, params.b)
		assertEquals(19, params.c)
		assertEquals(9, params.d)
		assertEquals("kid_abc_1", params.mfKid)

		val tokPlain = """{"at":"tok123"}"""
		val tokDec = LxManga.decodeV262Bytes(encodeV262(tokPlain, params), params)
		assertEquals("tok123", JSONObject(tokDec!!).getString("at"))

		val manifestPlain = """{"u":["/img/1.jpg"],"f":[0]}"""
		val manDec = LxManga.decodeV262Bytes(encodeV262(manifestPlain, params), params)
		assertEquals("/img/1.jpg", JSONObject(manDec!!).getJSONArray("u").getString(0))
	}

	@Test
	fun extractTwoLayerV262() {
		val prelude = """
			var __lxV = {};
			var __lxP = {};
			__lxV.m = ["ab", "cd", "ef"].join("");
			__lxP.a = 3;
			__lxP.b = 7;
			__lxP.c = 31;
			__lxP.d = 13;
			(function(){})();
		""".trimIndent()
		val layer1 = wrapHexXor(prelude, ByteArray(32) { (it + 11).toByte() })
		val layer0 = wrapHexXor(layer1, ByteArray(32) { (it + 23).toByte() })

		val params = LxManga.extractViewerParams(layer0)
		assertNotNull(params)
		assertTrue(params!!.isV262)
		assertEquals("abcdef", params.mfKey)
	}

	@Test
	fun ignoresDecoyHexArrayOver512Chars() {
		val prelude = """
			var __lxV = {};
			var __lxP = {};
			__lxV.m = ["de", "coy", "ok"].join("");
			__lxP.a = 3;
			__lxP.b = 7;
			__lxP.c = 31;
			__lxP.d = 13;
			(function(){})();
		""".trimIndent()
		val decoy = "<script>var _decoy = [\"${"ab".repeat(300)}\"];</script>"
		val valid = wrapHexXor(prelude, ByteArray(32) { (it * 5 + 1).toByte() })

		val params = LxManga.extractViewerParams(decoy + valid)
		assertNotNull(params)
		assertTrue(params!!.isV262)
		assertEquals("decoyok", params.mfKey)
	}

	@Test
	fun extractLegacyV26AndDecode() {
		val html = """<script>var __lxMfkey = "legacyKey";</script>"""
		val params = LxManga.extractViewerParams(html)
		assertNotNull(params)
		assertEquals(false, params!!.isV262)
		assertEquals("legacyKey", params.mfKey)

		val plain = """{"at":"oldtok"}"""
		val kb = params.mfKey.toByteArray(Charsets.UTF_8)
		val encoded = ByteArray(plain.length) { i -> (plain[i].code xor kb[i % kb.size].toInt()).toByte() }
		val decoded = LxManga.decodePlainV26Bytes(encoded, params.mfKey)
		assertEquals("oldtok", JSONObject(decoded!!).getString("at"))
	}

	@Test
	fun damCoNuongDefaultDomainIsCafe() {
		val fakeContext = object : MangaLoaderContext() {
			override val parsers: ParsersBundle get() = ParsersBundleImpl
			override val httpClient: OkHttpClient = OkHttpClient()
			override val cookieJar: CookieJar = CookieJar.NO_COOKIES
			override fun getConfig(source: MangaSource) = SourceConfigMock()
			override fun encodeBase64(data: ByteArray): String = Base64.getEncoder().encodeToString(data)
			override fun decodeBase64(data: String): ByteArray = Base64.getDecoder().decode(data)
			@Deprecated("Provide a base url")
			override suspend fun evaluateJs(script: String): String? = null
			override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? = null
			override fun getDefaultUserAgent(): String = UserAgents.CHROME_DESKTOP
			override fun createBitmap(width: Int, height: Int): Bitmap = error("Unused")
			override fun redrawImageResponse(response: Response, redraw: (Bitmap) -> Bitmap): Response = response
		}
		val parser = DamCoNuong(fakeContext)
		assertEquals("damconuong.cafe", parser.configKeyDomain.defaultValue)
	}
}
