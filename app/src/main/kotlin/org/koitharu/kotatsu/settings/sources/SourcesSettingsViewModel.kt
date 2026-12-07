package org.koitharu.kotatsu.settings.sources

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.core.parser.bundle.ParsersUpdater
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import javax.inject.Inject

@HiltViewModel
class SourcesSettingsViewModel @Inject constructor(
	private val sourcesRepository: MangaSourcesRepository,
	@ApplicationContext private val context: Context,
	private val parsersUpdater: ParsersUpdater,
	private val mihonExtensionManager: MihonExtensionManager,
) : BaseViewModel() {

	/** Whether this build, on this phone, takes newer parsers than its own at all. */
	val isParsersUpdateSupported: Boolean
		get() = parsersUpdater.isSupported

	private val linksHandlerActivity = ComponentName(context, "org.koitharu.kotatsu.details.ui.DetailsByLinkActivity")

	val enabledSourcesCount = sourcesRepository.observeEnabledSourcesCount()
		.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, -1)

	val availableSourcesCount = sourcesRepository.observeAvailableSourcesCount()
		.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, -1)

	val deletedSourcesCount = sourcesRepository.observeDeletedSourcesCount()
		.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, 0)

	val installedExtensionsCount = mihonExtensionManager.installedExtensions
		.map { it.size }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, 0)

	val isLinksEnabled = MutableStateFlow(isLinksEnabled())

	fun getDeletedBuiltInSources(): List<ParserMangaSource> {
		return sourcesRepository.getDeletedBuiltInSources()
	}

	fun restoreDeletedSources(names: Collection<String>) {
		launchJob(Dispatchers.Default) {
			sourcesRepository.restoreDeletedSources(names)
		}
	}

	fun restoreAllDeletedSources() {
		launchJob(Dispatchers.Default) {
			sourcesRepository.restoreAllDeletedSources()
		}
	}

	fun setLinksEnabled(isEnabled: Boolean) {
		context.packageManager.setComponentEnabledSetting(
			linksHandlerActivity,
			if (isEnabled) COMPONENT_ENABLED_STATE_ENABLED else COMPONENT_ENABLED_STATE_DISABLED,
			PackageManager.DONT_KILL_APP,
		)
		isLinksEnabled.value = isLinksEnabled()
	}

	private fun isLinksEnabled(): Boolean {
		val state = context.packageManager.getComponentEnabledSetting(linksHandlerActivity)
		return state == COMPONENT_ENABLED_STATE_ENABLED || state == COMPONENT_ENABLED_STATE_DEFAULT
	}
}
