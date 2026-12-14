package com.onlyjerk

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.VPNStatus
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.base64Decode
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Element

class OnlyjerkProvider : MainAPI() {
    override var mainUrl = "https://onlyjerk.net"
    override var name = "Onlyjerk"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.NSFW)
    override val vpnStatus = VPNStatus.MightBeNeeded

    override val mainPage = mainPageOf(
        "/videos" to "Latest",
        "/featured" to "Featured",
        "/trending" to "Trending",
        "/onlyfans" to "Onlyfans",
        "/camwhores" to "Camwhores",
        "/fansly" to "Fansly",
        "/manyvids" to "Manyvids",
        "/porn" to "Porn",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get("$mainUrl${request.data}/page/$page/").document
        val home = document.select("div.tdb-block-inner > div.td-cpt-post").mapNotNull { it.toSearchResult() }

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = home,
                isHorizontalImages = true
            ),
            hasNext = home.isNotEmpty()
        )
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val title = this.select("a").attr("title")
        val href = this.select("a").attr("href")
        if (title.isBlank() || href.isBlank()) return null
        // Detail-page cards quote the URL (url('…')), home cards don't;
        // strip surrounding quotes or the poster URL is invalid.
        val posterUrl = this.select("a > span").attr("style")
            .substringAfter("url(", "").substringBefore(")")
            .trim().trim('\'', '"')
            .takeIf { it.startsWith("http") }

        return newMovieSearchResponse(title, href, TvType.NSFW) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val document = app.get("$mainUrl/page/$page/?s=$query").document
        val results = document.select("div.tdb-block-inner > div.td-cpt-post").mapNotNull { it.toSearchResult() }
        val hasNext = results.isNotEmpty()
        return newSearchResponseList(results, hasNext)
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document

        // og:title carries a " - Onlyjerk" suffix on detail pages.
        val title = document.select("meta[property=og:title]").attr("content")
            .replace(Regex("""\s*-\s*Onlyjerk\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val poster = document.select("meta[property='og:image']").attr("content")

        // No real per-video description exists on the site: og:description
        // is generic boilerplate and the ld+json description just repeats
        // the title. Keep plot empty. (No runtime is published either,
        // so duration stays unset.)

        // Card modules on detail pages (related-by-tag + random tabs)
        // share the home card markup.
        val recommendations = document.select("div.td-cpt-post")
            .mapNotNull { it.toSearchResult() }
            .filter { it.url != url }
            .distinctBy { it.url }
            .take(12)

        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = poster
            this.plot = ""
            this.recommendations = recommendations
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val document = app.get(data).document

        // The site now lazy-hides embeds: src/data-litespeed-src are
        // "about:blank" and the real embed URL is base64 in data-enc
        // (vidara.to / voe.sx / bysekoze.com / streamtape.com /
        // luplaylu.com). Read data-enc first, then legacy attributes.
        // Hosts without an extractor (bysekoze SPA) simply no-op in
        // loadExtractor; the other mirrors resolve via upstream extractors.
        val embeds = linkedSetOf<String>()

        fun Element.embedCandidates(): List<String> = buildList {
            attr("data-enc").trim().takeIf { it.isNotBlank() }?.let { enc ->
                runCatching { base64Decode(enc).trim() }.getOrNull()?.let(::add)
            }
            add(attr("data-src"))
            add(attr("data-litespeed-src"))
            add(attr("src"))
        }

        document.select(".player-wrap > iframe, .tabcontent > iframe").forEach { iframe ->
            iframe.embedCandidates()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http") }
                ?.let(embeds::add)
        }

        // Legacy server buttons (pre data-enc markup): onclick holds the
        // embed URL in single quotes. Guarded, harmless when absent.
        document.select(".button_choice_server").forEach { button ->
            button.attr("onclick")
                .substringAfter("'").substringBefore("'").trim()
                .takeIf { it.startsWith("http") }
                ?.let(embeds::add)
        }

        var found = false
        for (embed in embeds) {
            runCatching {
                loadExtractor(embed, data, subtitleCallback) {
                    found = true
                    callback(it)
                }
            }
        }
        return found
    }
}
