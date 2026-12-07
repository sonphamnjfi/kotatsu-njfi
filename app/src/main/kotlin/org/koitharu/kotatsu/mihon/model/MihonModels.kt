package org.koitharu.kotatsu.mihon.model

import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.parsers.model.MangaSource

enum class MihonContentWarning {
	UNSPECIFIED,
	SAFE,
	MIXED,
	NSFW,
}

@Serializable
data class MihonRepoConfig(
	val url: String,
	val name: String = "",
	val iconUrl: String? = null,
	val signingKey: String? = null,
	val extensionCount: Int = 0,
	val lastUpdatedAt: Long = 0L,
)

@Serializable
data class MihonRepoSource(
	val id: Long,
	val name: String,
	val lang: String,
	val baseUrl: String = "",
)

@Serializable
data class MihonRepoExtension(
	val name: String,
	val pkgName: String,
	val apkUrl: String,
	val iconUrl: String = "",
	val lang: String = "",
	val versionCode: Long = 0L,
	val versionName: String = "",
	val extensionLib: String = "",
	val isNsfw: Boolean = false,
	val sources: List<MihonRepoSource> = emptyList(),
	val repoUrl: String = "",
)

data class MihonRepoIndex(
	val name: String = "",
	val badgeLabel: String = "",
	val signingKey: String = "",
	val iconUrl: String? = null,
	val extensionListUrl: String? = null,
	val extensions: List<MihonRepoExtension> = emptyList(),
	val isOutdatedPlaceholder: Boolean = false,
)

@Serializable
data class CachedMihonSourceMeta(
	val sourceId: Long,
	val title: String,
	val lang: String,
	val pkgName: String,
	val isNsfw: Boolean,
	val iconUrl: String? = null,
)

data class InstalledMihonExtension(
	val name: String,
	val pkgName: String,
	val versionName: String,
	val versionCode: Long,
	val lang: String,
	val isNsfw: Boolean,
	val isPrivate: Boolean,
	val iconUrl: String? = null,
	val sources: List<MihonMangaSource> = emptyList(),
	val loadError: String? = null,
)

class MihonMangaSource(
	val sourceId: Long,
	val title: String,
	val lang: String,
	val pkgName: String,
	val isNsfwSource: Boolean,
	val isPrivate: Boolean,
	val iconUrl: String? = null,
) : MangaSource {

	override val name: String = "$PREFIX$sourceId"

	override fun equals(other: Any?): Boolean {
		if (this === other) return true
		if (other !is MihonMangaSource) return false
		return sourceId == other.sourceId
	}

	override fun hashCode(): Int = sourceId.hashCode()

	override fun toString(): String = "MihonMangaSource(id=$sourceId, title=$title, lang=$lang)"

	companion object {
		const val PREFIX = "mihon:"

		fun parseId(sourceName: String): Long? {
			if (!sourceName.startsWith(PREFIX)) return null
			return sourceName.substringAfter(PREFIX).toLongOrNull()
		}
	}
}
