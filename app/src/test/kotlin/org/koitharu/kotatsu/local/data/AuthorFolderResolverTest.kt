package org.koitharu.kotatsu.local.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.RATING_UNKNOWN
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AuthorFolderResolverTest {

	private lateinit var tempRoot: File

	@Before
	fun setUp() {
		tempRoot = Files.createTempDirectory("author_folder_test_").toFile()
	}

	@After
	fun tearDown() {
		tempRoot.deleteRecursively()
	}

	@Test
	fun shouldUseAuthorFolderMatchesExpectedSources() {
		assertTrue(AuthorFolderResolver.shouldUseAuthorFolder(source("HITOMILA")))
		assertTrue(AuthorFolderResolver.shouldUseAuthorFolder(source("NHENTAI")))
		assertTrue(AuthorFolderResolver.shouldUseAuthorFolder(source("NHENTAI_TO")))
		assertTrue(AuthorFolderResolver.shouldUseAuthorFolder(source("NHENTAI_XXX")))

		assertFalse(AuthorFolderResolver.shouldUseAuthorFolder(source("MANGADEX")))
		assertFalse(AuthorFolderResolver.shouldUseAuthorFolder(source("HENTAICUBE")))
		assertFalse(AuthorFolderResolver.shouldUseAuthorFolder(LocalMangaSource))
	}

	@Test
	fun resolveFolderNameFallsBackToNAForMissingOrPlaceholderAuthors() {
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = emptySet())))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf(""))))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("   "))))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("N/A"))))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("n/a"))))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("NA"))))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("..."))))
		assertEquals("NA", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("/*:?<>|"))))
	}

	@Test
	fun resolveFolderNameNormalizesCasingAndPreservesMixedCase() {
		assertEquals("Mizuryu Kei", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("mizuryu kei"))))
		assertEquals("Mizuryu Kei", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("Mizuryu kei"))))
		assertEquals("Mizuryu Kei", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("Mizuryu Kei"))))
		assertEquals("ShindoL", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("ShindoL"))))
		assertEquals("AS109", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("AS109"))))
		assertEquals("水龍敬", AuthorFolderResolver.resolveFolderName(manga(authors = setOf("水龍敬"))))
	}

	@Test
	fun resolveFolderNamePicksFirstValidAuthorAndSanitizesSpecialNames() {
		assertEquals(
			"Author One",
			AuthorFolderResolver.resolveFolderName(manga(authors = setOf("author one, author two"))),
		)
		assertEquals(
			"Valid Artist",
			AuthorFolderResolver.resolveFolderName(manga(authors = setOf("", "N/A", "Valid Artist", "Second Artist"))),
		)
		assertEquals(
			"A B C",
			AuthorFolderResolver.resolveFolderName(manga(authors = setOf("..a/b:c*?\"<>|#%.."))),
		)
		assertEquals(
			"CON_",
			AuthorFolderResolver.resolveFolderName(manga(authors = setOf("CON"))),
		)
	}

	@Test
	fun ensureAuthorDirCreatesReusesAndAvoidsCollisions() = runBlocking {
		val created = AuthorFolderResolver.ensureAuthorDir(tempRoot, manga(authors = setOf("Mizuryu Kei")))
		assertEquals("Mizuryu Kei", created.name)
		assertTrue(created.isDirectory)
		assertTrue(File(created, AuthorFolderResolver.MARKER_FILE_NAME).isFile)

		val existingLowercase = File(tempRoot, "shindol").apply { mkdirs() }
		val reused = AuthorFolderResolver.ensureAuthorDir(tempRoot, manga(authors = setOf("ShindoL")))
		assertEquals(existingLowercase.canonicalFile, reused.canonicalFile)
		assertNotNull(AuthorFolderResolver.findExistingAuthorDir(tempRoot, manga(authors = setOf("ShindoL"))))
		assertTrue(File(existingLowercase, AuthorFolderResolver.MARKER_FILE_NAME).isFile)

		val collidingMangaDir = File(tempRoot, "CollisionArtist").apply { mkdirs() }
		File(collidingMangaDir, LocalMangaOutput.ENTRY_NAME_INDEX).writeText("{}")
		val avoided = AuthorFolderResolver.ensureAuthorDir(tempRoot, manga(authors = setOf("CollisionArtist")))
		assertEquals("CollisionArtist_author", avoided.name)
		assertTrue(avoided.isDirectory)

		val collidingFile = File(tempRoot, "FileCollision").apply { writeText("occupied") }
		assertTrue(collidingFile.isFile)
		val avoidedFile = AuthorFolderResolver.ensureAuthorDir(tempRoot, manga(authors = setOf("FileCollision")))
		assertEquals("FileCollision_author", avoidedFile.name)
		assertTrue(avoidedFile.isDirectory)
	}

	@Test
	fun isAuthorContainerDirDistinguishesContainersFromMangaDirs() {
		val markedEmpty = File(tempRoot, "MarkedEmpty").apply { mkdirs() }
		File(markedEmpty, AuthorFolderResolver.MARKER_FILE_NAME).createNewFile()
		assertTrue(AuthorFolderResolver.isAuthorContainerDir(markedEmpty))

		val unmarkedWithCbz = File(tempRoot, "UnmarkedWithCbz").apply { mkdirs() }
		createZipWithEntries(
			File(unmarkedWithCbz, "gallery.cbz"),
			LocalMangaOutput.ENTRY_NAME_INDEX to "{}",
		)
		assertTrue(AuthorFolderResolver.isAuthorContainerDir(unmarkedWithCbz))

		val unmarkedWithIndexedSubdir = File(tempRoot, "UnmarkedWithSubdir").apply { mkdirs() }
		val mangaSubdir = File(unmarkedWithIndexedSubdir, "SomeGallery").apply { mkdirs() }
		File(mangaSubdir, LocalMangaOutput.ENTRY_NAME_INDEX).writeText("{}")
		assertTrue(AuthorFolderResolver.isAuthorContainerDir(unmarkedWithIndexedSubdir))

		val multipleCbzMangaDir = File(tempRoot, "MangaWithRootIndex").apply { mkdirs() }
		File(multipleCbzMangaDir, LocalMangaOutput.ENTRY_NAME_INDEX).writeText("{}")
		File(multipleCbzMangaDir, AuthorFolderResolver.MARKER_FILE_NAME).createNewFile()
		assertFalse(AuthorFolderResolver.isAuthorContainerDir(multipleCbzMangaDir))

		val rawImagesMangaDir = File(tempRoot, "RawImagesManga").apply { mkdirs() }
		File(rawImagesMangaDir, "001.jpg").writeText("img")
		assertFalse(AuthorFolderResolver.isAuthorContainerDir(rawImagesMangaDir))

		val rawChaptersDir = File(tempRoot, "RawChaptersManga").apply { mkdirs() }
		createZipWithEntries(File(rawChaptersDir, "ch1.cbz"), "001.png" to "img")
		assertFalse(AuthorFolderResolver.isAuthorContainerDir(rawChaptersDir))

		assertNull(AuthorFolderResolver.findExistingAuthorDir(tempRoot, manga(authors = setOf("MangaWithRootIndex"))))
	}

	@Test
	fun deleteAuthorDirIfEmptyDeletesOnlyEmptyMarkedDirs() {
		val authorDir = File(tempRoot, "DeleteTestArtist").apply { mkdirs() }
		File(authorDir, AuthorFolderResolver.MARKER_FILE_NAME).createNewFile()
		val firstCbz = File(authorDir, "one.cbz").apply { writeText("1") }
		val secondCbz = File(authorDir, "two.cbz").apply { writeText("2") }

		assertTrue(firstCbz.delete())
		AuthorFolderResolver.deleteAuthorDirIfEmpty(firstCbz)
		assertTrue(authorDir.exists())

		assertTrue(secondCbz.delete())
		AuthorFolderResolver.deleteAuthorDirIfEmpty(secondCbz)
		assertFalse(authorDir.exists())

		val unmarkedDir = File(tempRoot, "UnmarkedEmpty").apply { mkdirs() }
		val unmarkedChild = File(unmarkedDir, "only.cbz").apply { writeText("1") }
		assertTrue(unmarkedChild.delete())
		AuthorFolderResolver.deleteAuthorDirIfEmpty(unmarkedChild)
		assertTrue(unmarkedDir.exists())
	}

	private fun source(name: String): MangaSource = object : MangaSource {
		override val name: String = name
	}

	private fun manga(
		authors: Set<String>,
		sourceName: String = "HITOMILA",
	) = Manga(
		id = 1L,
		title = "Sample Title",
		altTitles = emptySet(),
		url = "/1",
		publicUrl = "https://hitomi.la/galleries/1.html",
		rating = RATING_UNKNOWN,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = authors,
		source = source(sourceName),
	)

	private fun createZipWithEntries(target: File, vararg entries: Pair<String, String>) {
		ZipOutputStream(FileOutputStream(target)).use { zos ->
			for ((name, content) in entries) {
				zos.putNextEntry(ZipEntry(name))
				zos.write(content.toByteArray())
				zos.closeEntry()
			}
		}
	}
}
