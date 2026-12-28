package com.mooncast.app.data

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PrefsStoreV171Test {

    @Test
    fun normalizeDefaultQuality_supports720pAndLow() {
        assertEquals("original", PrefsStore.normalizeDefaultQuality(null))
        assertEquals("original", PrefsStore.normalizeDefaultQuality("original"))
        assertEquals("4k", PrefsStore.normalizeDefaultQuality("4K"))
        assertEquals("1080p", PrefsStore.normalizeDefaultQuality("1080"))
        assertEquals("720p", PrefsStore.normalizeDefaultQuality("720"))
        assertEquals("720p", PrefsStore.normalizeDefaultQuality("720p"))
        assertEquals("low", PrefsStore.normalizeDefaultQuality("low"))
        assertEquals("low", PrefsStore.normalizeDefaultQuality("480p"))
        assertEquals("low", PrefsStore.normalizeDefaultQuality("smooth"))
    }

    @Test
    fun savedAccountPool_upsertSwitchAndRemove() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val prefs = PrefsStore(ctx)
        val server = "http://192.168.1.10:5220"

        prefs.upsertSavedAccount(
            SavedAccount(
                serverBaseUrl = "$server/",
                username = "alice",
                displayName = "Alice",
                authToken = "tok-alice",
                cookieHeader = "ck-alice",
                lastUsedAt = 100L
            )
        )
        prefs.upsertSavedAccount(
            SavedAccount(
                serverBaseUrl = server,
                username = "bob",
                displayName = "Bob",
                authToken = "tok-bob",
                cookieHeader = "ck-bob",
                lastUsedAt = 200L
            )
        )

        val list = prefs.getSavedAccounts(server)
        assertEquals(2, list.size)
        assertEquals("bob", list[0].username)
        assertEquals("alice", list[1].username)

        prefs.switchToAccount(list[1])
        assertEquals("tok-alice", prefs.authToken)
        assertEquals("ck-alice", prefs.cookieHeader)

        prefs.removeSavedAccount(server, "bob")
        val after = prefs.getSavedAccounts(server)
        assertEquals(1, after.size)
        assertTrue(after[0].username == "alice")
    }
}
