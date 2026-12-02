package org.koitharu.kotatsu.local.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

object AuthorFolderResolver {

	const val FALLBACK_AUTHOR_DIR = "NA"
	const val MARKER_FILE_NAME = ".kotatsu_author_dir"

	private val AUTHOR_FOLDER_SOURCES = setOf("HITOMILA", "NHENTAI", "NHENTAI_TO", "NHENTAI_XXX")
	private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "jxl", "bmp", "heif", "heic")
	private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|#%\\u0000-\\u001F\\u007F\\uFFF0-\\uFFFF]")
	private val MULTI_WHITESPACE = Regex("\\s+")
	private val RESERVED_NAMES = setOf(
		"CON", "PRN", "AUX", "NUL",
		"COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
		"LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
	)
	private const val MAX_FOLDER_NAME_LENGTH = 80
	private const val MAX_FALLBACK_ZIP_CHECKS = 2

	private val dirMutex = Mutex()

	fun shouldUseAuthorFolder(source: MangaSource): Boolean = source.unwrap().name in AUTHOR_FOLDER_SOURCES

	fun hasValidAuthor(manga: Manga): Boolean = extractPrimaryAuthor(manga.authors) != null

	fun resolveFolderName(manga: Manga): String {
		val primaryAuthor = extractPrimaryAuthor(manga.authors) ?: return FALLBACK_AUTHOR_DIR
		return sanitizeFolderName(primaryAuthor)
	}

	fun findExistingAuthorDir(root: File, manga: Manga): File? {
		val folderName = resolveFolderName(manga)
		val direct = File(root, folderName)
		if (direct.isDirectory && !File(direct, LocalMangaOutput.ENTRY_NAME_INDEX).exists()) {
			return direct
		}
		return root.listFiles()?.firstOrNull { child ->
			child.isDirectory &&
				child.name.equals(folderName, ignoreCase = true) &&
				!File(child, LocalMangaOutput.ENTRY_NAME_INDEX).exists()
		}
	}

	suspend fun ensureAuthorDir(root: File, manga: Manga): File = withContext(Dispatchers.IO) {
		dirMutex.withLock {
			val existing = findExistingAuthorDir(root, manga)
			if (existing != null) {
				touchMarker(existing)
				return@withLock existing
			}
			val baseName = resolveFolderName(manga)
			var attempt = 0
			var candidate: File
			while (true) {
				val name = when (attempt) {
					0 -> baseName
					1 -> "${baseName}_author"
					else -> "${baseName}_author_$attempt"
				}
				val next = File(root, name)
				val isOccupiedByNonContainer = next.isFile ||
					(next.isDirectory && File(next, LocalMangaOutput.ENTRY_NAME_INDEX).exists())
				if (!isOccupiedByNonContainer) {
					candidate = next
					break
				}
				attempt++
			}
			if (!candidate.isDirectory && !candidate.mkdirs() && !candidate.isDirectory) {
				throw IOException("Cannot create author directory: ${candidate.path}")
			}
			touchMarker(candidate)
			candidate
		}
	}

	fun isAuthorContainerDir(dir: File): Boolean {
		if (!dir.isDirectory || File(dir, LocalMangaOutput.ENTRY_NAME_INDEX).exists()) {
			return false
		}
		if (File(dir, MARKER_FILE_NAME).exists()) {
			return true
		}
		val children = dir.listFiles().orEmpty()
		var checkedZips = 0
		var hasIndexedChild = false
		for (child in children) {
			if (child.isHidden || child.name.startsWith('.')) {
				continue
			}
			if (child.isFile) {
				if (MimeTypes.getNormalizedExtension(child.name) in IMAGE_EXTENSIONS) {
					return false
				}
				if (child.isZipArchive && checkedZips < MAX_FALLBACK_ZIP_CHECKS) {
					checkedZips++
					val hasIndex = runCatching {
						ZipFile(child).use { it.getEntry(LocalMangaOutput.ENTRY_NAME_INDEX) != null }
					}.getOrDefault(false)
					if (hasIndex) {
						hasIndexedChild = true
					}
				}
			} else if (child.isDirectory) {
				if (File(child, LocalMangaOutput.ENTRY_NAME_INDEX).exists()) {
					hasIndexedChild = true
				}
			}
		}
		return hasIndexedChild
	}

	fun deleteAuthorDirIfEmpty(mangaFile: File) {
		val parent = mangaFile.parentFile ?: return
		val marker = File(parent, MARKER_FILE_NAME)
		if (!parent.isDirectory || !marker.exists()) {
			return
		}
		val children = parent.listFiles() ?: return
		if (children.none { it.name != MARKER_FILE_NAME }) {
			marker.delete()
			parent.delete()
			if (parent.exists()) {
				touchMarker(parent)
			}
		}
	}

	private fun extractPrimaryAuthor(authors: Collection<String>): String? {
		for (entry in authors) {
			for (part in entry.split(',')) {
				val trimmed = part.trim()
				if (
					trimmed.isNotEmpty() &&
					!trimmed.equals("n/a", ignoreCase = true) &&
					!trimmed.equals("na", ignoreCase = true)
				) {
					return trimmed
				}
			}
		}
		return null
	}

	private fun sanitizeFolderName(raw: String): String {
		val cleaned = raw
			.replace(ILLEGAL_CHARS, " ")
			.replace(MULTI_WHITESPACE, " ")
			.trim { it.isWhitespace() || it == '.' }
		if (cleaned.isBlank()) {
			return FALLBACK_AUTHOR_DIR
		}
		val normalized = cleaned.split(' ').joinToString(" ") { word ->
			word.replaceFirstChar { ch ->
				if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
			}
		}
		val truncated = normalized
			.take(MAX_FOLDER_NAME_LENGTH)
			.trimEnd { it.isWhitespace() || it == '.' }
		if (
			truncated.isBlank() ||
			truncated.equals("n/a", ignoreCase = true) ||
			truncated.equals("na", ignoreCase = true)
		) {
			return FALLBACK_AUTHOR_DIR
		}
		return if (truncated.uppercase(Locale.ROOT) in RESERVED_NAMES) {
			"${truncated}_"
		} else {
			truncated
		}
	}

	private fun touchMarker(dir: File) {
		val marker = File(dir, MARKER_FILE_NAME)
		if (!marker.exists()) {
			runCatching { marker.createNewFile() }
		}
	}
}
