package ru.lazytv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player marks the "Торренты" row by asking whether the stream is a TorrServe stream. The address is a setting, so
 * matching a fixed port broke the mark as soon as the port was changed in the settings.
 */
class NetConfigTorrentStreamTest {
    @Test
    fun `a stream of the configured torrserve is a torrent`() {
        assertTrue(isTorrServeStream("http://127.0.0.1:8090/stream/File.mkv?link=abc&index=1&play", "127.0.0.1:8090"))
    }

    @Test
    fun `a changed port still counts`() {
        assertTrue(isTorrServeStream("http://192.168.1.10:9123/stream/f.mkv?link=x&play", "192.168.1.10:9123"))
    }

    @Test
    fun `an address typed with a scheme still matches`() {
        assertTrue(isTorrServeStream("http://127.0.0.1:8090/stream/f.mkv?play", " http://127.0.0.1:8090/ "))
    }

    @Test
    fun `a site stream is not a torrent`() {
        assertFalse(isTorrServeStream("https://hdrezka-fly.net/video/1.mp4", "127.0.0.1:8090"))
    }

    @Test
    fun `another host on the same port is not a torrent`() {
        assertFalse(isTorrServeStream("http://127.0.0.2:8090/stream/f.mkv?play", "127.0.0.1:8090"))
    }

    @Test
    fun `an empty setting matches nothing`() {
        assertFalse(isTorrServeStream("http://127.0.0.1:8090/stream/f.mkv?play", "  "))
    }
}
