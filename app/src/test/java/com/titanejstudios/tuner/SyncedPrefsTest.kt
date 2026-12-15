package com.titanejstudios.tuner

import android.os.Looper
import com.titanejstudios.tuner.data.Store
import com.titanejstudios.tuner.integrations.LinkSync
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SyncedPrefsTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun theNewerSettingWins() {
        val store = Store(RuntimeEnvironment.getApplication())
        var told = 0
        store.watchSyncedPrefs { told++ }
        store.subtitleScale = 1.4f
        idle()
        assertTrue(told > 0)
        val mine = LinkSync.prefsJson(store).getJSONObject("subtitle_scale")
        assertEquals(1.4, mine.getDouble("v"), 0.01)
        val at = mine.getLong("at")
        // Changed longer ago on the other device: this one's stays.
        assertFalse(LinkSync.applyPrefs(store, JSONObject().put("subtitle_scale", JSONObject().put("at", at - 1).put("v", 2.0))))
        assertEquals(1.4f, store.subtitleScale, 0.01f)
        // Changed since: theirs is taken, and isn't then counted as a change made here.
        assertTrue(LinkSync.applyPrefs(store, JSONObject().put("subtitle_scale", JSONObject().put("at", at + 1).put("v", 2.0))))
        idle()
        assertEquals(2.0f, store.subtitleScale, 0.01f)
        assertEquals(at + 1, LinkSync.prefsJson(store).getJSONObject("subtitle_scale").getLong("at"))
        // Not one of the shared settings: ignored.
        assertFalse(LinkSync.applyPrefs(store, JSONObject().put("night_mode", JSONObject().put("at", at + 5).put("v", true))))
    }

    @Test
    fun keysTravelEncrypted() {
        val store = Store(RuntimeEnvironment.getApplication())
        store.watchSyncedPrefs { }
        store.openSubtitlesKey = "my-secret-key"
        idle()
        val sent = LinkSync.prefsJson(store).getJSONObject("opensubtitles_key")
        val v = sent.getString("v")
        assertTrue(v.startsWith("enc:"))
        assertFalse(v.contains("my-secret-key"))
        // Back in: decrypted. Plain text from elsewhere is refused.
        assertFalse(LinkSync.applyPrefs(store, JSONObject().put("opensubtitles_key", JSONObject().put("at", sent.getLong("at") + 1).put("v", "plain"))))
        store.openSubtitlesKey = null
        idle()
        assertTrue(LinkSync.applyPrefs(store, JSONObject().put("opensubtitles_key", JSONObject().put("at", System.currentTimeMillis() + 60_000).put("v", v))))
        assertEquals("my-secret-key", store.openSubtitlesKey)
    }
}
