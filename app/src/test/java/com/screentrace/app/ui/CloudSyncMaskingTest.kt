package com.screentrace.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudSyncMaskingTest {

    @Test
    fun `maskWebDavEndpoint hides deeper paths and scheme`() {
        assertEquals(
            "dav.jianguoyun.com/dav/...",
            maskWebDavEndpoint("https://dav.jianguoyun.com/dav/ScreenTrace/")
        )
        assertEquals(
            "cloud.example.com/webdav",
            maskWebDavEndpoint("https://cloud.example.com/webdav/")
        )
        assertEquals(
            "cloud.example.com/dav/...",
            maskWebDavEndpoint("cloud.example.com/dav/backup/device1")
        )
        assertEquals(
            "bad host/dav",
            maskWebDavEndpoint("https://user:secret@bad host/dav?token=123#frag")
        )
        assertEquals("", maskWebDavEndpoint("   "))
    }

    @Test
    fun `maskAccountLabel masks email and usernames`() {
        assertEquals("al***@example.com", maskAccountLabel("alice@example.com"))
        assertEquals("a***@b.com", maskAccountLabel("a@b.com"))
        assertEquals("a***@b.com", maskAccountLabel("ab@b.com"))
        assertEquals("jo***oe", maskAccountLabel("john_doe"))
        assertEquals("a***", maskAccountLabel("ab"))
        assertEquals("a***", maskAccountLabel("abc"))
        assertEquals("", maskAccountLabel(""))
    }
}
