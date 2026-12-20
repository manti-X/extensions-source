package eu.kanade.tachiyomi.extension.en.artlapsa

import eu.kanade.tachiyomi.multisrc.keyoapp.Keyoapp
import eu.kanade.tachiyomi.multisrc.keyoapp.SelectFilter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.getUrlWithoutDomain
import keiyoushi.utils.asJsoup
import keiyoushi.utils.parseAs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
abstract class ArtLapsa : Keyoapp() {
    override suspend fun getLatestMangaList(page: Int) = latestUpdatesParse(client.get("$baseUrl/latest?page=$page", Fetch.DOCUMENT).asJsoup())

    override fun latestUpdatesSelector() = "[wire:key^=latest-series]"

    override fun latestUpdatesNextPageSelector() = "a[href*='?page=']"

    override fun searchUrlBuilder(query: String, page: Int) = "$baseUrl/search".toHttpUrl().newBuilder().apply {
        if (page > 1) addQueryParameter("page", page.toString())
        if (query.isNotBlank()) addQueryParameter("title", query.take(100))
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = searchUrlBuilder(query, page).apply {
            filters.filterIsInstance<SelectFilter>().forEach { it.addToUri(this) }
        }.build()
        return parseSearchManga(client.get(url, Fetch.DOCUMENT))
    }

    override fun searchMangaSelector() = "main#main-content [wire:key*='serie']"

    override fun parseSearchManga(response: Response): MangasPage {
        val entries = response.asJsoup().select(searchMangaSelector())
        val mangas = entries.filterNot { it.isNovel() }.map(::popularMangaFromElement)
        return MangasPage(mangas, hasNextPage = entries.size >= 20)
    }

    override val altNameSelector = "details[data-testid=series-other-names] li.select-all"
    override val statusSelector = "a[aria-label=Status]"
    override val typeSelector = "a[aria-label=Type]"
    override val genreSelector = "div:has(>h1) a[href*='/genres/']"
    override val authorSelector = "dt:contains(Author) + dd"
    override val artistSelector = "dt:contains(Artist) + dd"
    override val dateSelector = "div.text-xs"

    override fun chapterFromElement(element: Element) = SChapter(
        url = getUrlWithoutDomain(element.selectFirst("a[href]")!!.absUrl("href")),
        name = element.selectFirst(".text-sm")!!.text(),
        dateUpload = element.selectFirst(dateSelector)?.text()?.parseDate() ?: 0L,
        thumbnail = element.selectFirst("img[class*=aspect-]")?.absUrl("src")?.ifEmpty { null }
            ?.let { SChapter.Thumbnail(it, 4.0 / 3) },
    )

    override suspend fun requestGeneres() = client.get("$baseUrl/search", Fetch.DOCUMENT)

    override fun parseGenres(document: Document) = document.select("[wire:model.live=genre] option[value~=.]").associate {
        it.text() to it.attr("value")
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val genres = data?.parseAs<Map<String, String>>().orEmpty()
        return FilterList(
            listOfNotNull(
                SelectFilter("Sort by", "sort", SORTS),
                SelectFilter("Status", "status", STATUSES),
                SelectFilter("Type", "type", TYPES),
                genres.takeIf { it.isNotEmpty() }?.let { SelectFilter("Genre", "genre", listOf("All" to "") + it.toList()) },
            ),
        )
    }

    override fun Element.getImageUrl(selector: String): String? = selectFirst("img[alt$=' cover']")?.absUrl("src")?.ifEmpty { null }

    override fun pageListParse(document: Document): List<Page> {
        val graph = document.selectFirst("script[type=\"application/ld+json\"]")!!.data().parseAs<GraphLD>().graph
        val data = graph.first { it["@type"]?.jsonPrimitive?.content == "ComicIssue" }.parseAs<ChapterLD>()
        val chapterID = data.url.substringAfterLast('/')
        val seriesID = data.isPartOf.url.substringAfterLast('/')
        val thumbnailUrl = graph.first { it["@id"]?.jsonPrimitive?.content == data.image.id }
            .parseAs<ImageLD>().url.toHttpUrl()
        val imageBaseUrl = if ("revisions" in thumbnailUrl.pathSegments) {
            thumbnailUrl.newBuilder().removePathSegment(thumbnailUrl.pathSize - 1).build().toString()
        } else {
            "$baseUrl/storage/series/webtoon/$seriesID/chapters/$chapterID"
        }

        return (1..data.numberOfPages).mapIndexed { i, page ->
            Page(
                i,
                url = document.location(),
                imageUrl = "$imageBaseUrl/${page.toString().padStart(3, '0')}.jpg",
            )
        }
    }

    companion object {
        private val SORTS = listOf(
            "Default" to "",
            "Latest" to "latest",
            "Oldest" to "oldest",
            "Popular" to "popular",
            "Most Viewed" to "most_viewed",
            "Most Rated" to "most_rated",
        )

        private val STATUSES = listOf(
            "All" to "",
            "Ongoing" to "ongoing",
            "Completed" to "completed",
            "Dropped" to "droped",
            "On Hold" to "onhold",
            "Soon" to "soon",
        )

        private val TYPES = listOf(
            "All" to "",
            "Manhwa" to "manhwa",
            "Manhua" to "manhua",
            "Manga" to "manga",
            "Comic" to "comic",
            "Anthology" to "anthology",
        )
    }
}

@Serializable
internal class GraphLD(
    @SerialName("@graph") val graph: List<JsonObject>,
)

@Serializable
internal class ChapterLD(
    val isPartOf: SeriesLD,
    val numberOfPages: Int,
    val url: String,
    val image: RefLD,
)

@Serializable
internal class RefLD(
    @SerialName("@id") val id: String,
)

@Serializable
internal class ImageLD(
    val url: String,
)

@Serializable
internal class SeriesLD(
    val url: String,
)
