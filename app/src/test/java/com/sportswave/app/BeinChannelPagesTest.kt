package com.sportswave.app

import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class BeinChannelPagesTest {
    private val catalog = BeinChannelPages.parse(JSONArray(File("src/main/assets/bein-web-channels.json").readText()))
    private val native = Source("channel", "beIN SPORTS 9", "Multi-sport", "",
        integration="yacine", provider="beIN", catalogCategory="beIN SPORTS (720P)")
    private fun event(ref: Broadcast) = Catalog.events.first().copy(demo=false, broadcasts=listOf(ref))

    @Test fun exactChannelKeepsItsNativeSourceAndOffersTheRegisteredInAppPlayer() {
        val page = catalog.forSource(native).single()
        assertEquals("freeshot-bein-9", page.id)
        assertEquals("https://freeshot.live/live-tv/bein-sports-9-arabia/326", page.url)
        assertFalse(WebProviders.validPage(WatchPage("direct",page.url)))
        assertFalse(WebProviders.validPage(WatchPage("freeshot",page.url)))
        val policy = requireNotNull(WebProviders.sitePolicy(page))
        assertEquals(page.url,policy.entryUrl)
        assertTrue(policy.allowsNavigation(page.url,true))
        assertFalse(policy.allowsNavigation("https://freeshot.live/",true))
        assertEquals(listOf(page),catalog.forEvent(event(Broadcast(sourceId=native.id)),listOf(native)))
        assertEquals("freeshot-bein-news",catalog.forSource(native.copy(name="beIN News")).single().id)
    }

    @Test fun namedArabicChannelCanOpenItsInAppPlayerWithNoCachedYacineRecords() {
        val refs = listOf("beIN SPORTS 9", "بي إن سبورتس ٩", "beIN SPORTS 9 HD")
        for (name in refs) {
            assertEquals("freeshot-bein-9", catalog.forEvent(event(Broadcast(provider="beIN",channelName=name)),emptyList()).single().id)
        }
        assertEquals("freeshot-bein-news",catalog.forEvent(event(Broadcast(channelName="beIN SPORTS News")),emptyList()).single().id)
    }

    @Test fun partialNamesOtherServicesAndExplicitSourceIdsDoNotGetCrossChannelLinks() {
        for (name in listOf("beIN SPORTS 19", "beIN XTRA 1", "beIN MAX 1", "beIN SPORTS 1 France", "beIN English 1")) {
            assertTrue(catalog.forSource(native.copy(name=name)).isEmpty())
        }
        assertTrue(catalog.forSource(native.copy(catalogCategory="FRANCE")).isEmpty())
        assertTrue(catalog.forSource(native.copy(serviceUrl="https://other.example/api/")).isEmpty())
        assertTrue(catalog.forSource(native.copy(integration="",url="https://example.org/own")).isEmpty())
        for (ref in listOf(Broadcast(provider="beIN US",channelName=native.name),
            Broadcast(provider="beIN",channelName=native.name,sourceId="custom"), Broadcast(provider="beIN",channelName="https://example.org/watch"))) {
            assertTrue(catalog.forEvent(event(ref),emptyList()).isEmpty())
        }
        assertTrue(catalog.forEvent(event(Broadcast(provider="beIN",channelName=native.name)).copy(demo=true),listOf(native)).isEmpty())
    }
}
