package com.termfold.app.preview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserSnapshotsTest {
    private val snapshots = BrowserSnapshots()
    private fun data(count: Int = 3) = JSONObject().put("url", "https://example.org")
        .put("title", "Contacts").put("items", JSONArray(List(count) { i ->
            JSONObject().put("ref", i + 1).put("name", "Contact $i").put("role", "button").put("visible", true)
        }))
    private fun render(page: JSONObject, args: JSONObject = JSONObject()) =
        snapshots.render(page, args, 0) { "/tmp/summary" }

    @Test fun isolatedDiffsIncludeUpdatesAndRemovals() {
        val page = data()
        val delta = JSONObject().put("changed", true)
        render(page)
        render(page, JSONObject().put("scope", "#panel"))
        render(page, JSONObject().put("find", "contact 1"))
        assertEquals("Unchanged", render(page, delta))
        page.getJSONArray("items").getJSONObject(0).put("expanded", true)
        page.getJSONArray("items").remove(1)
        assertEquals("~[1] button Contact 0 expanded\n-2", render(page, delta))
        assertTrue(render(page.put("document", "another"), delta).contains("Contacts"))
    }

    @Test fun previewsAreBoundedAndSearchIncludesOffscreen() {
        val page = data(500)
        page.getJSONArray("items").getJSONObject(499).put("visible", false)
        assertTrue(render(page).contains("+460 more"))
        assertTrue(render(page, JSONObject().put("find", "contact 499")).contains("[500] button Contact 499 ↓"))
        assertTrue(render(page, JSONObject().put("all", true)).contains("[500]"))
    }
}
