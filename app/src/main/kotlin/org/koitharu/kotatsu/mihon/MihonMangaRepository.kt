package org.koitharu.kotatsu.mihon

import android.graphics.drawable.Drawable
import android.util.LruCache
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import org.koitharu.kotatsu.core.cache.MemoryContentCache
import org.koitharu.kotatsu.core.exceptions.UnsupportedSourceException
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.core.parser.CachingMangaRepository
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.InternalParsersApi
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap

@OptIn(InternalParsersApi::class)
class MihonMangaRepository(
	override val source: MihonMangaSource,
	private val extensionManager: MihonExtensionManager,
	cache: MemoryContentCache,
) : CachingMangaRepository(cache) {

	private val pageStates = ConcurrentHashMap<QueryKey, PageCursor>()
	private val updateLocks = ConcurrentHashMap<String, Mutex>()
	private val cachedPagesById = LruCache<Long, Page>(1024)
	private val cachedPagesByImageUrl = LruCache<String, Page>(1024)
	private val chapterCache = LruCache<Long, SChapter>(512)
	private val mangaCache = LruCache<Long, SManga>(512)

	override val sortOrders: Set<SortOrder>
		get() = EnumSet.of(SortOrder.POPULARITY, SortOrder.UPDATED)

	override var defaultSortOrder: SortOrder = SortOrder.POPULARITY

	override val filterCapabilities: MangaListFilterCapabilities
		get() = MangaListFilterCapabilities(
			isSearchSupported = true,
			isSearchWithFiltersSupported = true,
			isMultipleTagsSupported = true,
			isTagsExclusionSupported = true,
		)

	override suspend fun getList(
		offset: Int,
		order: SortOrder?,
		filter: MangaListFilter?,
	): List<Manga> {
		val effectiveOrder = order ?: defaultSortOrder
		val query = filter?.query?.trim().orEmpty()
		val hasFilterOptions = filter?.hasNonSearchOptions() == true
		val key = QueryKey(
			order = effectiveOrder,
			query = query,
			includeTags = filter?.tags?.joinToString(",") { it.key }.orEmpty(),
			excludeTags = filter?.tagsExclude?.joinToString(",") { it.key }.orEmpty(),
		)
		val pageNumber = if (offset == 0) {
			1
		} else {
			val prev = pageStates[key] ?: return emptyList()
			if (!prev.hasNextPage) {
				return emptyList()
			}
			prev.nextPage
		}

		val catalogue = requireCatalogueSource()
		val isNsfw = source.isNsfwSource
		val httpSource = catalogue as? HttpSource
		val mangasPage = withContext(Dispatchers.IO) {
			wrapExtensionCall {
				when {
					query.isNotEmpty() || hasFilterOptions -> {
						val filters = MihonMangaMapper.applyFilterToMihonList(
							filter = filter ?: MangaListFilter.EMPTY,
							filters = catalogue.getFilterList(),
						)
						catalogue.getSearchManga(pageNumber, query, filters)
					}

					effectiveOrder == SortOrder.UPDATED && catalogue.supportsLatest -> {
						catalogue.getLatestUpdates(pageNumber)
					}

					else -> {
						catalogue.getPopularManga(pageNumber)
					}
				}
			}
		}

		pageStates[key] = PageCursor(
			nextPage = pageNumber + 1,
			hasNextPage = mangasPage.hasNextPage,
		)

		return mangasPage.mangas.map { sManga ->
			val publicUrl = httpSource?.let {
				runCatching { it.getMangaUrl(sManga) }.getOrNull()
			} ?: runCatching { sManga.url }.getOrDefault("")
			val mapped = MihonMangaMapper.toKotatsuManga(
				sManga = sManga,
				source = source,
				publicUrl = publicUrl,
				isNsfw = isNsfw,
			)
			mangaCache.put(mapped.id, sManga)
			mapped
		}
	}

	override suspend fun getDetailsImpl(manga: Manga): Manga {
		val catalogue = requireCatalogueSource()
		val httpSource = catalogue as? HttpSource
		val sManga = (mangaCache.get(manga.id)?.copy() ?: SManga.create()).apply {
			url = manga.url
			title = manga.title
			thumbnail_url = manga.coverUrl
		}
		val update = withContext(Dispatchers.IO) {
			updateLocks.computeIfAbsent(manga.url) { Mutex() }.withLock {
				wrapExtensionCall {
					catalogue.getMangaUpdate(
						manga = sManga,
						chapters = emptyList(),
						fetchDetails = true,
						fetchChapters = true,
					)
				}
			}
		}
		val updatedSManga = update.manga.apply {
			if (runCatching { url }.getOrNull().isNullOrEmpty()) {
				url = manga.url
			}
			if (runCatching { title }.getOrNull().isNullOrEmpty()) {
				title = manga.title
			}
		}
		val kotatsuChapters = MihonMangaMapper.toKotatsuChapters(update.chapters, source)
		update.chapters.forEach { sChapter ->
			val chUrl = runCatching { sChapter.url }.getOrDefault("")
			val id = MihonMangaMapper.generateUid(source.name, chUrl)
			chapterCache.put(id, sChapter)
		}
		val publicUrl = httpSource?.let {
			runCatching { it.getMangaUrl(updatedSManga) }.getOrNull()
		} ?: manga.publicUrl
		mangaCache.put(manga.id, updatedSManga)
		return MihonMangaMapper.toKotatsuManga(
			sManga = updatedSManga,
			source = source,
			publicUrl = publicUrl,
			chapters = kotatsuChapters,
			isNsfw = source.isNsfwSource,
		)
	}

	override suspend fun getPagesImpl(chapter: MangaChapter): List<MangaPage> {
		val catalogue = requireCatalogueSource()
		val sChapter = (chapterCache.get(chapter.id) ?: SChapter.create().apply {
			url = chapter.url
			name = chapter.title.orEmpty()
			chapter_number = chapter.number
			scanlator = chapter.scanlator
			date_upload = chapter.uploadDate
		})
		val rawPages = withContext(Dispatchers.IO) {
			wrapExtensionCall {
				catalogue.getPageList(sChapter)
			}
		}
		return rawPages.mapIndexed { idx, mihonPage ->
			val pageKey = "${chapter.url}#$idx#${mihonPage.url}"
			val pageId = MihonMangaMapper.generateUid(source.name, pageKey)
			cachedPagesById.put(pageId, mihonPage)
			mihonPage.imageUrl?.takeIf { it.isNotEmpty() }?.let { imgUrl ->
				cachedPagesByImageUrl.put(imgUrl, mihonPage)
			}
			val kotatsuUrl = mihonPage.imageUrl?.takeIf { it.isNotBlank() }
				?: mihonPage.url.takeIf { it.isNotBlank() }
				?: pageKey
			MangaPage(
				id = pageId,
				url = kotatsuUrl,
				preview = null,
				source = source,
			)
		}
	}

	override suspend fun getPageUrl(page: MangaPage): String {
		val mihonPage = cachedPagesById.get(page.id)
		val existing = mihonPage?.imageUrl
		if (!existing.isNullOrBlank()) {
			cachedPagesByImageUrl.put(existing, mihonPage)
			return existing
		}
		val catalogue = requireCatalogueSource()
		if (catalogue !is HttpSource) {
			return existing ?: page.url
		}
		val target = mihonPage ?: Page(index = 0, url = page.url)
		val resolved = withContext(Dispatchers.IO) {
			wrapExtensionCall {
				catalogue.getImageUrl(target)
			}
		}
		target.imageUrl = resolved
		cachedPagesById.put(page.id, target)
		if (resolved.isNotBlank()) {
			cachedPagesByImageUrl.put(resolved, target)
		}
		return resolved
	}

	override suspend fun getFilterOptions(): MangaListFilterOptions {
		val catalogue = try {
			extensionManager.resolveCatalogueSource(source.sourceId)
		} catch (e: CancellationException) {
			throw e
		} catch (e: VirtualMachineError) {
			throw e
		} catch (_: Throwable) {
			null
		} ?: return MangaListFilterOptions()
		val tags = try {
			withContext(Dispatchers.IO) {
				MihonMangaMapper.extractFilterTags(catalogue.getFilterList(), source)
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: VirtualMachineError) {
			throw e
		} catch (_: Throwable) {
			emptySet()
		}
		return MangaListFilterOptions(availableTags = tags)
	}

	override suspend fun getRelatedMangaImpl(seed: Manga): List<Manga> = emptyList()

	fun getHomeUrl(): String? {
		val catalogue = MihonExtensionRegistry.getCatalogueSource(source.sourceId)
		return (catalogue as? HttpSource)?.let {
			runCatching { it.getHomeUrl() }.getOrNull()
		}
	}

	fun getConfigurableSource(): ConfigurableSource? {
		return MihonExtensionRegistry.getCatalogueSource(source.sourceId) as? ConfigurableSource
	}

	fun loadIconDrawable(): Drawable? {
		return extensionManager.loadExtensionIconDrawable(source.pkgName)
	}

	/**
	 * Executes an image / cover HTTP request through the extension's [HttpSource.client]
	 * and [HttpSource.imageRequest] pipeline so custom headers and image-descrambling interceptors work.
	 */
	fun executeImageRequest(incoming: Request): Response {
		val catalogue = runBlocking {
			extensionManager.resolveCatalogueSource(source.sourceId)
		} ?: throw UnsupportedSourceException("Extension not loaded for ${source.title}", null)

		val cleanUrl = incoming.url.toString()
		val httpSource = catalogue as? HttpSource
		if (httpSource == null) {
			throw UnsupportedSourceException("Unsupported Mihon source type", null)
		}

		val cachedPage = cachedPagesByImageUrl.get(cleanUrl)
		val extRequest = if (cachedPage != null) {
			runCatching {
				val copyPage = Page(cachedPage.index, cachedPage.url, cleanUrl, cachedPage.uri)
				httpSource.buildImageRequest(copyPage)
			}.getOrNull()
		} else {
			runCatching {
				httpSource.buildImageRequest(Page(0, cleanUrl, cleanUrl))
			}.getOrNull()
		}

		val finalRequest = if (extRequest != null) {
			val builder = extRequest.newBuilder()
			incoming.header("Range")?.let { range ->
				if (extRequest.header("Range") == null) {
					builder.header("Range", range)
				}
			}
			builder.removeHeader(CommonHeaders.MANGA_SOURCE).build()
		} else {
			val safeHeaders = runCatching { httpSource.headers }.getOrNull()
			incoming.newBuilder()
				.apply {
					if (safeHeaders != null) {
						headers(safeHeaders)
					}
					if (incoming.header("Cache-Control") == null) {
						header("Cache-Control", "no-store")
					}
				}
				.removeHeader(CommonHeaders.MANGA_SOURCE)
				.build()
		}

		return httpSource.client.newCall(finalRequest).execute()
	}

	private suspend fun requireCatalogueSource(): CatalogueSource {
		return extensionManager.resolveCatalogueSource(source.sourceId)
			?: throw UnsupportedSourceException("Mihon extension is not installed or failed to load: ${source.title}", null)
	}

	private inline fun <T> wrapExtensionCall(block: () -> T): T {
		return try {
			block()
		} catch (e: CancellationException) {
			throw e
		} catch (e: VirtualMachineError) {
			throw e
		} catch (e: Throwable) {
			throw MihonMangaMapper.unwrapExtensionThrowable(e, source)
		}
	}

	private data class QueryKey(
		val order: SortOrder,
		val query: String,
		val includeTags: String,
		val excludeTags: String,
	)

	private data class PageCursor(
		val nextPage: Int,
		val hasNextPage: Boolean,
	)
}
