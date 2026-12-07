package org.koitharu.kotatsu.mihon

import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.mihon.model.CachedMihonSourceMeta
import org.koitharu.kotatsu.mihon.model.InstalledMihonExtension
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide registry so [org.koitharu.kotatsu.core.model.MangaSource] can synchronously resolve `"mihon:<id>"`
 * anywhere (Room queries, Parcelables, notifications, shortcuts), backed by cached metadata until dex loading finishes.
 */
object MihonExtensionRegistry {

	private val liveSources = ConcurrentHashMap<Long, MihonMangaSource>()
	private val liveCatalogueSources = ConcurrentHashMap<Long, CatalogueSource>()
	private val cachedMetadata = ConcurrentHashMap<Long, CachedMihonSourceMeta>()

	private val _installedExtensions = MutableStateFlow<List<InstalledMihonExtension>>(emptyList())
	val installedExtensions: StateFlow<List<InstalledMihonExtension>> = _installedExtensions.asStateFlow()

	private val _allSources = MutableStateFlow<List<MihonMangaSource>>(emptyList())
	val allSources: StateFlow<List<MihonMangaSource>> = _allSources.asStateFlow()

	fun seedCachedMetadata(entries: Collection<CachedMihonSourceMeta>) {
		for (meta in entries) {
			cachedMetadata[meta.sourceId] = meta
		}
	}

	fun replaceLoaded(
		extensions: List<InstalledMihonExtension>,
		catalogues: Map<Long, CatalogueSource>,
	) {
		liveSources.clear()
		liveCatalogueSources.clear()
		liveCatalogueSources.putAll(catalogues)
		val flatSources = ArrayList<MihonMangaSource>()
		for (ext in extensions) {
			for (src in ext.sources) {
				liveSources[src.sourceId] = src
				cachedMetadata[src.sourceId] = CachedMihonSourceMeta(
					sourceId = src.sourceId,
					title = src.title,
					lang = src.lang,
					pkgName = src.pkgName,
					isNsfw = src.isNsfwSource,
					iconUrl = src.iconUrl,
				)
				flatSources.add(src)
			}
		}
		_installedExtensions.value = extensions
		_allSources.value = flatSources
	}

	fun getCatalogueSource(sourceId: Long): CatalogueSource? = liveCatalogueSources[sourceId]

	fun resolveOrStub(sourceName: String): MangaSource? {
		val id = MihonMangaSource.parseId(sourceName) ?: return null
		liveSources[id]?.let { return it }
		cachedMetadata[id]?.let { meta ->
			return MihonMangaSource(
				sourceId = meta.sourceId,
				title = meta.title,
				lang = meta.lang,
				pkgName = meta.pkgName,
				isNsfwSource = meta.isNsfw,
				isPrivate = true,
				iconUrl = meta.iconUrl,
			)
		}
		return MihonMangaSource(
			sourceId = id,
			title = "Mihon #$id",
			lang = "",
			pkgName = "",
			isNsfwSource = false,
			isPrivate = true,
			iconUrl = null,
		)
	}
}
