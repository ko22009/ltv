package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The source cache is invalidated by the version in the key. The version used to be a hand-typed prefix in two
 * places (the key builder and the cleanup), so a bump in one of them left old answers readable or dropped every
 * new one. The comparison is checked here without a device: these tests must fail if it stops telling a current
 * answer from an old, a longer-numbered or a foreign one.
 */
class SourcesCacheTest {

    @Test
    fun `an answer written now is current`() {
        val key = variantCacheKey("hdrezka,rutube", false, "Зверь", "Beast", "2026")
        // the prefix installed on devices stays as it is: bumping it wipes the whole cache of every user
        assertTrue(key, key.startsWith("variants16_"))
        assertTrue(key, isCurrentVariantCache(key))
        assertEquals(VARIANT_CACHE_VERSION, variantCacheVersion(key))
    }

    @Test
    fun `an answer of the previous version is not current`() {
        assertFalse(isCurrentVariantCache("variants15_0123456789abcdef"))
    }

    @Test
    fun `a longer or shorter number is not the current version`() {
        assertFalse(isCurrentVariantCache("variants160_0123456789abcdef"))
        assertFalse(isCurrentVariantCache("variants1_0123456789abcdef"))
    }

    @Test
    fun `a broken or foreign key is not current and does not crash`() {
        listOf(
            "", "variants", "variants_", "variants16", "variants16-0123",
            "variants999999999999999999999_x", "variantsSixteen_0123", "tmdb_0123", "cached",
        ).forEach { key ->
            assertFalse(key, isCurrentVariantCache(key))
            assertNull(key, variantCacheVersion(key))
        }
    }
}
