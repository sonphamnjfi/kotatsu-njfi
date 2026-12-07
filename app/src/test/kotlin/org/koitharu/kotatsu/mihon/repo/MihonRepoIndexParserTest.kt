package org.koitharu.kotatsu.mihon.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class MihonRepoIndexParserTest {

	@Test
	fun parseRawAndGzippedProtobufIndexWithUnknownFields() {
		val source1 = protoMessage {
			writeVarintField(1, 4480433466073326866L)
			writeStringField(2, "Ariverse")
			writeStringField(3, "vi")
			writeStringField(4, "https://arigl.xyz")
			writeStringField(5, "https://mirror.arigl.xyz")
			writeStringField(7, "Active")
		}
		val resources1 = protoMessage {
			writeStringField(1, "https://example.com/ariverse.apk")
			writeStringField(2, "https://example.com/ariverse.png")
			// Keiyoushi adds field 501 (jarUrl); parser must skip unknown fields cleanly
			writeStringField(501, "https://example.com/ariverse.jar")
			writeVarintField(502, 42L)
		}
		val ext1 = protoMessage {
			writeStringField(1, "Tachiyomi: Ariverse")
			writeStringField(2, "eu.kanade.tachiyomi.extension.vi.ariverse")
			writeBytesField(3, resources1)
			writeStringField(4, "1.6")
			writeVarintField(5, 106055L)
			writeStringField(6, "1.6.55")
			writeVarintField(7, 3L) // CONTENT_WARNING_NSFW
			writeBytesField(8, source1)
		}
		val extList = protoMessage {
			writeBytesField(1, ext1)
		}
		val indexPb = protoMessage {
			writeStringField(1, "Keiyoushi")
			writeStringField(2, "KEI")
			writeStringField(3, "deadbeef")
			writeStringField(5, "https://keiyoushi.github.io/icon.png")
			writeBytesField(101, extList)
		}

		// Plain protobuf
		val plain = MihonRepoIndexParser.parse(indexPb, "https://repo.example/index.pb")
		assertEquals("Keiyoushi", plain.name)
		assertEquals("KEI", plain.badgeLabel)
		assertEquals("deadbeef", plain.signingKey)
		assertEquals(1, plain.extensions.size)
		val parsedExt = plain.extensions.single()
		assertEquals("Ariverse", parsedExt.name)
		assertEquals("eu.kanade.tachiyomi.extension.vi.ariverse", parsedExt.pkgName)
		assertEquals("https://example.com/ariverse.apk", parsedExt.apkUrl)
		assertEquals("https://example.com/ariverse.png", parsedExt.iconUrl)
		assertEquals("vi", parsedExt.lang)
		assertEquals(106055L, parsedExt.versionCode)
		assertEquals("1.6.55", parsedExt.versionName)
		assertTrue(parsedExt.isNsfw)
		assertFalse(plain.isOutdatedPlaceholder)
		assertEquals(1, parsedExt.sources.size)
		assertEquals(4480433466073326866L, parsedExt.sources.single().id)

		// Gzipped protobuf
		val gz = ByteArrayOutputStream().use { baos ->
			GZIPOutputStream(baos).use { it.write(indexPb) }
			baos.toByteArray()
		}
		val fromGz = MihonRepoIndexParser.parse(gz, "https://repo.example/index.pb")
		assertEquals("Keiyoushi", fromGz.name)
		assertEquals(1, fromGz.extensions.size)
		assertEquals(4480433466073326866L, fromGz.extensions.single().sources.single().id)
	}

	@Test
	fun parseProtobufExtensionListUrlIndirection() {
		val indexPb = protoMessage {
			writeStringField(1, "Custom Store")
			writeStringField(102, "https://repo.example/extensions.pb")
		}
		val parsed = MihonRepoIndexParser.parse(indexPb, "https://repo.example/index.pb")
		assertEquals("Custom Store", parsed.name)
		assertEquals("https://repo.example/extensions.pb", parsed.extensionListUrl)
		assertTrue(parsed.extensions.isEmpty())

		val src = protoMessage {
			writeVarintField(1, 123456L)
			writeStringField(2, "SampleSrc")
			writeStringField(3, "en")
			writeStringField(4, "https://sample.example")
		}
		val ext = protoMessage {
			writeStringField(1, "Sample")
			writeStringField(2, "eu.kanade.tachiyomi.extension.en.sample")
			writeBytesField(3, protoMessage { writeStringField(1, "sample.apk") })
			writeVarintField(5, 10L)
			writeStringField(6, "1.0.0")
			writeVarintField(7, 1L) // SAFE
			writeBytesField(8, src)
		}
		val listBytes = protoMessage { writeBytesField(1, ext) }
		val exts = MihonRepoIndexParser.parseExtensionList(listBytes, "https://repo.example/index.pb")
		assertEquals(1, exts.size)
		assertEquals("https://repo.example/sample.apk", exts.single().apkUrl)
		assertFalse(exts.single().isNsfw)
	}

	@Test
	fun parseLegacyJsonAndDetectKeiyoushiPlaceholder() {
		val legacyJson = """
			[
			  {
			    "name": "Tachiyomi: TruyenVN",
			    "pkg": "eu.kanade.tachiyomi.extension.vi.truyenvn",
			    "apk": "tachiyomi-vi.truyenvn-v1.4.2.apk",
			    "lang": "vi",
			    "code": 42,
			    "version": "1.4.2",
			    "nsfw": 0,
			    "sources": [
			      {"name": "TruyenVN", "lang": "vi", "id": "9988776655", "baseUrl": "https://truyenvn.example"}
			    ]
			  }
			]
		""".trimIndent().encodeToByteArray()

		val parsed = MihonRepoIndexParser.parse(legacyJson, "https://repo.example/index.min.json")
		assertFalse(parsed.isOutdatedPlaceholder)
		assertEquals(1, parsed.extensions.size)
		val ext = parsed.extensions.single()
		assertEquals("TruyenVN", ext.name)
		assertEquals("https://repo.example/apk/tachiyomi-vi.truyenvn-v1.4.2.apk", ext.apkUrl)
		assertEquals("https://repo.example/icon/eu.kanade.tachiyomi.extension.vi.truyenvn.png", ext.iconUrl)
		assertEquals(9988776655L, ext.sources.single().id)

		val placeholderJson = """
			[
			  {
			    "name": "Outdated App",
			    "pkg": "eu.kanade.tachiyomi.extension.all.outdated",
			    "apk": "outdated.apk",
			    "lang": "all",
			    "code": 1,
			    "version": "1.0",
			    "sources": [
			      {"name": "Update to Mihon 0.20.1+", "lang": "all", "id": "1", "baseUrl": "https://mihon.app"}
			    ]
			  }
			]
		""".trimIndent().encodeToByteArray()

		val placeholder = MihonRepoIndexParser.parse(placeholderJson, "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json")
		assertTrue(placeholder.isOutdatedPlaceholder)
		assertEquals(
			"https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
			MihonRepoIndexParser.fallbackProtobufUrl("https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json"),
		)
	}

	@Test
	fun parseModernTachiyomiXJson() {
		val modernJson = """
			{
			  "name": "Modern Repo",
			  "badgeLabel": "MOD",
			  "signingKey": "abc123",
			  "extensionList": {
			    "extensions": [
			      {
			        "name": "NetTruyen",
			        "packageName": "eu.kanade.tachiyomi.extension.vi.nettruyen",
			        "resources": {
			          "apkUrl": "https://cdn.example/nettruyen.apk",
			          "iconUrl": "https://cdn.example/nettruyen.png"
			        },
			        "extensionLib": "1.6",
			        "versionCode": 106010,
			        "versionName": "1.6.10",
			        "contentWarning": "CONTENT_WARNING_MIXED",
			        "sources": [
			          {"id": 555001, "name": "NetTruyen", "language": "vi", "homeUrl": "https://nettruyen.example"}
			        ]
			      }
			    ]
			  }
			}
		""".trimIndent().encodeToByteArray()

		val parsed = MihonRepoIndexParser.parse(modernJson, "https://mod.example/index.json")
		assertEquals("Modern Repo", parsed.name)
		assertEquals("MOD", parsed.badgeLabel)
		assertEquals(1, parsed.extensions.size)
		val ext = parsed.extensions.single()
		assertEquals("NetTruyen", ext.name)
		assertEquals("vi", ext.lang)
		assertFalse(ext.isNsfw)
		assertEquals(555001L, ext.sources.single().id)
	}

	private fun protoMessage(block: ProtoWriter.() -> Unit): ByteArray {
		val w = ProtoWriter()
		w.block()
		return w.toByteArray()
	}

	private class ProtoWriter {
		private val out = ByteArrayOutputStream()

		fun writeVarintField(fieldNumber: Int, value: Long) {
			writeVarint(((fieldNumber shl 3) or 0).toLong())
			writeVarint(value)
		}

		fun writeStringField(fieldNumber: Int, value: String) {
			writeBytesField(fieldNumber, value.encodeToByteArray())
		}

		fun writeBytesField(fieldNumber: Int, bytes: ByteArray) {
			writeVarint(((fieldNumber shl 3) or 2).toLong())
			writeVarint(bytes.size.toLong())
			out.write(bytes)
		}

		private fun writeVarint(value: Long) {
			var v = value
			while ((v and 0x7FL.inv()) != 0L) {
				out.write(((v.toInt() and 0x7F) or 0x80))
				v = v ushr 7
			}
			out.write(v.toInt() and 0x7F)
		}

		fun toByteArray(): ByteArray = out.toByteArray()
	}
}
