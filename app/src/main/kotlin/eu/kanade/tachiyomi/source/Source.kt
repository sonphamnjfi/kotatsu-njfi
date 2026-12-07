package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import rx.Observable
import tachiyomi.core.common.util.lang.awaitSingle

/**
 * A basic interface for creating a source.
 */
interface Source {

	val id: Long

	val name: String

	val lang: String
		get() = ""

	val language: String
		get() = lang

	val supportsLatest: Boolean

	fun getFilterList(): FilterList = FilterList()

	suspend fun getPopularManga(page: Int): MangasPage

	suspend fun getLatestUpdates(page: Int): MangasPage

	suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage

	suspend fun getMangaDetails(manga: SManga): SManga = fetchMangaDetails(manga).awaitSingle()

	suspend fun getChapterList(manga: SManga): List<SChapter> = fetchChapterList(manga).awaitSingle()

	suspend fun getMangaUpdate(
		manga: SManga,
		chapters: List<SChapter>,
		fetchDetails: Boolean,
		fetchChapters: Boolean,
	): SMangaUpdate

	suspend fun getPageList(chapter: SChapter): List<Page>

	@Deprecated("Use the combined suspend API instead", ReplaceWith("getMangaUpdate"))
	fun fetchMangaDetails(manga: SManga): Observable<SManga> = throw UnsupportedOperationException()

	@Deprecated("Use the combined suspend API instead", ReplaceWith("getMangaUpdate"))
	fun fetchChapterList(manga: SManga): Observable<List<SChapter>> = throw UnsupportedOperationException()

	@Deprecated("Use the suspend API instead", ReplaceWith("getPageList"))
	fun fetchPageList(chapter: SChapter): Observable<List<Page>> = throw UnsupportedOperationException()
}
