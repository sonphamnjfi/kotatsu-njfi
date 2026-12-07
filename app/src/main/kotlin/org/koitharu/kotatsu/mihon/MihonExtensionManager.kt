package org.koitharu.kotatsu.mihon

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Looper
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.network.DoHManager
import org.koitharu.kotatsu.core.network.cookies.MutableCookieJar
import org.koitharu.kotatsu.core.network.disableCertificateVerification
import org.koitharu.kotatsu.core.network.installExtraCertificates
import org.koitharu.kotatsu.core.network.proxy.ProxyProvider
import org.koitharu.kotatsu.core.network.webview.WebViewExecutor
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.mihon.model.CachedMihonSourceMeta
import org.koitharu.kotatsu.mihon.model.InstalledMihonExtension
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.mihon.model.MihonRepoConfig
import org.koitharu.kotatsu.mihon.model.MihonRepoExtension
import org.koitharu.kotatsu.mihon.model.MihonRepoIndex
import org.koitharu.kotatsu.mihon.repo.MihonRepoIndexParser
import org.koitharu.kotatsu.parsers.network.UserAgents
import org.koitharu.kotatsu.parsers.util.await
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class MihonExtensionManager @Inject constructor(
	@ApplicationContext private val context: Context,
	@BaseHttpClient private val baseClientProvider: Provider<OkHttpClient>,
	private val cookieJarProvider: Provider<MutableCookieJar>,
	private val webViewExecutorProvider: Provider<WebViewExecutor>,
	private val proxyProvider: ProxyProvider,
	private val httpCacheProvider: Provider<Cache>,
	private val repoStore: MihonRepoStore,
	private val settings: AppSettings,
) {

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val reloadMutex = Mutex()
	private val injektInitialized = AtomicBoolean(false)
	private val receiverRegistered = AtomicBoolean(false)

	@Volatile
	private var initialLoadDone = CompletableDeferred<Unit>()

	val repos: StateFlow<List<MihonRepoConfig>>
		get() = repoStore.repos

	val repoExtensions: StateFlow<List<MihonRepoExtension>>
		get() = repoStore.repoExtensions

	val installedExtensions: StateFlow<List<InstalledMihonExtension>>
		get() = MihonExtensionRegistry.installedExtensions

	fun initInjekt(application: Application) {
		if (injektInitialized.compareAndSet(false, true)) {
			MihonExtensionRegistry.seedCachedMetadata(repoStore.getCachedMetadata())
			Injekt.addSingletonFactory<Application> { application }
			Injekt.addSingletonFactory<Context> { application }
			Injekt.addSingletonFactory<Json> {
				Json {
					ignoreUnknownKeys = true
					explicitNulls = false
				}
			}
			Injekt.addSingletonFactory<ProtoBuf> { ProtoBuf }
			Injekt.addSingletonFactory { webViewExecutorProvider.get() }
			Injekt.addSingletonFactory {
				NetworkHelper(
					context = application,
					clientConfigurator = {
						proxySelector(proxyProvider.selector)
						proxyAuthenticator(proxyProvider.authenticator)
						addInterceptor(proxyProvider.configInterceptor)
						runCatching { dns(DoHManager(httpCacheProvider.get(), settings)) }
						if (settings.isSSLBypassEnabled) {
							disableCertificateVerification()
						} else if (Looper.myLooper() != Looper.getMainLooper()) {
							runCatching { installExtraCertificates(application) }
						}
					},
					mutableCookieJarProvider = { cookieJarProvider.get() },
					userAgentProvider = {
						webViewExecutorProvider.get().defaultUserAgent ?: UserAgents.CHROME_MOBILE
					},
				)
			}
		}
		registerPackageReceiver()
		scope.launch {
			reloadInstalledExtensions()
		}
	}

	suspend fun reloadInstalledExtensions() = reloadMutex.withLock {
		val loaded = withContext(Dispatchers.IO) {
			MihonExtensionLoader.loadAll(context, repoStore)
		}
		MihonExtensionRegistry.replaceLoaded(loaded.extensions, loaded.catalogues)
		val metas = loaded.extensions.flatMap { ext ->
			ext.sources.map { src ->
				CachedMihonSourceMeta(
					sourceId = src.sourceId,
					title = src.title,
					lang = src.lang,
					pkgName = src.pkgName,
					isNsfw = src.isNsfwSource,
					iconUrl = src.iconUrl,
				)
			}
		}
		repoStore.saveCachedMetadata(metas)
		initialLoadDone.complete(Unit)
	}

	suspend fun resolveCatalogueSource(sourceId: Long): CatalogueSource? {
		MihonExtensionRegistry.getCatalogueSource(sourceId)?.let { return it }
		initialLoadDone.await()
		return MihonExtensionRegistry.getCatalogueSource(sourceId)
	}

	suspend fun addRepo(rawUrl: String): MihonRepoConfig {
		val normalized = MihonRepoIndexParser.normalizeRepoUrl(rawUrl)
		require(normalized.startsWith("http://") || normalized.startsWith("https://")) {
			"Invalid repository URL"
		}
		val (finalUrl, index) = fetchIndexWithSmartFallback(normalized)
		val resolvedIndex = resolveExtensionListIfNeeded(finalUrl, index)
		val config = MihonRepoConfig(
			url = finalUrl,
			name = resolvedIndex.name.ifBlank { finalUrl.substringAfter("://").substringBefore('/') },
			iconUrl = resolvedIndex.iconUrl,
			signingKey = resolvedIndex.signingKey.ifBlank { null },
			extensionCount = resolvedIndex.extensions.size,
			lastUpdatedAt = System.currentTimeMillis(),
		)
		repoStore.upsertRepo(config, resolvedIndex.extensions)
		return config
	}

	suspend fun refreshRepo(repoUrl: String): MihonRepoConfig {
		val (finalUrl, index) = fetchIndexWithSmartFallback(repoUrl)
		val resolvedIndex = resolveExtensionListIfNeeded(finalUrl, index)
		val config = MihonRepoConfig(
			url = finalUrl,
			name = resolvedIndex.name.ifBlank { finalUrl.substringAfter("://").substringBefore('/') },
			iconUrl = resolvedIndex.iconUrl,
			signingKey = resolvedIndex.signingKey.ifBlank { null },
			extensionCount = resolvedIndex.extensions.size,
			lastUpdatedAt = System.currentTimeMillis(),
		)
		if (finalUrl != repoUrl) {
			repoStore.removeRepo(repoUrl)
		}
		repoStore.upsertRepo(config, resolvedIndex.extensions)
		return config
	}

	suspend fun refreshAllRepos() {
		val list = repoStore.repos.value
		for (repo in list) {
			refreshRepo(repo.url)
		}
	}

	fun removeRepo(repoUrl: String) {
		repoStore.removeRepo(repoUrl)
	}

	suspend fun installExtension(ext: MihonRepoExtension): InstalledMihonExtension? = withContext(Dispatchers.IO) {
		require(ext.apkUrl.isNotBlank()) { "Missing APK URL for ${ext.name}" }
		val client = baseClientProvider.get()
		val tempApk = File(context.cacheDir, "mihon_ext_${System.currentTimeMillis()}.apk")
		try {
			val request = Request.Builder().url(ext.apkUrl).build()
			client.newCall(request).await().use { response ->
				if (!response.isSuccessful) {
					throw IOException("HTTP ${response.code} downloading ${ext.name}")
				}
				tempApk.outputStream().use { out ->
					response.body.byteStream().copyTo(out)
				}
			}
			val iconBytes = if (ext.iconUrl.isNotBlank()) {
				runCatching {
					client.newCall(Request.Builder().url(ext.iconUrl).build()).await().use { resp ->
						if (resp.isSuccessful) resp.body.bytes() else null
					}
				}.getOrNull()
			} else {
				null
			}
			val pkgInfo = MihonExtensionLoader.installPrivateApk(
				context = context,
				downloadedApk = tempApk,
				repoStore = repoStore,
				fallbackIconUrl = ext.iconUrl,
				fallbackIconBytes = iconBytes,
			)
			reloadInstalledExtensions()
			MihonExtensionRegistry.installedExtensions.value.firstOrNull { it.pkgName == pkgInfo.packageName }
		} finally {
			tempApk.delete()
		}
	}

	suspend fun installLocalApk(uri: Uri): InstalledMihonExtension? = withContext(Dispatchers.IO) {
		val tempApk = File(context.cacheDir, "mihon_local_${System.currentTimeMillis()}.apk")
		try {
			context.contentResolver.openInputStream(uri)?.use { input ->
				tempApk.outputStream().use { output ->
					input.copyTo(output)
				}
			} ?: throw IOException("Unable to read selected APK")
			val pkgInfo = MihonExtensionLoader.installPrivateApk(
				context = context,
				downloadedApk = tempApk,
				repoStore = repoStore,
			)
			reloadInstalledExtensions()
			MihonExtensionRegistry.installedExtensions.value.firstOrNull { it.pkgName == pkgInfo.packageName }
		} finally {
			tempApk.delete()
		}
	}

	/**
	 * Uninstalls a private in-app extension immediately and returns `true`.
	 * Returns `false` for shared system APK extensions (caller should open Android uninstall intent).
	 */
	suspend fun uninstallExtension(ext: InstalledMihonExtension): Boolean {
		if (!ext.isPrivate) {
			return false
		}
		withContext(Dispatchers.IO) {
			MihonExtensionLoader.uninstallPrivateExtension(context, ext.pkgName, repoStore)
		}
		val ids = ext.sources.map { it.sourceId }
		if (ids.isNotEmpty()) {
			repoStore.setSourcesEnabled(ids, isEnabled = true)
			repoStore.setSourcesPinned(ids, isPinned = false)
		}
		reloadInstalledExtensions()
		return true
	}

	fun findExtensionByPkgName(pkgName: String): InstalledMihonExtension? {
		return MihonExtensionRegistry.installedExtensions.value.firstOrNull { it.pkgName == pkgName }
	}

	fun findExtensionForSource(source: MihonMangaSource): InstalledMihonExtension? {
		return MihonExtensionRegistry.installedExtensions.value.firstOrNull { ext ->
			ext.pkgName == source.pkgName || ext.sources.any { it.sourceId == source.sourceId }
		}
	}

	fun loadExtensionIconDrawable(pkgName: String): Drawable? {
		if (pkgName.isBlank()) return null
		val iconFile = repoStore.getIconFile(pkgName)
		if (iconFile.isFile) {
			Drawable.createFromPath(iconFile.absolutePath)?.let { return it }
		}
		return runCatching {
			context.packageManager.getApplicationIcon(pkgName)
		}.getOrNull()
	}

	fun getEnabledMihonSources(skipNsfw: Boolean): List<MangaSourceInfo> {
		val disabled = repoStore.disabledSourceIds.value
		val pinned = repoStore.pinnedSourceIds.value
		val deleted = settings.deletedSources
		return MihonExtensionRegistry.allSources.value
			.asSequence()
			.filter { it.sourceId !in disabled }
			.filter { it.name !in deleted }
			.filter { !skipNsfw || !it.isNsfwSource }
			.map { src ->
				MangaSourceInfo(
					mangaSource = src,
					isEnabled = true,
					isPinned = src.sourceId in pinned,
				)
			}
			.toList()
	}

	fun observeEnabledMihonSources(skipNsfwFlow: Flow<Boolean>): Flow<List<MangaSourceInfo>> {
		return combine(
			MihonExtensionRegistry.allSources,
			repoStore.disabledSourceIds,
			repoStore.pinnedSourceIds,
			skipNsfwFlow,
			settings.observeAsFlow(AppSettings.KEY_SOURCES_DELETED) { deletedSources },
		) { all, disabled, pinned, skipNsfw, deleted ->
			all.asSequence()
				.filter { it.sourceId !in disabled }
				.filter { it.name !in deleted }
				.filter { !skipNsfw || !it.isNsfwSource }
				.map { src ->
					MangaSourceInfo(
						mangaSource = src,
						isEnabled = true,
						isPinned = src.sourceId in pinned,
					)
				}
				.toList()
		}
	}

	fun observeIsEnabled(sourceId: Long): Flow<Boolean> {
		return combine(repoStore.disabledSourceIds, MihonExtensionRegistry.allSources) { disabled, all ->
			all.any { it.sourceId == sourceId } && sourceId !in disabled
		}
	}

	fun setSourcesEnabled(sources: Collection<MihonMangaSource>, isEnabled: Boolean) {
		repoStore.setSourcesEnabled(sources.map { it.sourceId }, isEnabled)
	}

	fun setSourcesPinned(sources: Collection<MihonMangaSource>, isPinned: Boolean) {
		repoStore.setSourcesPinned(sources.map { it.sourceId }, isPinned)
	}

	private suspend fun fetchIndexWithSmartFallback(url: String): Pair<String, MihonRepoIndex> {
		return try {
			val bytes = downloadBytes(url)
			val parsed = MihonRepoIndexParser.parse(bytes, url)
			if (parsed.isOutdatedPlaceholder) {
				val pbUrl = MihonRepoIndexParser.fallbackProtobufUrl(url)
				if (pbUrl != null) {
					val pbBytes = downloadBytes(pbUrl)
					return pbUrl to MihonRepoIndexParser.parse(pbBytes, pbUrl)
				}
			}
			url to parsed
		} catch (e: IOException) {
			val fallbackUrl = MihonRepoIndexParser.fallbackLegacyJsonUrl(url)
			if (fallbackUrl != null) {
				val bytes = downloadBytes(fallbackUrl)
				fallbackUrl to MihonRepoIndexParser.parse(bytes, fallbackUrl)
			} else {
				throw e
			}
		}
	}

	private suspend fun resolveExtensionListIfNeeded(indexUrl: String, index: MihonRepoIndex): MihonRepoIndex {
		if (index.extensions.isNotEmpty() || index.extensionListUrl.isNullOrBlank()) {
			return index
		}
		val listUrl = index.extensionListUrl
		val listBytes = downloadBytes(listUrl)
		val list = MihonRepoIndexParser.parseExtensionList(listBytes, indexUrl)
		return index.copy(extensions = list)
	}

	private suspend fun downloadBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
		val client = baseClientProvider.get()
		val request = Request.Builder().url(url).build()
		client.newCall(request).await().use { response ->
			if (!response.isSuccessful) {
				throw IOException("HTTP ${response.code} for $url")
			}
			response.body.bytes()
		}
	}

	private fun registerPackageReceiver() {
		if (!receiverRegistered.compareAndSet(false, true)) {
			return
		}
		val receiver = object : BroadcastReceiver() {
			override fun onReceive(context: Context?, intent: Intent?) {
				scope.launch {
					reloadInstalledExtensions()
				}
			}
		}
		ContextCompat.registerReceiver(
			context,
			receiver,
			IntentFilter().apply {
				addAction(Intent.ACTION_PACKAGE_ADDED)
				addAction(Intent.ACTION_PACKAGE_REPLACED)
				addAction(Intent.ACTION_PACKAGE_REMOVED)
				addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
				addDataScheme("package")
			},
			ContextCompat.RECEIVER_EXPORTED,
		)
	}
}
