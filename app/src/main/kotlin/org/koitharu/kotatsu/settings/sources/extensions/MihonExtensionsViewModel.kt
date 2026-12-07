package org.koitharu.kotatsu.settings.sources.extensions

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.mihon.model.InstalledMihonExtension
import org.koitharu.kotatsu.mihon.model.MihonRepoConfig
import org.koitharu.kotatsu.mihon.model.MihonRepoExtension
import javax.inject.Inject

data class MihonExtensionsUiState(
	val repos: List<MihonRepoConfig> = emptyList(),
	val installedExtensions: List<InstalledMihonExtension> = emptyList(),
	val repoExtensions: List<MihonRepoExtension> = emptyList(),
	val installedByPkg: Map<String, InstalledMihonExtension> = emptyMap(),
	val repoByPkg: Map<String, MihonRepoExtension> = emptyMap(),
	val availableLanguages: List<String> = emptyList(),
	val selectedLang: String? = null,
	val searchQuery: String = "",
	val installingPkgs: Set<String> = emptySet(),
	val isAddingRepo: Boolean = false,
	val isRefreshingRepos: Boolean = false,
	val statusMessage: String? = null,
	val errorMessage: String? = null,
)

@HiltViewModel
class MihonExtensionsViewModel @Inject constructor(
	private val extensionManager: MihonExtensionManager,
) : ViewModel() {

	private val searchQuery = MutableStateFlow("")
	private val selectedLang = MutableStateFlow<String?>(null)
	private val installingPkgs = MutableStateFlow<Set<String>>(emptySet())
	private val isAddingRepo = MutableStateFlow(false)
	private val isRefreshingRepos = MutableStateFlow(false)
	private val statusMessage = MutableStateFlow<String?>(null)
	private val errorMessage = MutableStateFlow<String?>(null)

	private val repoExtensionsState = combine(
		extensionManager.repos,
		extensionManager.installedExtensions,
		extensionManager.repoExtensions,
	) { repos, installed, repoExts ->
		Triple(repos, installed, repoExts)
	}

	private val filterState = combine(
		searchQuery,
		selectedLang,
		installingPkgs,
		isAddingRepo,
		isRefreshingRepos,
	) { query, lang, installing, adding, refreshing ->
		FilterParams(query, lang, installing, adding, refreshing)
	}

	private val messageState = combine(
		statusMessage,
		errorMessage,
	) { status, error ->
		status to error
	}

	val uiState: StateFlow<MihonExtensionsUiState> = combine(
		repoExtensionsState,
		filterState,
		messageState,
	) { (repos, installed, repoExts), filter, (status, error) ->
		val langs = repoExts.asSequence()
			.map { it.lang.trim() }
			.filter { it.isNotEmpty() }
			.distinct()
			.sortedWith(
				compareBy<String>(
					{
						when (it.lowercase()) {
							"vi" -> 0
							"en" -> 1
							"all" -> 2
							else -> 3
						}
					},
					{ it.lowercase() },
				),
			)
			.toList()

		val query = filter.query.trim()
		val filteredRepoExts = repoExts.filter { ext ->
			val matchesLang = filter.lang == null || ext.lang.equals(filter.lang, ignoreCase = true)
			val matchesQuery = query.isEmpty() ||
				ext.name.contains(query, ignoreCase = true) ||
				ext.pkgName.contains(query, ignoreCase = true) ||
				ext.sources.any { it.name.contains(query, ignoreCase = true) }
			matchesLang && matchesQuery
		}

		MihonExtensionsUiState(
			repos = repos,
			installedExtensions = installed,
			repoExtensions = filteredRepoExts,
			installedByPkg = installed.associateBy { it.pkgName },
			repoByPkg = repoExts.associateBy { it.pkgName },
			availableLanguages = langs,
			selectedLang = filter.lang,
			searchQuery = filter.query,
			installingPkgs = filter.installing,
			isAddingRepo = filter.adding,
			isRefreshingRepos = filter.refreshing,
			statusMessage = status,
			errorMessage = error,
		)
	}.stateIn(viewModelScope, SharingStarted.Eagerly, MihonExtensionsUiState())

	fun setSearchQuery(value: String) {
		searchQuery.value = value
	}

	fun setLanguageFilter(lang: String?) {
		selectedLang.value = if (selectedLang.value == lang) null else lang
	}

	fun clearMessages() {
		statusMessage.value = null
		errorMessage.value = null
	}

	fun addRepo(rawUrl: String) {
		val url = rawUrl.trim()
		if (url.isEmpty() || isAddingRepo.value) return
		viewModelScope.launch(Dispatchers.IO) {
			isAddingRepo.value = true
			errorMessage.value = null
			runCatching {
				extensionManager.addRepo(url)
			}.onSuccess { config ->
				statusMessage.value = "${config.name} (${config.extensionCount})"
			}.onFailure { err ->
				errorMessage.value = err.message ?: err.javaClass.simpleName
			}
			isAddingRepo.value = false
		}
	}

	fun removeRepo(repoUrl: String) {
		extensionManager.removeRepo(repoUrl)
	}

	fun refreshRepos() {
		if (isRefreshingRepos.value) return
		viewModelScope.launch(Dispatchers.IO) {
			isRefreshingRepos.value = true
			errorMessage.value = null
			runCatching {
				extensionManager.refreshAllRepos()
				extensionManager.reloadInstalledExtensions()
			}.onSuccess {
				statusMessage.value = REFRESH_OK_MARKER
			}.onFailure { err ->
				errorMessage.value = err.message ?: err.javaClass.simpleName
			}
			isRefreshingRepos.value = false
		}
	}

	fun installExtension(ext: MihonRepoExtension) {
		if (ext.pkgName in installingPkgs.value) return
		viewModelScope.launch(Dispatchers.IO) {
			installingPkgs.value = installingPkgs.value + ext.pkgName
			errorMessage.value = null
			runCatching {
				extensionManager.installExtension(ext)
			}.onSuccess { installed ->
				if (installed?.loadError != null) {
					errorMessage.value = "${ext.name}: ${installed.loadError}"
				} else {
					statusMessage.value = "$INSTALLED_PREFIX${installed?.name ?: ext.name}"
				}
			}.onFailure { err ->
				errorMessage.value = err.message ?: err.javaClass.simpleName
			}
			installingPkgs.value = installingPkgs.value - ext.pkgName
		}
	}

	fun installLocalApk(uri: Uri) {
		viewModelScope.launch(Dispatchers.IO) {
			errorMessage.value = null
			runCatching {
				extensionManager.installLocalApk(uri)
			}.onSuccess { installed ->
				if (installed?.loadError != null) {
					errorMessage.value = "${installed.name}: ${installed.loadError}"
				} else if (installed != null) {
					statusMessage.value = "$INSTALLED_PREFIX${installed.name}"
				}
			}.onFailure { err ->
				errorMessage.value = err.message ?: err.javaClass.simpleName
			}
		}
	}

	fun uninstallExtension(
		ext: InstalledMihonExtension,
		onSharedUninstall: (String) -> Unit,
	) {
		viewModelScope.launch {
			val uninstalledPrivately = extensionManager.uninstallExtension(ext)
			if (uninstalledPrivately) {
				statusMessage.value = "$UNINSTALLED_PREFIX${ext.name}"
			} else {
				onSharedUninstall(ext.pkgName)
			}
		}
	}

	private data class FilterParams(
		val query: String,
		val lang: String?,
		val installing: Set<String>,
		val adding: Boolean,
		val refreshing: Boolean,
	)

	companion object {
		const val KEIYOUSHI_REPO_URL = "https://github.com/keiyoushi/extensions/raw/repo/index.pb"
		const val REFRESH_OK_MARKER = "__REFRESH_OK__"
		const val INSTALLED_PREFIX = "__INSTALLED__:"
		const val UNINSTALLED_PREFIX = "__UNINSTALLED__:"
	}
}
