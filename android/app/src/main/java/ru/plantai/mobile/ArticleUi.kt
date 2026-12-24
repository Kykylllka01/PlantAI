package ru.plantai.mobile

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.net.URI

internal data class Article(
    val title: String, val publisher: String, val host: String, val summary: String,
    val url: String, val russian: Boolean,
)

private val numericReference = Regex("""\s*\[\s*(?:S?\d{1,2})(?:\s*[,–-]\s*S?\d{1,2})*\s*]""")
internal fun withoutMarkers(text: String) = text.replace(numericReference, "").trim()

// Older servers only sent the original title and the numbers linking paragraphs to it.
internal fun articlesFor(answer: JSONObject, plantName: String): List<Article> {
    val sources = answer.objects("sources")
    val sections = answer.objects("sections")
    return sources.mapNotNull { source ->
        val url = source.optString("url").trim()
        val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
        if (uri.scheme != "https" || uri.host == null || uri.userInfo != null ||
            uri.port !in listOf(-1, 443)) return@mapNotNull null
        val host = uri.host.removePrefix("www.")
        val number = source.optInt("number")
        val related = sections.filter { section ->
            val ids = section.optJSONArray("citations")
            sources.size == 1 || (0 until (ids?.length() ?: 0)).any { ids?.optInt(it) == number }
        }
        val text = related.joinToString(" ") { withoutMarkers(it.optString("text")) }
        val summary = source.optString("summaryRu").ifBlank { text }
        val original = source.optString("title").substringBefore(" | ").trim()
        val title = source.optString("titleRu").ifBlank {
            if (original.any { it in 'А'..'я' }) original
            else "Уход за растением «$plantName»"
        }
        Article(withoutMarkers(title), source.optString("publisher").ifBlank { host }, host,
            withoutMarkers(summary), url, source.optString("language") == "ru" || host.endsWith(".ru"))
    }.distinctBy { it.url }
}

@Composable
internal fun ArticlesSheet(articles: List<Article>, close: () -> Unit) {
    GardenSheet(close) {
        SheetTitle("Источники (" + articles.size + ")", close)
        articles.forEach { article ->
            key(article.url) { ArticleCard(article) }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun ArticleCard(article: Article) {
    val handler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    var notice by remember { mutableStateOf("") }

    fun open(url: String) {
        notice = ""
        try { handler.openUri(url) } catch (_: RuntimeException) {
            notice = "Не удалось открыть браузер. Скопируйте ссылку на оригинал."
        }
    }

    SheetCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(38.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
                Icon(PlantIcons.Book, null, Modifier.size(21.dp), tint = colors.primary)
            }
            Column(Modifier.weight(1f)) {
                Text(article.publisher, style = MaterialTheme.typography.titleSmall)
                if (article.publisher != article.host) Muted(article.host, small = true)
            }
            IconAction(PlantIcons.Copy, "Скопировать ссылку") {
                clipboard.setText(AnnotatedString(article.url))
                notice = "Ссылка скопирована"
            }
        }
        if (notice.isNotBlank()) Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium)
        Text(article.title, style = MaterialTheme.typography.titleLarge)
        if (article.summary.isNotBlank()) Muted(article.summary)
        if (!article.russian) {
            Muted("Перевод страницы откроется в Google Переводчике.", small = true)
            PrimaryAction("Читать на русском", true, {
                val translated = Uri.parse("https://translate.google.com/translate").buildUpon()
                    .appendQueryParameter("sl", "auto").appendQueryParameter("tl", "ru")
                    .appendQueryParameter("u", article.url).build()
                open(translated.toString())
            }, PlantIcons.Open)
            SecondaryAction("Открыть оригинал", true, { open(article.url) }, PlantIcons.Open)
        } else {
            PrimaryAction("Открыть оригинал", true, { open(article.url) }, PlantIcons.Open)
        }
    }
}
