package com.titanejstudios.tuner

import com.titanejstudios.tuner.integrations.HomeAssistant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeAssistantTest {
    @Test
    fun readsTheWatchlistEitherWay() {
        val items = """{"todo.movies":{"items":[{"summary":"The Misadventures of Romesh Ranganathan","uid":"a1","status":"needs_action"},{"summary":"Done one","uid":"b2","status":"completed"}]}}"""
        val newer = JSONObject("""{"changed_states":[],"service_response":$items}""")
        assertEquals(listOf("The Misadventures of Romesh Ranganathan"), HomeAssistant.parseItems(newer, "todo.movies").map { it.summary })
        assertEquals("a1", HomeAssistant.parseItems(JSONObject(items), "todo.movies").single().uid)
        assertEquals(0, HomeAssistant.parseItems(JSONObject(items), "todo.other").size)
    }

    @Test
    fun addressesGetAScheme() {
        assertEquals("http://192.168.1.20:8123", HomeAssistant.normalise("192.168.1.20:8123/"))
        assertEquals("https://x.ui.nabu.casa", HomeAssistant.normalise(" https://x.ui.nabu.casa "))
    }
}
