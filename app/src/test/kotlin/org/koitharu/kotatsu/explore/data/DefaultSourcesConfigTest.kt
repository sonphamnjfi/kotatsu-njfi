package org.koitharu.kotatsu.explore.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DefaultSourcesConfigTest {

	@Test
	fun defaultEnabledSourcesMatchExactTwelve() {
		val expected = listOf(
			"HITOMILA",
			"NHENTAI_TO",
			"SAYHENTAI",
			"MANGA18FX",
			"HENTAI_4FREE",
			"LXMANGA",
			"DAMCONUONG",
			"NHATTRUYENVN",
			"GOCTRUYENTRANHVUI",
			"OMEGASCANS",
			"TOONIZY",
			"MANHWA18COM",
		)
		assertEquals(12, MangaSourcesRepository.DEFAULT_ENABLED_SOURCES.size)
		assertEquals(expected, MangaSourcesRepository.DEFAULT_ENABLED_SOURCES)
		assertEquals(expected.size, MangaSourcesRepository.DEFAULT_ENABLED_SOURCES.toSet().size)
		assertFalse(MangaSourcesRepository.DEFAULT_ENABLED_SOURCES.contains("MANHWA18"))
		assertFalse(MangaSourcesRepository.DEFAULT_ENABLED_SOURCES.contains("MANHWA18CC"))
	}
}
