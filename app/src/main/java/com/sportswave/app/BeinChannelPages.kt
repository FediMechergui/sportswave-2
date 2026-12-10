package com.sportswave.app

import android.content.Context
import org.json.JSONArray

data class BeinChannelPage(val id: String, val label: String, val url: String, val provider: String)

/** Channel pages are supplied by the packaged registry and opened in the device browser. */
class BeinChannelPages private constructor(val pages: List<BeinChannelPage>) {
    companion object {
        fun load(context: Context): BeinChannelPages = context.assets.open("bein-web-channels.json")
            .bufferedReader().use { parse(JSONArray(it.readText())) }

        internal fun parse(rows: JSONArray): BeinChannelPages {
            val pages = (0 until rows.length()).map { i ->
                val row = rows.getJSONObject(i)
                BeinChannelPage(row.getString("id"), row.getString("label"), row.getString("url"), row.getString("provider"))
            }
            require(pages.all { it.id.isNotBlank() && it.label.isNotBlank() && it.provider.isNotBlank() && Catalog.validUrl(it.url) })
            require(pages.distinctBy { it.id }.size == pages.size)
            return BeinChannelPages(pages)
        }
    }

    private val standardId = Regex("[a-z0-9-]+-bein-([1-9]|news)")
    private val channelName = Regex("(?:beIN\\s+SPORTS|بي\\s*(?:إن|ان)\\s*سبورتس?|بين\\s*سبورتس?)\\s*([1-9١-٩])(?:\\s+(?:HD|SD|1080p|720p|360p|244p))?", RegexOption.IGNORE_CASE)
    private val sportsPackage = Regex("beIN SPORTS(?:\\s*\\(\\d+[pP]\\))?", RegexOption.IGNORE_CASE)

    private fun channelKey(name: String): String? {
        val label = name.trim()
        if (label.equals("beIN News", true) || label.equals("beIN SPORTS News", true)) return "news"
        val digit = channelName.matchEntire(label)?.groupValues?.get(1)?.single() ?: return null
        return digit.digitToInt().toString()
    }

    private fun nativeChannelKey(source: Source): String? {
        if (source.integration != "yacine" || !source.provider.equals("beIN", true) ||
            !sportsPackage.matches(source.catalogCategory) ||
            YacineApi.canonicalEndpoint(source.serviceUrl.ifBlank { YacineApi.DEFAULT_ENDPOINT }) != YacineApi.DEFAULT_ENDPOINT) return null
        return channelKey(source.name)
    }

    private fun matchingPages(keys: Set<String>): List<BeinChannelPage> = pages.filter {
        standardId.matchEntire(it.id)?.groupValues?.get(1) in keys
    }

    fun forSource(source: Source): List<BeinChannelPage> =
        nativeChannelKey(source)?.let { matchingPages(setOf(it)) }.orEmpty()

    fun forEvent(event: Event, sources: List<Source>): List<BeinChannelPage> {
        if (event.demo) return emptyList()
        val keys = sources.mapNotNullTo(mutableSetOf(), ::nativeChannelKey)
        event.broadcasts.filter { it.sourceId.isBlank() && it.channelId.isBlank() &&
            (it.provider.equals("beIN", true) || (it.provider.isBlank() && it.channelName.equals("beIN SPORTS News", true)))
        }.mapNotNullTo(keys) { channelKey(it.channelName) }
        return if (keys.isEmpty()) emptyList() else matchingPages(keys)
    }
}
