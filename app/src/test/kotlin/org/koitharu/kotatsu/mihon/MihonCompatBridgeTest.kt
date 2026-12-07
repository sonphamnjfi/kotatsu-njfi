package org.koitharu.kotatsu.mihon

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.ParsedHttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import rx.Observable
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get

class MihonCompatBridgeTest {

	@Test
	fun injektSingletonResolutionWorks() {
		runCatching {
			Injekt.addSingletonFactory { Json { ignoreUnknownKeys = true } }
		}
		val resolved = Injekt.get<Json>()
		assertTrue(resolved.configuration.ignoreUnknownKeys)
	}

	@Test
	fun parsedHttpSourceAndRxCoroutineBridgeWorkAcrossApiVersions() = runBlocking {
		val src = FakeParsedSource()
		assertTrue(src.id > 0L)

		// v1.4/v1.5 Observable -> suspend bridge
		val popular = src.getPopularManga(1)
		assertEquals(1, popular.mangas.size)
		assertTrue(popular.hasNextPage)
		assertEquals("/manga/alpha", popular.mangas.single().url)
		assertEquals("Alpha Manga", popular.mangas.single().title)

		// getMangaUpdate combines fetchMangaDetails + fetchChapterList
		val update = src.getMangaUpdate(
			manga = SManga.create().apply { url = "/manga/alpha"; title = "Alpha Manga" },
			chapters = emptyList(),
			fetchDetails = true,
			fetchChapters = true,
		)
		assertEquals("Author A", update.manga.author)
		assertEquals(SManga.ONGOING, update.manga.status)
		assertEquals(2, update.chapters.size)

		val mihonSource = MihonMangaSource(
			sourceId = src.id,
			title = src.name,
			lang = src.lang,
			pkgName = "eu.kanade.tachiyomi.extension.vi.fake",
			isNsfwSource = false,
			isPrivate = true,
		)
		val kotatsuChapters = MihonMangaMapper.toKotatsuChapters(update.chapters, mihonSource)
		// Reversed from newest-first to oldest-first
		assertEquals(2, kotatsuChapters.size)
		assertEquals("Chapter 1", kotatsuChapters[0].title)
		assertEquals("Chapter 2", kotatsuChapters[1].title)

		val kotatsuManga = MihonMangaMapper.toKotatsuManga(
			sManga = update.manga,
			source = mihonSource,
			publicUrl = "${src.baseUrl}/manga/alpha",
			chapters = kotatsuChapters,
		)
		assertEquals(MangaState.ONGOING, kotatsuManga.state)
		assertEquals(setOf("Author A", "Artist B"), kotatsuManga.authors)
		assertEquals(2, kotatsuManga.tags.size)
		assertEquals("mihon:${src.id}", kotatsuManga.source.name)
	}

	@Test
	fun filterMappingAndSourceIdentityWork() {
		val source = MihonMangaSource(
			sourceId = 987654321L,
			title = "CuuTruyen",
			lang = "vi",
			pkgName = "eu.kanade.tachiyomi.extension.vi.cuutruyen",
			isNsfwSource = false,
			isPrivate = true,
		)
		val stubCopy = MihonMangaSource(
			sourceId = 987654321L,
			title = "Stub",
			lang = "",
			pkgName = "",
			isNsfwSource = false,
			isPrivate = true,
		)
		assertEquals(source, stubCopy)
		assertEquals(987654321L, MihonMangaSource.parseId("mihon:987654321"))

		class TestCheckBox(name: String) : Filter.CheckBox(name)
		class TestTriState(name: String) : Filter.TriState(name)
		class TestGroup(name: String, filters: List<Filter<*>>) : Filter.Group<Filter<*>>(name, filters)

		val filterList = FilterList(
			TestCheckBox("Action"),
			TestGroup("Genres", listOf(TestTriState("Comedy"), TestTriState("Horror"))),
		)
		val tags = MihonMangaMapper.extractFilterTags(filterList, source)
		assertEquals(setOf("Action", "Comedy", "Horror"), tags.map { it.title }.toSet())

		val applied = MihonMangaMapper.applyFilterToMihonList(
			filter = MangaListFilter(
				tags = setOf(MangaTag("Action", "Action", source), MangaTag("Comedy", "Comedy", source)),
				tagsExclude = setOf(MangaTag("Horror", "Horror", source)),
			),
			filters = filterList,
		)
		assertEquals(true, (applied[0] as Filter.CheckBox).state)
		val groupChildren = (applied[1] as Filter.Group<*>).state
		assertTrue((groupChildren[0] as Filter.TriState).isIncluded())
		assertTrue((groupChildren[1] as Filter.TriState).isExcluded())
		assertFalse((groupChildren[1] as Filter.TriState).isIncluded())
	}

