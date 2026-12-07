package org.koitharu.kotatsu.mihon

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.mihon.model.CachedMihonSourceMeta
import org.koitharu.kotatsu.mihon.model.MihonRepoConfig
import org.koitharu.kotatsu.mihon.model.MihonRepoExtension
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MihonRepoStore @Inject constructor(
	@ApplicationContext private val context: Context,
) {

	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
	private val json = Json {
		ignoreUnknownKeys = true
		encodeDefaults = true
	}

	private val repoCacheDir = File(context.filesDir, "mihon_repo_cache").apply { mkdirs() }
	private val iconCacheDir = File(context.filesDir, "mihon_icons").apply { mkdirs() }

	private val _repos = MutableStateFlow(loadRepos())
	val repos: StateFlow<List<MihonRepoConfig>> = _repos.asStateFlow()

	private val _repoExtensions = MutableStateFlow(loadAllCachedRepoExtensions())
	val repoExtensions: StateFlow<List<MihonRepoExtension>> = _repoExtensions.asStateFlow()

	private val _disabledSourceIds = MutableStateFlow(loadIdSet(KEY_DISABLED_SOURCES))
	val disabledSourceIds: StateFlow<Set<Long>> = _disabledSourceIds.asStateFlow()

	private val _pinnedSourceIds = MutableStateFlow(loadIdSet(KEY_PINNED_SOURCES))
	val pinnedSourceIds: StateFlow<Set<Long>> = _pinnedSourceIds.asStateFlow()

	fun getCachedMetadata(): List<CachedMihonSourceMeta> {
		val raw = prefs.getString(KEY_CACHED_SOURCE_META, null) ?: return emptyList()
		return runCatching {
			json.decodeFromString<List<CachedMihonSourceMeta>>(raw)
		}.getOrDefault(emptyList())
	}

	fun saveCachedMetadata(list: List<CachedMihonSourceMeta>) {
		val serialized = json.encodeToString(list)
		prefs.edit { putString(KEY_CACHED_SOURCE_META, serialized) }
	}

	fun getIconFile(pkgName: String): File = File(iconCacheDir, "$pkgName.png")

	fun upsertRepo(config: MihonRepoConfig, extensions: List<MihonRepoExtension>) {
		writeCachedRepoExtensions(config.url, extensions)
		val updated = _repos.value.filterNot { it.url == config.url } + config
		saveRepos(updated)
		_repos.value = updated
		_repoExtensions.value = loadAllCachedRepoExtensions()
	}

	fun removeRepo(repoUrl: String) {
		cacheFileForRepo(repoUrl).delete()
		val updated = _repos.value.filterNot { it.url == repoUrl }
		saveRepos(updated)
		_repos.value = updated
		_repoExtensions.value = loadAllCachedRepoExtensions()
	}

	fun setSourceEnabled(sourceId: Long, isEnabled: Boolean) {
		val next = _disabledSourceIds.value.toMutableSet()
		if (isEnabled) {
			next.remove(sourceId)
		} else {
			next.add(sourceId)
		}
		saveIdSet(KEY_DISABLED_SOURCES, next)
		_disabledSourceIds.value = next
	}

	fun setSourcesEnabled(sourceIds: Collection<Long>, isEnabled: Boolean) {
		val next = _disabledSourceIds.value.toMutableSet()
		if (isEnabled) {
			next.removeAll(sourceIds.toSet())
		} else {
			next.addAll(sourceIds)
		}
		saveIdSet(KEY_DISABLED_SOURCES, next)
		_disabledSourceIds.value = next
	}

	fun setSourcesPinned(sourceIds: Collection<Long>, isPinned: Boolean) {
		val next = _pinnedSourceIds.value.toMutableSet()
		if (isPinned) {
			next.addAll(sourceIds)
		} else {
			next.removeAll(sourceIds.toSet())
		}
		saveIdSet(KEY_PINNED_SOURCES, next)
		_pinnedSourceIds.value = next
	}

	private fun loadRepos(): List<MihonRepoConfig> {
		val raw = prefs.getString(KEY_REPOS, null) ?: return emptyList()
		return runCatching {
			json.decodeFromString<List<MihonRepoConfig>>(raw)
		}.getOrDefault(emptyList())
	}

	private fun saveRepos(repos: List<MihonRepoConfig>) {
		val raw = json.encodeToString(repos)
		prefs.edit { putString(KEY_REPOS, raw) }
	}

	private fun loadIdSet(key: String): Set<Long> {
		val set = prefs.getStringSet(key, null).orEmpty()
		return set.mapNotNull { it.toLongOrNull() }.toSet()
	}

	private fun saveIdSet(key: String, ids: Set<Long>) {
		prefs.edit { putStringSet(key, ids.map { it.toString() }.toSet()) }
	}

	private fun cacheFileForRepo(repoUrl: String): File {
		val key = repoUrl.hashCode().toUInt().toString(16)
		return File(repoCacheDir, "repo_$key.json")
	}

	private fun writeCachedRepoExtensions(repoUrl: String, extensions: List<MihonRepoExtension>) {
		runCatching {
			cacheFileForRepo(repoUrl).writeText(json.encodeToString(extensions))
		}
	}

	private fun loadAllCachedRepoExtensions(): List<MihonRepoExtension> {
		val currentRepos = loadRepos()
		val seen = LinkedHashMap<String, MihonRepoExtension>()
		for (repo in currentRepos) {
			val file = cacheFileForRepo(repo.url)
			if (!file.isFile) continue
			val list = runCatching {
				json.decodeFromString<List<MihonRepoExtension>>(file.readText())
			}.getOrDefault(emptyList())
			for (ext in list) {
				val existing = seen[ext.pkgName]
				if (existing == null || ext.versionCode > existing.versionCode) {
					seen[ext.pkgName] = ext
				}
			}
		}
		return seen.values.sortedBy { it.name.lowercase() }
	}

	private companion object {
		const val PREFS_NAME = "mihon_repos"
		const val KEY_REPOS = "repos"
		const val KEY_CACHED_SOURCE_META = "cached_source_meta"
		const val KEY_DISABLED_SOURCES = "disabled_source_ids"
		const val KEY_PINNED_SOURCES = "pinned_source_ids"
	}
}
