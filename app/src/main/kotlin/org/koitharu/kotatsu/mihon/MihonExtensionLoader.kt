package org.koitharu.kotatsu.mihon

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import dalvik.system.DelegateLastClassLoader
import dalvik.system.PathClassLoader
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import org.koitharu.kotatsu.mihon.model.InstalledMihonExtension
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import java.io.File
import java.io.IOException

internal object MihonExtensionLoader {

	private const val EXTENSION_FEATURE = "tachiyomi.extension"
	private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
	private const val METADATA_SOURCE_FACTORY = "tachiyomi.extension.factory"
	private const val METADATA_NSFW = "tachiyomi.extension.nsfw"
	private const val METADATA_NAME = "tachiyomix.name"
	private const val METADATA_CONTENT_WARNING = "tachiyomix.contentWarning"
	private const val PRIVATE_EXT_SUFFIX = "ext"

	@Suppress("DEPRECATION")
	private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or PackageManager.GET_META_DATA

	fun getPrivateExtensionDir(context: Context): File =
		File(context.filesDir, "mihon_exts").apply { mkdirs() }

	fun isPackageAnExtension(pkgInfo: PackageInfo): Boolean {
		return pkgInfo.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }
	}

	fun installPrivateApk(
		context: Context,
		downloadedApk: File,
		repoStore: MihonRepoStore,
		fallbackIconUrl: String? = null,
		fallbackIconBytes: ByteArray? = null,
	): PackageInfo {
		val pm = context.packageManager
		val pkgInfo = pm.getPackageArchiveInfo(downloadedApk.absolutePath, PACKAGE_FLAGS)
			?: throw IOException("Invalid APK file")
		check(isPackageAnExtension(pkgInfo)) { "${pkgInfo.packageName} is not a Mihon/Tachiyomi extension" }
		pkgInfo.applicationInfo?.fixBasePaths(downloadedApk.absolutePath)

		val pkgName = pkgInfo.packageName
		val dir = getPrivateExtensionDir(context)
		val target = File(dir, "$pkgName.$PRIVATE_EXT_SUFFIX")
		val staged = File(dir, "$pkgName.$PRIVATE_EXT_SUFFIX.part")
		try {
			downloadedApk.inputStream().use { input ->
				staged.outputStream().use { output ->
					input.copyTo(output)
				}
			}
			staged.setReadOnly()
			if (target.exists()) {
				target.setWritable(true)
				target.delete()
			}
			if (!staged.renameTo(target)) {
				throw IOException("Failed to install ${target.name}")
			}
			target.setReadOnly()
		} finally {
			staged.delete()
		}

		saveExtensionIcon(pm, pkgInfo, pkgName, repoStore, fallbackIconBytes, fallbackIconUrl)
		return pkgInfo
	}

	fun uninstallPrivateExtension(context: Context, pkgName: String, repoStore: MihonRepoStore): Boolean {
		repoStore.getIconFile(pkgName).delete()
		val file = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXT_SUFFIX")
		if (!file.exists()) return false
		file.setWritable(true)
		return file.delete()
	}

	data class LoadResult(
		val extensions: List<InstalledMihonExtension>,
		val catalogues: Map<Long, CatalogueSource>,
	)

	fun loadAll(context: Context, repoStore: MihonRepoStore): LoadResult {
		val pm = context.packageManager
		val installedPkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
			pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
		} else {
			@Suppress("DEPRECATION")
			pm.getInstalledPackages(PACKAGE_FLAGS)
		}

		val sharedCandidates = installedPkgs
			.asSequence()
			.filter { isPackageAnExtension(it) }
			.map { PkgCandidate(it, isShared = true) }
			.associateBy { it.packageInfo.packageName }

		val privateCandidates = getPrivateExtensionDir(context)
			.listFiles()
			?.asSequence()
			?.filter { it.isFile && it.extension == PRIVATE_EXT_SUFFIX }
			?.mapNotNull { file ->
				if (file.canWrite()) {
					file.setReadOnly()
				}
				val path = file.absolutePath
				pm.getPackageArchiveInfo(path, PACKAGE_FLAGS)
					?.also { pkg -> pkg.applicationInfo?.fixBasePaths(path) }
					?.takeIf { isPackageAnExtension(it) }
					?.let { PkgCandidate(it, isShared = false) }
			}
			?.associateBy { it.packageInfo.packageName }
			.orEmpty()

		val mergedKeys = LinkedHashSet<String>(sharedCandidates.keys.size + privateCandidates.keys.size)
		mergedKeys.addAll(sharedCandidates.keys)
		mergedKeys.addAll(privateCandidates.keys)

		val selected = mergedKeys.mapNotNull { pkg ->
			selectCandidate(sharedCandidates[pkg], privateCandidates[pkg])
		}

		val extensions = ArrayList<InstalledMihonExtension>(selected.size)
		val catalogues = HashMap<Long, CatalogueSource>()

		for (candidate in selected) {
			val (ext, loadedCatalogues) = loadSingle(context, pm, candidate, repoStore)
			extensions.add(ext)
			catalogues.putAll(loadedCatalogues)
		}

		return LoadResult(
			extensions = extensions.sortedBy { it.name.lowercase() },
			catalogues = catalogues,
		)
	}

	private fun loadSingle(
		context: Context,
		pm: PackageManager,
		candidate: PkgCandidate,
		repoStore: MihonRepoStore,
	): Pair<InstalledMihonExtension, Map<Long, CatalogueSource>> {
		val pkgInfo = candidate.packageInfo
		val appInfo = pkgInfo.applicationInfo
		val metaData = appInfo?.metaData
		val pkgName = pkgInfo.packageName
		val rawLabel = appInfo?.loadLabel(pm)?.toString()
		val extName = (metaData?.getString(METADATA_NAME) ?: rawLabel ?: pkgName)
			.removePrefix("Tachiyomi: ")
			.removePrefix("Mihon: ")
			.trim()
			.ifEmpty { pkgName }
		val versionName = pkgInfo.versionName.orEmpty()
		val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)
		val isNsfw = when {
			metaData == null -> false
			metaData.getInt(METADATA_CONTENT_WARNING, 0) == 2 -> true
			metaData.getInt(METADATA_NSFW, 0) == 1 -> true
			else -> false
		}
		val isPrivate = !candidate.isShared

		if (appInfo == null || metaData == null) {
			return InstalledMihonExtension(
				name = extName,
				pkgName = pkgName,
				versionName = versionName,
				versionCode = versionCode,
				lang = inferLangFromPackage(pkgName),
				isNsfw = isNsfw,
				isPrivate = isPrivate,
				loadError = "Malformed APK metadata",
			) to emptyMap()
		}

		// Ensure icon is cached if shared or not cached yet
		val iconFile = repoStore.getIconFile(pkgName)
		if (!iconFile.exists()) {
			runCatching {
				val drawable = appInfo.loadIcon(pm)
				writeDrawableToFile(drawable, iconFile)
			}
		}

		val sourceDir = appInfo.sourceDir
		if (sourceDir.isNullOrEmpty()) {
			return InstalledMihonExtension(
				name = extName,
				pkgName = pkgName,
				versionName = versionName,
				versionCode = versionCode,
				lang = inferLangFromPackage(pkgName),
				isNsfw = isNsfw,
				isPrivate = isPrivate,
				loadError = "Missing APK path",
			) to emptyMap()
		}

		val classLoader = try {
			createClassLoader(sourceDir, appInfo.nativeLibraryDir, context.classLoader)
		} catch (e: Throwable) {
			return InstalledMihonExtension(
				name = extName,
				pkgName = pkgName,
				versionName = versionName,
				versionCode = versionCode,
				lang = inferLangFromPackage(pkgName),
				isNsfw = isNsfw,
				isPrivate = isPrivate,
				loadError = e.message ?: e.javaClass.simpleName,
			) to emptyMap()
		}

		val rawClasses = metaData.getString(METADATA_SOURCE_CLASS)
			?.takeIf { it.isNotBlank() }
			?: metaData.getString(METADATA_SOURCE_FACTORY)

		if (rawClasses.isNullOrBlank()) {
			return InstalledMihonExtension(
				name = extName,
				pkgName = pkgName,
				versionName = versionName,
				versionCode = versionCode,
				lang = inferLangFromPackage(pkgName),
				isNsfw = isNsfw,
				isPrivate = isPrivate,
				loadError = "Missing tachiyomi.extension.class metadata",
			) to emptyMap()
		}

		val catalogueList = ArrayList<CatalogueSource>()
		val loadError = try {
			rawClasses.split(';')
				.map { it.trim() }
				.filter { it.isNotEmpty() }
				.forEach { className ->
					val fullName = if (className.startsWith(".")) pkgName + className else className
					val instance = Class.forName(fullName, false, classLoader).getDeclaredConstructor().newInstance()
					when (instance) {
						is CatalogueSource -> catalogueList.add(instance)
						is SourceFactory -> {
							instance.createSources().forEach { src ->
								if (src is CatalogueSource) {
									catalogueList.add(src)
								}
							}
						}
						is Source -> Unit
						else -> throw IllegalStateException("Unsupported source class: ${instance.javaClass.name}")
					}
				}
			null
		} catch (e: Throwable) {
			val root = generateSequence(e) { it.cause }.last()
			"${root::class.simpleName}: ${root.message}"
		}

		if (loadError != null) {
			return InstalledMihonExtension(
				name = extName,
				pkgName = pkgName,
				versionName = versionName,
				versionCode = versionCode,
				lang = inferLangFromPackage(pkgName),
				isNsfw = isNsfw,
				isPrivate = isPrivate,
				loadError = loadError,
			) to emptyMap()
		}

		val langs = catalogueList.map { it.lang }.filter { it.isNotEmpty() }.distinct()
		val lang = when (langs.size) {
			0 -> inferLangFromPackage(pkgName)
			1 -> langs.first()
			else -> "all"
		}

		val sourcesMap = LinkedHashMap<Long, CatalogueSource>(catalogueList.size)
		val mihonSources = catalogueList.map { cat ->
			sourcesMap[cat.id] = cat
			MihonMangaSource(
				sourceId = cat.id,
				title = cat.name,
				lang = cat.lang,
				pkgName = pkgName,
				isNsfwSource = isNsfw,
				isPrivate = isPrivate,
				iconUrl = null,
			)
		}

		return InstalledMihonExtension(
			name = extName,
			pkgName = pkgName,
			versionName = versionName,
			versionCode = versionCode,
			lang = lang,
			isNsfw = isNsfw,
			isPrivate = isPrivate,
			sources = mihonSources,
		) to sourcesMap
	}

	private fun createClassLoader(
		dexPath: String,
		librarySearchPath: String?,
		parent: ClassLoader,
	): ClassLoader {
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
			DelegateLastClassLoader(dexPath, librarySearchPath, parent)
		} else {
			PathClassLoader(dexPath, librarySearchPath, parent)
		}
	}

	private fun selectCandidate(shared: PkgCandidate?, privateCandidate: PkgCandidate?): PkgCandidate? {
		if (shared == null) return privateCandidate
		if (privateCandidate == null) return shared
		return if (PackageInfoCompat.getLongVersionCode(shared.packageInfo) >=
			PackageInfoCompat.getLongVersionCode(privateCandidate.packageInfo)
		) {
			shared
		} else {
			privateCandidate
		}
	}

	private fun saveExtensionIcon(
		pm: PackageManager,
		pkgInfo: PackageInfo,
		pkgName: String,
		repoStore: MihonRepoStore,
		fallbackIconBytes: ByteArray?,
		@Suppress("UNUSED_PARAMETER") fallbackIconUrl: String?,
	) {
		val iconFile = repoStore.getIconFile(pkgName)
		val savedFromApk = runCatching {
			val drawable = pkgInfo.applicationInfo?.loadIcon(pm) ?: return@runCatching false
			writeDrawableToFile(drawable, iconFile)
		}.getOrDefault(false)
		if (!savedFromApk && fallbackIconBytes != null && fallbackIconBytes.isNotEmpty()) {
			runCatching {
				iconFile.writeBytes(fallbackIconBytes)
			}
		}
	}

	private fun writeDrawableToFile(drawable: Drawable, file: File): Boolean {
		val bitmap = if (drawable is BitmapDrawable && drawable.bitmap != null) {
			drawable.bitmap
		} else {
			val w = drawable.intrinsicWidth.coerceAtLeast(128)
			val h = drawable.intrinsicHeight.coerceAtLeast(128)
			Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
				val canvas = Canvas(bmp)
				drawable.setBounds(0, 0, canvas.width, canvas.height)
				drawable.draw(canvas)
			}
		}
		file.outputStream().use { out ->
			return bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
		}
	}

	private fun inferLangFromPackage(pkgName: String): String {
		val marker = "extension."
		val idx = pkgName.indexOf(marker)
		return if (idx >= 0) pkgName.substring(idx + marker.length).substringBefore('.') else ""
	}

	private fun ApplicationInfo.fixBasePaths(apkPath: String) {
		if (sourceDir == null) sourceDir = apkPath
		if (publicSourceDir == null) publicSourceDir = apkPath
	}

	private data class PkgCandidate(
		val packageInfo: PackageInfo,
		val isShared: Boolean,
	)
}
