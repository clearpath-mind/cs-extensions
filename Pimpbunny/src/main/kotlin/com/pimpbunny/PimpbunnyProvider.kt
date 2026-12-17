// Ported from Kraptor123/Cs-GizliKeyif Pimpbunny (by ByAyzen).

package com.pimpbunny

import com.lagradost.api.Log
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import kotlinx.coroutines.delay
import org.jsoup.nodes.Document
import org.jsoup.select.Elements

class PimpbunnyProvider : MainAPI() {
    override var mainUrl = "https://pimpbunny.com"
    override var name = "Pimpbunny"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.NSFW)
    override val vpnStatus = VPNStatus.MightBeNeeded

    private val tag             = "pimpbunny"
    private val cloudflareKiller = BunnyShieldKiller()

    // Bunny Shield, sadece UA+Referer ile gelen gorsel isteklerini 403'luyor; tarayici gibi basliklar gerekiyor.
    private val imageHeaders = mapOf(
        "User-Agent" to BunnyShieldKiller.USER_AGENT,
        "Referer" to "$mainUrl/",
        "Accept" to "image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Sec-Fetch-Dest" to "image",
        "Sec-Fetch-Mode" to "no-cors",
        "Sec-Fetch-Site" to "same-origin"
    )

    override val mainPage = mainPageOf(
        MainPageData(data = "${mainUrl}/videos",             name = "Newest Videos",   horizontalImages = true),
        MainPageData(data = "${mainUrl}/",                   name = "Featured Videos", horizontalImages = true),
        MainPageData(data = "${mainUrl}/onlyfans-creators/", name = "Top Models",      horizontalImages = false)
    )

    private fun isBusyPage(html: String): Boolean = html.contains("site is very busy right now")

    // The busy page appears intermittently (also mid-pagination); one
    // retry was not enough on device, so allow up to 3 attempts total.
    private suspend fun fetchDocument(url: String): Document {
        var document = app.get(
            url = url,
            interceptor = cloudflareKiller,
            headers = mapOf("Referer" to "$mainUrl/")
        ).document
        var attempt = 0
        while (isBusyPage(document.html()) && attempt < 2) {
            attempt++
            Log.d(tag, "busy page, retrying ($attempt): $url")
            delay(12_000L)
            document = app.get(
                url = url,
                interceptor = cloudflareKiller,
                headers = mapOf("Referer" to "$mainUrl/")
            ).document
        }
        return document
    }

    private suspend fun fetchText(url: String): String {
        var text = app.get(url, interceptor = cloudflareKiller).text
        var attempt = 0
        while (isBusyPage(text) && attempt < 2) {
            attempt++
            Log.d(tag, "busy page, retrying ($attempt): $url")
            delay(12_000L)
            text = app.get(url, interceptor = cloudflareKiller).text
        }
        return text
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) {
            request.data
        } else {
            "${request.data.removeSuffix("/")}/$page/"
        }

        val document = fetchDocument(url)

        // Keyed on the URL, not the display name (the row is a popularity
        // ranking, hence "Top Models", not a recency listing).
        val isModel = request.data.contains("/onlyfans-creators/")
        // The old per-section container IDs no longer exist after the site
        // redesign. Featured Videos is scoped by its heading so the other
        // homepage sections (being watched, comments, models) stay out;
        // the listing pages are single-section, so .col alone is correct.
        val cards = if (request.name == "Featured Videos") {
            val section = document.sectionCards("Featured Videos")
            if (section.isNotEmpty()) section else document.select(".col")
        } else {
            document.select(".col")
        }
        val home = cards.mapNotNull {
            it.toSearchResult(isModel)
        }.distinctBy { it.url }

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = home,
                isHorizontalImages = !isModel
            ),
            hasNext = home.isNotEmpty()
        )
    }

    // attr() eksik ozellikte "" doner (null degil), bu yuzden ?: zinciri calismaz; ilk dolu olani sec.
    private fun pickImage(img: Element?): String? = rawPickImage(img)
        // Android 11 AVIF cozemiyor; ?format=avif&quality=100 kalkinca duz .jpg gelir.
        ?.replace(Regex("[?&]format=avif(&quality=\\d+)?"), "")

    private fun rawPickImage(img: Element?): String? {
        if (img == null) return null
        for (a in listOf("data-original", "data-src", "data-webp", "data-lazy-src", "data-thumb", "src")) {
            val v = img.attr(a).trim()
            if (v.isNotEmpty() && !v.startsWith("data:")) return v
        }
        return listOf("data-srcset", "srcset").map { img.attr(it).trim() }.firstOrNull { it.isNotEmpty() }
            ?.substringBefore(",")?.trim()?.substringBefore(" ")?.takeIf { it.isNotEmpty() && !it.startsWith("data:") }
    }

    // "qualtiy" is the site's own (misspelled) class name; keep it verbatim.
    private fun Element.isAdCard(): Boolean =
        hasClass("item--adv-thumb") || hasClass("js-adv-thumb-item") ||
            hasClass("is-adv-randomized") || selectFirst("div.qualtiy:contains(AD)") != null

    // After the redesign the hashed container/card classes changed, but the
    // URL shapes (/videos/<slug>/, /onlyfans-creators/<slug>/), .col card
    // wrappers and .text-truncate titles remained. Parse cards by href.
    private fun slugSegments(href: String): List<String> =
        href.removePrefix(mainUrl).substringBefore("?").split("/").filter { it.isNotEmpty() }

    private fun isVideoHref(href: String): Boolean =
        slugSegments(href).let { it.size >= 2 && it[0] == "videos" }

    private fun isModelHref(href: String): Boolean =
        slugSegments(href).let {
            it.size >= 2 && (it[0] == "onlyfans-creators" || it[0] == "onlyfans-models" || it[0] == "models")
        }

    // og:title comes suffixed ("<Title> | PimpBunny"); model pages append
    // ranking info ("<Name> OnlyFans Leaks | 300 Videos | PimpBunny" or
    // "<Name> Porn | 94 Videos | PimpBunny"). Strip both tails.
    private fun cleanTitle(raw: String?): String? {
        var t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        t = t.removeSuffix(" | PimpBunny").trim()
        t = Regex("""\s+(OnlyFans Leaks|Porn)\s*\|\s*\d+\s*Videos.*$""").replace(t, "").trim()
        return t.takeIf { it.isNotEmpty() }
    }

    /** Cards (.col) in the section introduced by a heading with the given text. */
    private fun Document.sectionCards(vararg headings: String): Elements {
        for (text in headings) {
            // Headings are h-tags on listing pages, but the similar-videos
            // section is introduced by a <button> tab ("Similar Videos").
            val heading = selectFirst("h1:contains($text), h2:contains($text), h3:contains($text), button:contains($text)")
                ?: continue
            // Sections are siblings inside one container, so stop at the
            // first following sibling that actually contains cards (skips
            // ad boxes) instead of sweeping in every later section. The
            // parent pass covers headings wrapped in their own box.
            for (basis in listOfNotNull(heading, heading.parent(), heading.parent()?.parent())) {
                val section = basis.nextElementSiblings()
                    .firstOrNull { it.select(".col").isNotEmpty() }
                val siblingCards = section?.select(".col") ?: Elements()
                if (siblingCards.isNotEmpty()) return siblingCards
            }
        }
        return Elements()
    }

    // Verified models carry a badge inside the widget name element
    // ("<Name> Verified"); the actor widget should show the bare name.
    private fun cleanActorName(raw: String?): String? {
        val cleaned = raw?.trim()
            ?.replace(Regex("""\s+Verified$""", RegexOption.IGNORE_CASE), "")
            ?.trim()
        return cleaned?.takeIf { it.isNotEmpty() }
    }

    private fun Element.cardTitle(): String? {
        val truncate = selectFirst(".text-truncate")
        truncate?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        truncate?.attr("title")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        selectFirst(".ui-card-title__igirYJ")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun Element.toSearchResult(isModel: Boolean = true): SearchResponse? {
        if (isAdCard()) return null
        val anchor = selectFirst(
            "a[href*=\"/videos/\"], a[href*=\"/onlyfans-creators/\"], a[href*=\"/onlyfans-models/\"], a[href*=\"/models/\"]"
        ) ?: return null
        val href = fixUrlNull(anchor.attr("href")?.trim()) ?: return null
        val modelHref = isModelHref(href)
        if (!modelHref && !isVideoHref(href)) return null

        val title = cardTitle() ?: return null
        val posterUrl = fixUrlNull(pickImage(selectFirst("img")))

        return if (isModel || modelHref) {
            newTvSeriesSearchResponse(title, href, TvType.NSFW) {
                this.posterUrl = posterUrl
                this.posterHeaders = imageHeaders
            }
        } else {
            newMovieSearchResponse(title, href, TvType.NSFW) {
                this.posterUrl = posterUrl
                this.posterHeaders = imageHeaders
            }
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val q = java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        // Search paginates via ?videos_page=<n>; /<n>/ paths 404.
        val searchUrl = if (page <= 1) "$mainUrl/search/$q/" else "$mainUrl/search/$q/?videos_page=$page"
        val document = fetchDocument(searchUrl)
        val results = document.select(".col").mapNotNull {
            it.toSearchResult(isModel = false)
        }.distinctBy { it.url }

        return newSearchResponseList(results, hasNext = results.isNotEmpty())
    }

    override suspend fun quickSearch(query: String): List<SearchResponse>? = search(query, 1).items

    override suspend fun load(url: String): LoadResponse? {
        Log.d(tag, "Load url: $url")
        val document = fetchDocument(url)
        if (isBusyPage(document.html())) return null

        // Series pages: the <h1> is the bare model name, while og:title
        // carries the ranking tail (cleaned below as a fallback). Video
        // pages have no <h1>; og:title is the title source there.
        val seriesPage = url.contains("/onlyfans-creators/") || url.contains("/onlyfans-models/") ||
            url.contains("/models/") || url.contains("/categories/")
        val ogTitle = document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
        val legacyTitle = document.selectFirst("div.pages-view-video-video-text__wO4wIS, div.pages-view-video-video-title__9lYVyi")?.text()?.trim()
        val h1Title = document.selectFirst("h1:not(:contains(This site is for adults only))")?.text()?.trim()
        val rawTitle = if (seriesPage) {
            h1Title ?: ogTitle ?: legacyTitle
        } else {
            ogTitle ?: legacyTitle ?: h1Title
        }
        val title = cleanTitle(rawTitle) ?: return null

        // og:description is never a real description on this site: generic
        // boilerplate on model pages, a title paraphrase on video pages.
        // Model pages carry a real bio in an ExpandingText island instead;
        // video pages use their on-page description element below.
        val modelPage = url.contains("/onlyfans-creators/") || url.contains("/onlyfans-models/") ||
            url.contains("/models/")
        val modelBio = if (modelPage) {
            document.selectFirst("astro-island[component-export=\"ExpandingText\"]")
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
        } else null

        // Video pages: some carry a real on-page description element
        // (it duplicates og:description); show it when present. Ad cards
        // also use _description_ classes with "Free OnlyFans" text, hence
        // the exclusion. Pages without one get no plot (see above).
        val videoDescription = if (!seriesPage) {
            document.select("[class*=\"_description_\"]")
                .map { it.text().trim() }
                .filter { it.isNotEmpty() && !it.equals("Free OnlyFans", ignoreCase = true) }
                .maxByOrNull { it.length }
        } else null

        val mainPoster = fixUrlNull(document.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: fixUrlNull(document.selectFirst("div.pages-view-video-player-wrapper__8D_N_ img, div.blocks-model-view-thumbnail__z5_Ral img")?.attr("data-original"))
            ?: fixUrlNull(document.selectFirst("div.pages-view-video-player-wrapper__8D_N_ img, div.blocks-model-view-thumbnail__z5_Ral img")?.attr("src"))

        // The video:duration meta is in seconds; LoadResponse.duration is
        // in minutes, so convert (nearest minute) instead of assigning raw.
        val durationSeconds = document.selectFirst("meta[property=video:duration]")?.attr("content")?.toIntOrNull()
        val duration = durationSeconds?.let { (it + 30) / 60 }
            ?: getDurationFromString(document.selectFirst("div.fp-time-duration, span.pages-view-video-views___bmCJD")?.text())

        val year = document.selectFirst("meta[property=video:release_date]")?.attr("content")?.let {
            Regex("\\d{4}").find(it)?.value?.toIntOrNull()
        } ?: document.selectFirst("div.pages-view-video-video-info__re_sY")?.text()?.let {
            Regex("\\d{4}").find(it)?.value?.toIntOrNull()
        }

        val metaTags = document.select("meta[property=video:tag]").map { it.attr("content").trim() }
        // Model pages have no video:tag metas; their categories live in the
        // SidebarCategoryList island's props ("name":[0,"..."] entries).
        // The rendered links are client-side only, so parse the props.
        val modelTags = if (modelPage) {
            val props = document.selectFirst("astro-island[component-export=\"SidebarCategoryList\"]")
                ?.attr("props").orEmpty()
            Regex("\"name\":\\[0,\"([^\"]+)\"").findAll(props).map { it.groupValues[1] }.toList()
        } else emptyList()
        val legacyTags = document
            .select("ul.pages-view-video-categories__OWVJKQ li a, ul.includes-list-categories-wrapper__NTP3e_ li a, ul.pages-view-video-tags__EjO14g li a")
            .map { it.text().trim() }
        val tags = metaTags.ifEmpty { modelTags }.ifEmpty { legacyTags }
            .filter { it.isNotEmpty() && !it.equals("Categories", ignoreCase = true) && !it.equals("Tags", ignoreCase = true) }
            .distinct()

        // Model widget on video pages: thumbnail card(s) for the featured
        // model(s) (anchors carrying a _thumbnail_ class, with a _name_
        // element and avatar img in the card). Legacy selectors below are
        // the pre-redesign markup, kept as fallback.
        val widgetActors = if (!seriesPage) {
            document.select("a[class*=\"_thumbnail_\"]").mapNotNull { anchor ->
                val href = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
                if (!isModelHref(href)) return@mapNotNull null
                val card = anchor.parents().take(3).firstOrNull { it.selectFirst("img") != null }
                    ?: anchor.parent()
                // Prefer the avatar alt (never contains the Verified
                // badge); fall back to the _name_ element text, cleaned.
                val actorName = cleanActorName(
                    card?.selectFirst("img")?.attr("alt")
                        ?: card?.selectFirst("[class*=\"_name_\"]")?.text()
                ) ?: return@mapNotNull null
                Actor(actorName, fixUrlNull(pickImage(card?.selectFirst("img"))))
            }.distinctBy { it.name }
        } else emptyList()

        val legacyActors = document.select("ul.pages-view-video-models__OeBRr0 li, div.blocks-model-view-title__7xX3ZF").mapNotNull {
            val name = cleanActorName(it.selectFirst("div.pages-view-video-model-title__jPOPZM a, h1, a")?.text()) ?: return@mapNotNull null
            if (name.equals("Models", ignoreCase = true) || name.isEmpty()) return@mapNotNull null
            val imgElement = it.selectFirst("img")
            val image = fixUrlNull(imgElement?.attr("data-original")?.ifEmpty { null } ?: imgElement?.attr("src"))
            Actor(name, image)
        }.ifEmpty {
            Regex("""video_models:\s*['"]([^'"]+)['"]""").find(document.html())?.groupValues?.get(1)?.split(",")?.mapNotNull {
                val n = it.trim()
                if (n.isNotEmpty()) Actor(n) else null
            } ?: emptyList()
        }.distinct()
        val actors = widgetActors.ifEmpty { legacyActors }

        // Similar-videos section only: a catch-all card selector would
        // recommend every card on the page (including this video itself).
        // Related items are videos, not models, hence isModel = false.
        // The old container ID is gone in the redesign; heading-scoped
        // section first, legacy ID (with new .col cards) as fallback.
        val similarCards = document.sectionCards("Similar Videos", "Related Videos", "Similar", "More Videos")
        val recommendationCards = if (similarCards.isNotEmpty()) {
            similarCards
        } else {
            document.select("#list_videos_similar_videos_items .col")
        }
        val recommendations = recommendationCards
            .mapNotNull { it.toSearchResult(isModel = false) }
            .filter { it.url != url }
            .distinctBy { it.url }

        // Category pages enter the series branch too, but have no
        // model-list container; their listing cards are used as episodes below.
        val isSeries = url.contains("/onlyfans-creators/") || url.contains("/onlyfans-models/") ||
            url.contains("/models/") || url.contains("/categories/")

        return if (isSeries) {
            val episodes = mutableListOf<Episode>()
            // Pagination is now exposed as <url>/<n>/ links (the old
            // pagination classes are gone); old selector kept as fallback.
            val pagePrefix = "${url.removeSuffix("/")}/"
            val lastPage = document.select("a[href]").mapNotNull { a ->
                val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
                if (!href.startsWith(pagePrefix)) return@mapNotNull null
                href.removePrefix(pagePrefix).substringBefore("/").trim().toIntOrNull()
            }.maxOrNull()
                ?: document.select("ul.includes-pagination-list__0cyzaJ li a").mapNotNull {
                    it.text().trim().toIntOrNull()
                }.maxOrNull()
                ?: 1

            // Episodes are the listing's /videos/<slug>/ anchors; name and
            // poster come from the enclosing .col card. This covers model
            // pages and category listings alike. The slug check drops nav
            // links to the bare /videos/ section.
            fun episodesFrom(pageDoc: Document): List<Episode> {
                val pageEpisodes = mutableListOf<Episode>()
                pageDoc.select("a[href*=\"/videos/\"]").forEach { anchor ->
                    val epHref = fixUrlNull(anchor.attr("href")) ?: return@forEach
                    if (!isVideoHref(epHref)) return@forEach
                    val card = anchor.parents().firstOrNull { it.hasClass("col") } ?: anchor.parent()
                    pageEpisodes.add(newEpisode(epHref) {
                        this.name = card?.cardTitle()
                        this.posterUrl = fixUrlNull(pickImage(card?.selectFirst("img")))
                    })
                }
                return pageEpisodes
            }

            // All parsed pages (no artificial cap: Ella Alexandra is 4
            // pages / 117 videos). A busy page mid-pagination yields no
            // anchors, so retry such a page once before giving up on the
            // remaining pages instead of truncating the episode list.
            for (i in 1..lastPage) {
                val pageUrl = if (i == 1) url else "${url.removeSuffix("/")}/$i/"
                var pageEpisodes = episodesFrom(if (i == 1) document else fetchDocument(pageUrl))
                if (pageEpisodes.isEmpty() && i > 1) {
                    pageEpisodes = episodesFrom(fetchDocument(pageUrl))
                }
                if (pageEpisodes.isEmpty()) break
                episodes.addAll(pageEpisodes)
            }

            newTvSeriesLoadResponse(title, url, TvType.NSFW, episodes.distinctBy { it.data }) {
                this.posterUrl = mainPoster ?: actors.firstOrNull()?.image
                this.posterHeaders = imageHeaders
                this.plot = modelBio
                this.tags = tags
                this.duration = duration
                this.year = year
                this.recommendations = recommendations
                addActors(actors)
            }
        } else {
            newMovieLoadResponse(title, url, TvType.NSFW, url) {
                this.posterUrl = mainPoster ?: actors.firstOrNull()?.image
                this.posterHeaders = imageHeaders
                // On-page description element when the site provides one;
                // otherwise no plot rather than the og title paraphrase /
                // generic promo text (see modelBio above).
                this.plot = videoDescription
                this.duration = duration
                this.year = year
                this.tags = tags
                this.recommendations = recommendations
                addActors(actors)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.d(tag, "loadLinks data = $data")
        val response = fetchText(data)
        return KtPlayerExtractor.getLinks(
            sourceName         = name,
            mainUrl            = mainUrl,
            pageUrl            = data,
            pageHtml           = response,
            cookieHeaders      = cloudflareKiller.mediaHeaders(data),
            callback           = callback
        )
    }
}