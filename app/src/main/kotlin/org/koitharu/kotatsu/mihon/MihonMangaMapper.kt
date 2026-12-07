package org.koitharu.kotatsu.mihon

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import org.koitharu.kotatsu.core.exceptions.CloudFlareBlockedException
import org.koitharu.kotatsu.core.exceptions.CloudFlareException
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import java.io.IOException

/**
 * Pure Kotlin mapper converting Mihon/Tachiyomi models to Kotatsu models (JVM unit-testable).
 */
object MihonMangaMapper {

	fun generateUid(sourceName: String, key: String): Long {
		var h = 1125899906842597L
		for (i in sourceName.indices) {
			h = 31L * h + sourceName[i].code.toLong()
		}
		h = 31L * h + 17L
		for (i in key.indices) {
			h = 31L * h + key[i].code.toLong()
		}
		return h and Long.MAX_VALUE
	}

	fun toKotatsuManga(
		sManga: SManga,
		source: MangaSource,
		publicUrl: String = sManga.url,
		chapters: List<MangaChapter>? = null,
		isNsfw: Boolean = false,
	): Manga {
		val url = runCatching { sManga.url }.getOrDefault("")
		val title = runCatching { sManga.title }.getOrDefault("")
		val genres = sManga.getGenres().orEmpty()
		val tags = genres.mapTo(LinkedHashSet(genres.size)) { genre ->
			MangaTag(
				title = genre,
				key = genre,
				source = source,
			)
		}
		val authors = buildSet {
			sManga.author?.split(',', ';')?.forEach { part ->
				val trimmed = part.trim()
				if (trimmed.isNotEmpty()) add(trimmed)
			}
			sManga.artist?.split(',', ';')?.forEach { part ->
				val trimmed = part.trim()
				if (trimmed.isNotEmpty()) add(trimmed)
			}
		}
		return Manga(
			id = generateUid(source.name, url),
			title = title,
			altTitles = emptySet(),
			url = url,
			publicUrl = publicUrl,
			rating = org.koitharu.kotatsu.parsers.model.RATING_UNKNOWN,
			contentRating = if (isNsfw) ContentRating.ADULT else ContentRating.SAFE,
			coverUrl = sManga.thumbnail_url,
			tags = tags,
			state = mapStatus(sManga.status),
			authors = authors,
			description = sManga.description,
			chapters = chapters,
			source = source,
		)
	}

	fun toKotatsuChapters(
		chapters: List<SChapter>,
		source: MangaSource,
	): List<MangaChapter> {
		if (chapters.isEmpty()) return emptyList()
		// Mihon sources return chapters newest-first; Kotatsu expects oldest-first.
		val reversed = chapters.asReversed()
		return reversed.mapIndexed { index, ch ->
			val url = runCatching { ch.url }.getOrDefault("")
			val name = runCatching { ch.name }.getOrNull()?.takeIf { it.isNotBlank() }
			val rawNumber = ch.chapter_number
			val chapterNumber = if (rawNumber >= 0f) rawNumber else (index + 1).toFloat()
			MangaChapter(
				id = generateUid(source.name, url),
				title = name,
				number = chapterNumber,
				volume = 0,
				url = url,
				scanlator = ch.scanlator?.takeIf { it.isNotBlank() },
				uploadDate = ch.date_upload,
				branch = null,
				source = source,
			)
		}
	}

	fun extractFilterTags(filters: FilterList, source: MangaSource): Set<MangaTag> {
		val tags = LinkedHashSet<MangaTag>()
		fun visit(item: Filter<*>) {
			when (item) {
				is Filter.CheckBox, is Filter.TriState -> {
					val label = item.name.trim()
					if (label.isNotEmpty()) {
						tags.add(MangaTag(title = label, key = label, source = source))
					}
				}

				is Filter.Group<*> -> {
					for (child in item.state) {
						if (child is Filter<*>) {
							visit(child)
						}
					}
				}

				else -> Unit
			}
		}
		for (f in filters) {
			visit(f)
		}
		return tags
	}

	fun applyFilterToMihonList(filter: MangaListFilter, filters: FilterList): FilterList {
		if (filter.tags.isEmpty() && filter.tagsExclude.isEmpty()) {
			return filters
		}
		val includeKeys = filter.tags.mapTo(HashSet()) { it.key.lowercase() }
		val excludeKeys = filter.tagsExclude.mapTo(HashSet()) { it.key.lowercase() }

		fun applyItem(item: Filter<*>) {
			when (item) {
				is Filter.CheckBox -> {
					if (item.name.trim().lowercase() in includeKeys) {
						item.state = true
					}
				}

				is Filter.TriState -> {
					val key = item.name.trim().lowercase()
					when (key) {
						in includeKeys -> item.state = Filter.TriState.STATE_INCLUDE
						in excludeKeys -> item.state = Filter.TriState.STATE_EXCLUDE
					}
				}

				is Filter.Group<*> -> {
					for (child in item.state) {
						if (child is Filter<*>) {
							applyItem(child)
						}
					}
				}

				else -> Unit
			}
		}

		for (f in filters) {
			applyItem(f)
		}
		return filters
	}

	private fun mapStatus(status: Int): MangaState? = when (status) {
		SManga.ONGOING -> MangaState.ONGOING
		SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> MangaState.FINISHED
		SManga.CANCELLED -> MangaState.ABANDONED
		SManga.ON_HIATUS -> MangaState.PAUSED
		else -> null
	}

	/**
	 * Normalizes errors thrown by Mihon / Keiyoushi extensions:
	 * unwraps nested [CloudFlareException]s (re-tagging with [source]) and converts non-VM [Error]s
	 * into [IOException] so Kotatsu displays an error state instead of crashing.
	 */
	fun unwrapExtensionThrowable(error: Throwable, source: MangaSource): Throwable {
		val cf = generateSequence(error) { it.cause?.takeIf { c -> c !== it } }
			.filterIsInstance<CloudFlareException>()
			.firstOrNull()
		if (cf != null) {
			return when (cf) {
				is CloudFlareProtectedException -> if (cf.source == UnknownMangaSource) {
					CloudFlareProtectedException(cf.url, source, cf.headers)
				} else {
					cf
				}

				is CloudFlareBlockedException -> if (cf.source == UnknownMangaSource) {
					CloudFlareBlockedException(cf.url, source)
				} else {
					cf
				}

				else -> cf
			}
		}
		return if (error is Error) {
			IOException("Extension error (${error.javaClass.simpleName}): ${error.message ?: error.javaClass.simpleName}", error)
		} else {
			error
		}
	}
}
