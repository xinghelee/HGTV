// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SearchRecoveryTest {
    private class Fixture {
        var now = 1_800_500_000_000L
        var registrations = 0
        val requests = mutableListOf<Request>()
        val session = PlaybackDeviceSession {
            registrations++
            DeviceRegister.Registered("${333 + registrations}", "444", cookies = mapOf("ttreq" to "anonymous"))
        }
        var respond: (Request) -> Pair<Int, String> = { 444 to "Access Denied" }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, body) = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(body.toResponseBody()).build()
        }.build()
        val repo = ContentRepository(http, { now }, session, sleep = {})
        val appRequests get() = requests.filter { it.url.encodedPath == "/reading/bookapi/search/tab/v" && !isSingleV5(it) }
        val v5Requests get() = requests.filter { it.url.encodedPath == "/reading/bookapi/search/tab/v" && isSingleV5(it) }
        val webRequests get() = requests.filter { it.url.encodedPath == "/api/search/result" }
    }

    private fun tab(request: Request, more: Boolean = false, empty: Boolean = false): String {
        val type = request.url.queryParameter("tab_type")!!.toInt()
        val offset = request.url.queryParameter("offset")!!.toInt()
        val row = JSONObject().put("video_data", JSONArray().put(JSONObject()
            .put("series_id", "${type * 100 + offset}")
            .put("title", "测试${if (type == 19) "漫剧" else "短剧"}$offset")))
        return JSONObject().put("code", 0).put("search_tabs", JSONArray().put(JSONObject()
            .put("tab_type", type).put("has_more", more).put("search_id", "session-$type")
            .put("passback", "cursor-$type-$offset").put("next_offset", offset + type)
            .put("data", if (empty) JSONArray() else JSONArray().put(row)))).toString()
    }

    private fun Fixture.recover(more: Boolean = false) {
        respond = { request ->
            if (request.url.host == "hongguoduanju.com") 444 to "Access Denied"
            else 200 to tab(request, more)
        }
    }

    @Test fun blockedWebsiteUsesBothRegisteredAppTabsWithoutRepeatingTheBlockedRequest() {
        val f = Fixture().apply { recover(more = true) }
        val first = f.repo.searchAll("测试")
        val second = f.repo.searchAll("测试", 2)
        assertEquals(setOf("1900", "1100"), first.items.map { it.id }.toSet())
        assertEquals(setOf("1919", "1111"), second.items.map { it.id }.toSet())
        assertTrue(first.hasMore)
        assertEquals(1, f.webRequests.size)
        assertEquals(1, f.registrations)
        assertEquals(4, f.appRequests.size)
        for (request in f.appRequests) {
            assertEquals("334", request.url.queryParameter("device_id"))
            assertEquals("444", request.url.queryParameter("iid"))
            assertEquals("72232", request.url.queryParameter("version_code"))
            assertEquals("ttreq=anonymous", request.header("Cookie"))
            assertNotNull(request.header("x-medusa"))
            assertNotNull(request.header("x-gorgon"))
        }
        for (request in f.appRequests.drop(2)) {
            val type = request.url.queryParameter("tab_type")!!
            assertEquals("session-$type", request.url.queryParameter("search_id"))
            assertEquals("cursor-$type-0", request.url.queryParameter("passback"))
            assertEquals(type, request.url.queryParameter("offset"))
        }
    }

    @Test fun exhaustedTabIsNotRequestedAgainWhileTheOtherTabStillHasPages() {
        val f = Fixture()
        f.respond = { request ->
            if (request.url.host == "hongguoduanju.com") 444 to "denied"
            else 200 to tab(request, request.url.queryParameter("tab_type") == "19" &&
                request.url.queryParameter("offset")!!.toInt() < 38)
        }
        assertTrue(f.repo.searchAll("测试").hasMore)
        assertEquals(listOf("1919"), f.repo.searchAll("测试", 2).items.map { it.id })
        val last = f.repo.searchAll("测试", 3)
        assertEquals(listOf("1938"), last.items.map { it.id })
        assertFalse(last.hasMore)
        assertEquals(1, f.appRequests.count { it.url.queryParameter("tab_type") == "11" })
    }

    @Test fun typedFallbackDoesNotMixShortDramasAndComics() {
        val f = Fixture().apply { recover() }
        assertEquals(listOf("1900"), f.repo.searchAll("测试", type = ContentType.COMIC).items.map { it.id })
        assertEquals(listOf("1100"), f.repo.searchAll("测试", type = ContentType.SHORT).items.map { it.id })
        assertEquals(2, f.appRequests.size)
    }

    @Test fun fallbackKeepsEverySeasonAndDeduplicatesAcrossTabs() {
        val f = Fixture()
        f.respond = { request ->
            if (request.url.host == "hongguoduanju.com") 444 to "denied"
            else 200 to JSONObject(tab(request)).apply {
                val row = getJSONArray("search_tabs").getJSONObject(0).getJSONArray("data").getJSONObject(0)
                row.put("video_data", JSONArray()
                    .put(JSONObject().put("series_id", "123").put("title", "测试第二季"))
                    .put(JSONObject().put("series_id", "124").put("title", "测试第三季"))
                    .put(JSONObject().put("series_id", "125").put("title", "无关推荐")))
            }.toString()
        }
        assertEquals(listOf("124", "123"), f.repo.searchAll("测试第三季").items.map { it.id })
    }

    @Test fun restartingPageOneDiscardsBothPreviousTabCursors() {
        val f = Fixture().apply { recover(more = true) }
        f.repo.searchAll("测试")
        f.repo.searchAll("测试", 2)
        f.repo.searchAll("测试")
        for (request in f.appRequests.takeLast(2)) {
            assertEquals("0", request.url.queryParameter("offset"))
            assertNull(request.url.queryParameter("search_id"))
            assertNull(request.url.queryParameter("passback"))
        }
    }

    @Test fun expiredOrChangedIdentityCannotContinueOldAppPages() {
        for (rotate in listOf(false, true)) {
            val f = Fixture().apply { recover(more = true) }
            f.repo.searchAll("测试")
            if (rotate) assertTrue(f.session.rotate(f.http)) else f.now += 300_001
            val before = f.requests.size
            assertThrows(SearchSessionExpiredException::class.java) { f.repo.searchAll("测试", 2) }
            assertEquals(before, f.requests.size)
            assertEquals(2, f.repo.searchAll("测试").items.size)
        }
    }

    @Test fun websiteBlockOnLaterPageRestartsInsteadOfMixingUnrelatedAppOffsets() {
        val f = Fixture().apply { recover() }
        assertThrows(SearchSessionExpiredException::class.java) { f.repo.searchAll("测试", 2) }
        assertEquals(0, f.registrations)
        assertEquals(0, f.appRequests.size)
        assertEquals(2, f.repo.searchAll("测试").items.size)
        assertEquals(1, f.webRequests.size)
    }

    @Test fun eachKeywordRetainsItsOwnRouteAndCursors() {
        val f = Fixture().apply { recover(more = true) }
        f.repo.searchAll("测试")
        f.repo.searchAll("新测试")
        assertEquals(2, f.webRequests.size)
        f.repo.searchAll("测试", 2)
        assertEquals(2, f.webRequests.size)
        assertEquals(setOf("1919", "1111"), f.appRequests.takeLast(2).map {
            val type = it.url.queryParameter("tab_type")!!.toInt()
            "${type * 100 + it.url.queryParameter("offset")!!.toInt()}"
        }.toSet())
    }

    @Test fun missingComicTabKeepsTheGeneralResultsAndPagination() {
        // #220: some sessions answer tab_type=19 with only 综合/小说/听书 tabs.
        val f = Fixture()
        f.respond = { request ->
            when {
                request.url.host == "hongguoduanju.com" -> 444 to "denied"
                request.url.queryParameter("tab_type") == "19" ->
                    200 to """{"code":0,"search_tabs":[{"tab_type":11,"data":[]},{"tab_type":1,"data":[]}]}"""
                else -> 200 to tab(request, more = true)
            }
        }
        val first = f.repo.searchAll("测试")
        assertEquals(listOf("1100"), first.items.map { it.id })
        assertTrue(first.hasMore)
        val second = f.repo.searchAll("测试", 2)
        assertEquals(listOf("1111"), second.items.map { it.id })
        // The missing tab is not asked again on later pages.
        assertEquals(listOf("19", "11", "11"), f.appRequests.map { it.url.queryParameter("tab_type") })
    }

    @Test fun aSingleRequestedComicTabThatIsMissingStillFails() {
        val f = Fixture()
        f.respond = { request ->
            if (request.url.host == "hongguoduanju.com") 444 to "denied"
            else 200 to """{"code":0,"search_tabs":[{"tab_type":11,"data":[]}]}"""
        }
        assertThrows(SearchTabMissingException::class.java) { f.repo.searchAll("测试", type = ContentType.COMIC) }
    }

    @Test fun forbiddenOrChallengedWebsiteAlsoMovesToTheAppSearch() {
        val challenge = "<html><script>window.byted_acrawler.init({aid:99999999});</script></html>"
        for (web in listOf(403 to "forbidden", 200 to challenge)) {
            val f = Fixture()
            f.respond = { request ->
                if (request.url.host == "hongguoduanju.com") web else 200 to tab(request)
            }
            assertEquals(setOf("1900", "1100"), f.repo.searchAll("测试").items.map { it.id }.toSet())
            // A challenge page is retried cookie-less before giving up on the website.
            assertEquals(if (web.first == 403) 1 else 4, f.webRequests.size)
        }
    }

    @Test fun blankAppSearchAnswersRetryOnTheV5StackWithTheSameIdentity() {
        val f = Fixture()
        f.respond = { request ->
            when {
                request.url.host == "hongguoduanju.com" -> 444 to "denied"
                isSingleV5(request) -> 200 to tab(request)
                else -> 200 to ""
            }
        }
        assertEquals(setOf("1900", "1100"), f.repo.searchAll("测试").items.map { it.id }.toSet())
        assertEquals(2, f.v5Requests.size)
        val v5 = f.v5Requests.first()
        assertEquals("测试", v5.url.queryParameter("query"))
        assertEquals("334", v5.url.queryParameter("device_id"))
        assertNotNull(v5.header("X-Argus"))
        assertNotNull(v5.header("X-Ladon"))
        assertEquals(1, f.registrations)
    }

    @Test fun failedAppResponsesRemainErrorsAndDoNotBecomeNoResults() {
        for (body in listOf("", "invalid", "{\"code\":110001}", "{\"code\":0}")) {
            val f = Fixture()
            f.respond = { request ->
                if (request.url.host == "hongguoduanju.com") 444 to "denied" else 200 to body
            }
            assertThrows(SearchUnavailableException::class.java) { f.repo.searchAll("测试") }
            assertEquals(1, f.appRequests.size)
        }
    }

    @Test fun aFailedSecondTabDoesNotSilentlyReturnPartialSuccess() {
        val f = Fixture()
        f.respond = { request ->
            when {
                request.url.host == "hongguoduanju.com" -> 444 to "denied"
                f.appRequests.size == 1 -> 200 to tab(request)
                else -> 200 to ""
            }
        }
        assertThrows(SearchUnavailableException::class.java) { f.repo.searchAll("测试") }
        assertEquals(2, f.appRequests.size)
    }

    @Test fun genuineEmptyResultsStopPagination() {
        val f = Fixture()
        f.respond = { request ->
            if (request.url.host == "hongguoduanju.com") 444 to "denied" else 200 to tab(request, empty = true)
        }
        val result = f.repo.searchAll("测试")
        assertTrue(result.items.isEmpty())
        assertFalse(result.hasMore)
        assertEquals(2, f.appRequests.size)
    }

    @Test fun cancellationStopsBeforeRegistrationOrTheNextTab() {
        for (cancelOnWeb in listOf(true, false)) {
            val scope = RequestScope()
            val f = Fixture()
            f.respond = { request ->
                val web = request.url.host == "hongguoduanju.com"
                if (web == cancelOnWeb) scope.cancel()
                if (web) 444 to "denied" else 200 to tab(request)
            }
            assertThrows(IOException::class.java) { scope.run { f.repo.searchAll("测试") } }
            assertEquals(if (cancelOnWeb) 0 else 1, f.appRequests.size)
            assertEquals(if (cancelOnWeb) 0 else 1, f.registrations)
        }
    }
}