	private class FakeParsedSource : ParsedHttpSource() {
		override val name: String = "FakeSource"
		override val baseUrl: String = "https://fake.example"
		override val lang: String = "vi"
		override val supportsLatest: Boolean = true
		override val client: OkHttpClient = OkHttpClient()

		override fun headersBuilder() = okhttp3.Headers.Builder().add("User-Agent", "TestAgent")

		@Deprecated("Test")
		override fun fetchPopularManga(page: Int): Observable<MangasPage> {
			val html = """
				<html><body>
				  <div class="item"><a href="https://fake.example/manga/alpha" title="Alpha Manga">Alpha Manga</a></div>
				  <a class="next">Next</a>
				</body></html>
			""".trimIndent()
			return Observable.just(popularMangaParse(fakeResponse("$baseUrl/popular/$page", html)))
		}

		@Deprecated("Test")
		override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
			val html = """
				<html><body>
				  <h1 class="title">Alpha Manga</h1>
				  <span class="author">Author A</span>
				  <span class="artist">Artist B</span>
				  <span class="status">Ongoing</span>
				  <div class="genres">Action, Fantasy</div>
				</body></html>
			""".trimIndent()
			return Observable.just(mangaDetailsParse(fakeResponse(baseUrl + manga.url, html)))
		}

		@Deprecated("Test")
		override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> {
			val html = """
				<html><body>
				  <ul class="chapters">
				    <li><a href="https://fake.example/ch/2">Chapter 2</a></li>
				    <li><a href="https://fake.example/ch/1">Chapter 1</a></li>
				  </ul>
				</body></html>
			""".trimIndent()
			return Observable.just(chapterListParse(fakeResponse(baseUrl + manga.url, html)))
		}

		override fun popularMangaSelector() = "div.item"

		override fun popularMangaFromElement(element: Element): SManga = SManga.create().apply {
			val a = element.selectFirst("a")!!
			title = a.text()
			setUrlWithoutDomain(a.attr("href"))
		}

		override fun popularMangaNextPageSelector() = "a.next"

		override fun searchMangaSelector() = "div.item"
		override fun searchMangaFromElement(element: Element) = popularMangaFromElement(element)
		override fun searchMangaNextPageSelector() = "a.next"
		override fun latestUpdatesSelector() = "div.item"
		override fun latestUpdatesFromElement(element: Element) = popularMangaFromElement(element)
		override fun latestUpdatesNextPageSelector() = "a.next"

		override fun mangaDetailsParse(document: Document): SManga = SManga.create().apply {
			url = "/manga/alpha"
			title = document.selectFirst("h1.title")!!.text()
			author = document.selectFirst("span.author")?.text()
			artist = document.selectFirst("span.artist")?.text()
			genre = document.selectFirst("div.genres")?.text()
			status = SManga.ONGOING
			initialized = true
		}

		override fun chapterListSelector() = "ul.chapters li a"

		override fun chapterFromElement(element: Element): SChapter = SChapter.create().apply {
			name = element.text()
			setUrlWithoutDomain(element.attr("href"))
		}

		override fun pageListParse(document: Document): List<Page> = emptyList()
		override fun imageUrlParse(document: Document): String = ""

		private fun fakeResponse(url: String, html: String): Response {
			return Response.Builder()
				.request(Request.Builder().url(url).build())
				.protocol(Protocol.HTTP_1_1)
				.code(200)
				.message("OK")
				.body(html.toResponseBody("text/html; charset=utf-8".toMediaType()))
				.build()
		}
	}
}
