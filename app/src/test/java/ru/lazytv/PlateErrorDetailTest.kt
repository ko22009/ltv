package ru.lazytv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The technical line of the no-access plate must keep both the reason and the bypass state. */
class PlateErrorDetailTest {
    @Test
    fun `the line keeps the reason and the bypass state`() {
        assertEquals("таймаут · обход: выключен", Errors.detailLine("таймаут", "обход: выключен"))
    }

    @Test
    fun `an empty bypass state leaves no dangling separator`() {
        assertEquals("таймаут", Errors.detailLine("таймаут", ""))
        assertEquals("нет сети", Errors.detailLine("нет сети", "   "))
    }

    @Test
    fun `a long text is shortened on both parts, neither one is dropped`() {
        val reason = "таймаут " + "длинное пояснение ".repeat(20)
        val status = "обход: включён, ciadpi работает, вид 3, " + "api.themoviedb.org: обход ".repeat(20)
        val line = Errors.detailLine(reason, status)
        assertTrue(line.length <= 173)
        assertTrue(line.startsWith("таймаут"))
        assertTrue(line.contains("обход: включён"))
        assertTrue(line.endsWith("…"))
    }

    /** Statuses copied from DpiBypass.status: the decision tail («через обход», «напрямую», «пауза») must stay whole. */
    @Test
    fun `every stock bypass status keeps its decision tail`() {
        val statuses = listOf(
            "обход: запущен, ciadpi работает, приём 3, api.themoviedb.org: через обход",
            "обход: не запущен, ciadpi не работает, приём -1, api.themoviedb.org: напрямую",
            "обход: не запущен, ciadpi не работает, приём -1, api.themoviedb.org: пауза",
            "обход: не запущен, ciadpi не работает, приём -1, api.themoviedb.org: через обход",
        )
        assertEquals(listOf(73, 77, 74, 80), statuses.map { it.length })
        for (status in statuses) {
            val line = Errors.detailLine("нет ответа сервера", status)
            assertTrue(line.endsWith(status))
            assertTrue("no ellipsis cuts a stock status: $status", !line.contains("…"))
        }
    }
}
