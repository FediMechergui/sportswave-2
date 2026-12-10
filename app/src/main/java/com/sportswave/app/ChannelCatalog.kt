package com.sportswave.app

object ChannelCatalog {
    fun isSports(source: Source): Boolean = Regex("(?i)(sports?|alkass|الكأس|الكاس|رياضي|arryadia|arriyadia|eurosport|bein.*sports|racing|\\bssc\\b|\\byas\\b)").containsMatchIn(source.name+" "+source.catalogCategory)
    private fun quality(source: Source): Int = when {
        source.catalogCategory.contains("720P",true) -> 0
        source.provider.equals("Alkass",true) -> 1
        source.catalogCategory.contains("1080P",true) -> 2
        source.catalogCategory.contains("360P",true) -> 4
        source.catalogCategory.contains("244P",true) -> 5
        else -> 3
    }
    fun sorted(sources: List<Source>): List<Source> = sources.distinctBy { it.id }.sortedWith(compareBy<Source> { if(isSports(it)) 0 else 1 }.thenBy { quality(it) })
    private fun identity(source: Source) = source.provider.lowercase()+":"+source.name.lowercase().replace(Regex("\\b(1080p|720p|360p|244p|fhd|hd|sd)\\b"),"").filter { it.isLetterOrDigit() }
    fun unique(sources: List<Source>): List<Source> = sorted(sources).distinctBy { identity(it) }
    fun alternatives(source: Source, sources: List<Source>): List<Source> {
        if (source.integration != "yacine") return emptyList()
        val endpoint = YacineApi.canonicalEndpoint(source.serviceUrl.ifBlank { YacineApi.DEFAULT_ENDPOINT })
        return sorted(sources.filter {
            it.integration == "yacine" && identity(it) == identity(source) &&
                YacineApi.canonicalEndpoint(it.serviceUrl.ifBlank { YacineApi.DEFAULT_ENDPOINT }) == endpoint
        })
    }

    /** The caller supplies this event's assigned broadcasts, or this channel's quality variants. */
    fun nextAlternative(source: Source, sources: List<Source>, attempted: Set<String>, eventPlayback: Boolean = false): Source? {
        val remaining = sources.filter { it.id != source.id && it.id !in attempted && it.integration != "web" && !it.demo }
        return alternatives(source, remaining).firstOrNull() ?: remaining.firstOrNull().takeIf { eventPlayback }
    }
}
