package eu.kanade.tachiyomi.source.model

/**
 * Define the update strategy for a single [SManga].
 */
@Suppress("UNUSED")
enum class UpdateStrategy {
	ALWAYS_UPDATE,
	ONLY_FETCH_ONCE,
}
