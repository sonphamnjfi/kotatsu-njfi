package org.koitharu.kotatsu.details.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.pager.ChaptersPagesViewModel
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.RATING_UNKNOWN
import java.io.File

class DetailsChaptersEnhancementsTest {

	private val remoteSource = object : MangaSource {
		override val name: String = "HITOMILA"
	}

	@Test
	fun flagDownloadingDoesNotOverlapExistingFlags() {
		val existingFlags = listOf(
			ChapterListItem.FLAG_UNREAD,
			ChapterListItem.FLAG_CURRENT,
			ChapterListItem.FLAG_NEW,
			ChapterListItem.FLAG_BOOKMARKED,
			ChapterListItem.FLAG_DOWNLOADED,
			ChapterListItem.FLAG_GRID,
		)
		for (flag in existingFlags) {
			assertEquals(0, ChapterListItem.FLAG_DOWNLOADING.toInt() and flag.toInt())
		}
	}

	@Test
	fun mapChaptersMarksDownloadingStateCorrectly() {
		val ch1 = chapter(1L)
		val ch2 = chapter(2L)
		val ch3 = chapter(3L)
		val remoteManga = manga(listOf(ch1, ch2, ch3))
		val localManga = LocalManga(manga = manga(listOf(ch1)), file = File("dummy.cbz"))
		val details = MangaDetails(
			manga = remoteManga,
			localManga = localManga,
			override = null,
			description = null,
			isLoaded = true,
		)

		val specific = details.mapChapters(
			currentChapterId = 0L,
			newCount = 0,
			branch = null,
			bookmarks = emptyList(),
			isGrid = false,
			isDownloadedOnly = false,
			downloadingChapterIds = setOf(1L, 2L),
			isDownloadingAll = false,
		)
		assertTrue(specific[0].isDownloaded)
		assertFalse(specific[0].isDownloading)
		assertFalse(specific[1].isDownloaded)
		assertTrue(specific[1].isDownloading)
		assertFalse(specific[2].isDownloaded)
		assertFalse(specific[2].isDownloading)

		val all = details.mapChapters(
			currentChapterId = 0L,
			newCount = 0,
			branch = null,
			bookmarks = emptyList(),
			isGrid = false,
			isDownloadedOnly = false,
			downloadingChapterIds = emptySet(),
			isDownloadingAll = true,
		)
		assertFalse(all[0].isDownloading)
		assertTrue(all[1].isDownloading)
		assertTrue(all[2].isDownloading)
	}

	@Test
	fun shouldShowMangaPagesCountOnlyBelowFiveChapters() {
		assertFalse(ChaptersPagesViewModel.shouldShowMangaPagesCount(0))
		assertTrue(ChaptersPagesViewModel.shouldShowMangaPagesCount(1))
		assertTrue(ChaptersPagesViewModel.shouldShowMangaPagesCount(2))
		assertTrue(ChaptersPagesViewModel.shouldShowMangaPagesCount(3))
		assertTrue(ChaptersPagesViewModel.shouldShowMangaPagesCount(4))
		assertFalse(ChaptersPagesViewModel.shouldShowMangaPagesCount(5))
		assertFalse(ChaptersPagesViewModel.shouldShowMangaPagesCount(10))
		assertFalse(ChaptersPagesViewModel.shouldShowMangaPagesCount(100))
	}

	private fun chapter(id: Long) = MangaChapter(
		id = id,
		title = "Chapter $id",
		number = id.toFloat(),
		volume = 0,
		url = "/ch/$id",
		scanlator = null,
		uploadDate = 0L,
		branch = null,
		source = remoteSource,
	)

	private fun manga(chapters: List<MangaChapter>) = Manga(
		id = 100L,
		title = "Sample Manga",
		altTitles = emptySet(),
		url = "/manga/100",
		publicUrl = "https://hitomi.la/galleries/100.html",
		rating = RATING_UNKNOWN,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		chapters = chapters,
		source = remoteSource,
	)
}
