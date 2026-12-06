package ru.lazytv

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The address of the config file names the sites the app reads, so a plain-HTTP address could be replaced on the way.
 * It is refused before the download; the previous file and the mirror rotation stay as they were.
 */
class NetConfigRemoteUrlTest {
    @Test
    fun `an https address is accepted`() {
        assertNull(RemoteConfig.configProblem("https://gist.githubusercontent.com/user/1/raw/addresses.json"))
    }

    @Test
    fun `an address without a scheme is refused`() {
        val line = RemoteConfig.configProblem("gist.githubusercontent.com/user/1/raw/addresses.json")
        assertTrue(line.orEmpty().contains("https://"))
    }

    @Test
    fun `a plain http address is refused`() {
        val line = RemoteConfig.configProblem("http://example.com/addresses.json")
        assertTrue(line.orEmpty().contains("https://"))
    }

    @Test
    fun `another scheme is refused`() {
        val line = RemoteConfig.configProblem("ftp://example.com/addresses.json")
        assertTrue(line.orEmpty().contains("https://"))
    }

    @Test
    fun `the scheme is not case sensitive and surrounding spaces are ignored`() {
        assertNull(RemoteConfig.configProblem("  HTTPS://example.com/addresses.json  "))
    }

    @Test
    fun `no address at all keeps the built-in ones and says so`() {
        val line = RemoteConfig.configProblem("   ")
        assertTrue(line.orEmpty().contains("встроенные"))
    }
}
