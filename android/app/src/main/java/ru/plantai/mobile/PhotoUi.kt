package ru.plantai.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private enum class PhotoPage { Capture, Clarify, Result, Catalog, Setup, Symptoms }

private const val PHOTO_LONG_SIDE = 1280
private const val PHOTO_JPEG_LIMIT = 640 * 1024
private const val PHOTO_CLARIFICATION_LIMIT = 2
private val catalogCategories = linkedMapOf(
    "flowering" to "Цветущие",
    "foliage" to "Декоративно-лиственные",
    "trailing" to "Вьющиеся и ампельные",
    "large" to "Пальмы и крупномеры",
    "succulent" to "Кактусы и суккуленты",
    "fern" to "Папоротники",
    "citrus" to "Цитрусовые",
)

@Composable
fun PhotoFlow(
    kind: String,
    catalog: JSONObject,
    plantName: String?,
    speciesId: String,
    testPlanAvailable: Boolean,
    onBack: () -> Unit,
    onAnalyze: suspend (
        kind: String,
        imageBase64: String,
        extraImageBase64: String?,
        answers: List<String>,
    ) -> JSONObject,
    onAdd: suspend (speciesId: String, name: String, photoBase64: String?) -> Unit,
    onLimit: () -> Unit,
) {
    val diagnosis = kind == "diagnose"
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val species = remember(catalog) { catalog.objects("species").associateBy { it.optString("id") } }
    val symptoms = remember(catalog) { catalog.objects("symptoms").associateBy { it.optString("id") } }
    var page by rememberSaveable(kind) { mutableStateOf(PhotoPage.Capture) }
    var catalogBack by rememberSaveable(kind) { mutableStateOf(PhotoPage.Capture) }
    var setupBack by rememberSaveable(kind) { mutableStateOf(PhotoPage.Catalog) }
    var primary by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var secondary by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var lastSentSecondary by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var cameraFile by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var waitingForPhoto by rememberSaveable(kind) { mutableStateOf(false) }
    var pendingCloseup by rememberSaveable(kind) { mutableStateOf(false) }
    var photoMenu by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var responseJson by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var answers by rememberSaveable(kind) { mutableStateOf<List<String>>(arrayListOf()) }
    var clarificationCount by rememberSaveable(kind) { mutableStateOf(0) }
    var answerDraft by rememberSaveable(kind) { mutableStateOf("") }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    var chosenId by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var name by rememberSaveable(kind) { mutableStateOf("") }
    var busy by remember(kind) { mutableStateOf<String?>(null) }
    var error by remember(kind) { mutableStateOf<String?>(null) }
    var photoStorageFull by rememberSaveable(kind) { mutableStateOf(false) }
    var analysisJob by remember(kind) { mutableStateOf<Job?>(null) }
    val result = remember(responseJson) { responseJson?.let(::JSONObject) }
    val question = result?.photoValue("question") ?: "Добавьте фото листа крупным планом или опишите, что заметили."
    val scroll = rememberScrollState()
    val ready = busy == null && !waitingForPhoto

    LaunchedEffect(page, primary, error) { scroll.scrollTo(0) }

    fun releasePhotos() {
        listOfNotNull(primary, secondary, cameraFile).forEach { photoCacheFile(context, it).delete() }
        primary = null
        secondary = null
        cameraFile = null
    }

    fun close() {
        releasePhotos()
        onBack()
    }

    fun goBack() {
        analysisJob?.let {
            it.cancel()
            analysisJob = null
            busy = null
            return
        }
        if (!ready) return
        focus.clearFocus()
        error = null
        when (page) {
            PhotoPage.Capture -> if (primary == null) close() else {
                releasePhotos()
                responseJson = null
                answers = arrayListOf()
                clarificationCount = 0
                answerDraft = ""
            }
            PhotoPage.Clarify, PhotoPage.Result -> page = PhotoPage.Capture
            PhotoPage.Catalog -> page = catalogBack
            PhotoPage.Setup -> page = setupBack
            PhotoPage.Symptoms -> page = PhotoPage.Capture
        }
    }

    fun acceptPhoto(uri: Uri, additional: Boolean, rawCameraPhoto: File? = null) {
        busy = "Готовим фото…"
        error = null
        scope.launch {
            var destination: File? = null
            var retained = false
            try {
                val file = newPhotoCacheFile(context, "prepared-")
                destination = file
                withContext(Dispatchers.IO) {
                    preparePhotoJpeg(
                        open = {
                            if (rawCameraPhoto != null) rawCameraPhoto.inputStream()
                            else context.contentResolver.openInputStream(uri) ?: throw IOException()
                        },
                        destination = file,
                    )
                }
                if (additional) {
                    secondary?.let { photoCacheFile(context, it).delete() }
                    secondary = file.name
                } else {
                    primary?.let { photoCacheFile(context, it).delete() }
                    secondary?.let { photoCacheFile(context, it).delete() }
                    primary = file.name
                    secondary = null
                    lastSentSecondary = null
                    responseJson = null
                    answers = arrayListOf()
                    clarificationCount = 0
                    answerDraft = ""
                }
                retained = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                error = "Не удалось прочитать фото. Выберите другое или сделайте снимок камерой."
            } catch (_: RuntimeException) {
                error = "Не удалось обработать фото. Попробуйте другой снимок."
            } finally {
                if (!retained) destination?.delete()
                rawCameraPhoto?.delete()
                busy = null
            }
        }
    }

    fun receivePickedPhoto(uri: Uri?) {
        val additional = pendingCloseup
        pendingCloseup = false
        waitingForPhoto = false
        if (uri != null) acceptPhoto(uri, additional)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::receivePickedPhoto)
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::receivePickedPhoto)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val additional = pendingCloseup
        pendingCloseup = false
        waitingForPhoto = false
        val file = cameraFile?.let { photoCacheFile(context, it) }
        cameraFile = null
        if (captured && file != null) {
            acceptPhoto(Uri.fromFile(file), additional, rawCameraPhoto = file)
        } else {
            file?.delete()
            if (captured) error = "Снимок не сохранился. Попробуйте ещё раз."
        }
    }

    fun openPicker(additional: Boolean, fromFiles: Boolean = false) {
        if (busy != null || waitingForPhoto) return
        focus.clearFocus()
        error = null
        waitingForPhoto = true
        pendingCloseup = additional
        try {
            if (fromFiles) filePicker.launch(arrayOf("image/*"))
            else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: RuntimeException) {
            waitingForPhoto = false
            pendingCloseup = false
            error = if (fromFiles) "Не удалось открыть файлы. Попробуйте выбрать фото из галереи."
                else "Не удалось открыть галерею. Можно выбрать файл или сделать фото камерой."
        }
    }

    fun openCamera(additional: Boolean) {
        if (busy != null || waitingForPhoto) return
        focus.clearFocus()
        error = null
        waitingForPhoto = true
        pendingCloseup = additional
        try {
            val file = newPhotoCacheFile(context, "camera-")
            cameraFile = file.name
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            camera.launch(uri)
        } catch (_: Exception) {
            cameraFile?.let { photoCacheFile(context, it).delete() }
            cameraFile = null
            waitingForPhoto = false
            pendingCloseup = false
            error = "Не удалось открыть камеру. Выберите фото из галереи."
        }
    }

    fun analyze() {
        if (busy != null || waitingForPhoto) return
        val mainFile = primary ?: return
        val clarifying = page == PhotoPage.Clarify
        val additionalFile = secondary
        val answer = answerDraft.trim()
        if (clarifying && answer.isEmpty() && additionalFile == lastSentSecondary) return
        val sentAnswers = if (clarifying) ArrayList(answers) else arrayListOf()
        if (clarifying && answer.isNotEmpty()) sentAnswers.add("$question — $answer")
        focus.clearFocus()
        error = null
        busy = "Анализируем фото…"
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val (image, additional) = withContext(Dispatchers.IO) {
                    photoBase64(context, mainFile) to additionalFile?.let { photoBase64(context, it) }
                }
                val response = onAnalyze(kind, image, additional, sentAnswers)
                check(response.optString("status") in setOf("result", "clarify", "unknown"))
                clarificationCount = if (clarifying) clarificationCount + 1 else 0
                responseJson = response.toString()
                answers = sentAnswers
                answerDraft = ""
                lastSentSecondary = additionalFile
                page = if (response.optString("status") == "clarify" &&
                    clarificationCount < PHOTO_CLARIFICATION_LIMIT
                ) PhotoPage.Clarify else PhotoPage.Result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiFailure) {
                if (failure.code == "LIMIT_REACHED" && testPlanAvailable) {
                    releasePhotos()
                    onLimit()
                } else {
                    error = when (failure.code) {
                        "VISION_UNAVAILABLE" -> "Анализ фото временно недоступен. Попробуйте позже."
                        "VISION_BUSY" -> "Сервис анализирует другие снимки. Попробуйте через минуту."
                        "VISION_TIMEOUT" -> "Анализ занял слишком много времени. Попробуйте ещё раз."
                        "ANALYZE_LIMIT", "VISION_LIMIT" -> "Дневной лимит анализа исчерпан. Попробуйте позже."
                        "INVALID_IMAGE", "IMAGE_TOO_LARGE" -> "Фото не удалось обработать. Выберите другой снимок."
                        else -> "Не удалось проанализировать фото. Попробуйте ещё раз."
                    }
                }
            } catch (_: FileNotFoundException) {
                releasePhotos()
                page = PhotoPage.Capture
                error = "Фото больше недоступно. Выберите его заново."
            } catch (_: Exception) {
                error = "Не удалось проанализировать фото. Проверьте подключение и попробуйте ещё раз."
            } finally {
                if (analysisJob === coroutineContext[Job]) {
                    analysisJob = null
                    busy = null
                }
            }
        }
        analysisJob = job
        job.start()
    }

    fun openCatalog() {
        focus.clearFocus()
        catalogBack = page
        query = ""
        error = null
        page = PhotoPage.Catalog
    }

    fun chooseSpecies(item: JSONObject) {
        chosenId = item.optString("id")
        name = item.optString("name")
        photoStorageFull = false
        setupBack = page
        error = null
        focus.clearFocus()
        page = PhotoPage.Setup
    }

    fun savePlant(withPhoto: Boolean = true) {
        if (busy != null) return
        val id = chosenId ?: return
        val plant = name.trim()
        if (plant.isEmpty()) {
            error = "Укажите имя растения."
            return
        }
        focus.clearFocus()
        busy = "Сохраняем растение…"
        error = null
        scope.launch {
            try {
                val image = if (withPhoto) {
                    withContext(Dispatchers.IO) {
                        primary?.let { photoBase64(context, it) }
                    }
                } else null
                onAdd(id, plant, image)
                releasePhotos()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiFailure) {
                when (failure.code) {
                    "LIMIT_REACHED", "PLANT_LIMIT" -> {
                        if (testPlanAvailable) { releasePhotos(); onLimit() }
                        else error = "Достигнут лимит растений. Освободите место в разделе «Растения»."
                    }
                    "PHOTO_STORAGE_LIMIT" -> {
                        photoStorageFull = true
                        error = "Места для новых фотографий больше нет. Растение можно сохранить без фото."
                    }
                    else -> error = failure.message ?: "Не удалось сохранить растение. Попробуйте ещё раз."
                }
            } catch (_: FileNotFoundException) {
                photoStorageFull = true
                error = "Выбранное фото больше недоступно. Вернитесь к выбору снимка или сохраните растение без фото."
            } catch (_: Exception) {
                error = "Не удалось сохранить растение. Проверьте подключение и попробуйте ещё раз."
            } finally {
                busy = null
            }
        }
    }

    DisposableEffect(kind) {
        onDispose {
            if ((context as? android.app.Activity)?.isChangingConfigurations != true) releasePhotos()
        }
    }
    BackHandler { goBack() }
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        if (page == PhotoPage.Catalog) {
            PlantCatalogBrowser(species.values.toList(), query, { query = it }, ready, ::goBack, ::chooseSpecies)
            return@Box
        }
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (analysisJob != null) {
                    TextButton(onClick = ::goBack) { Text("Отменить анализ") }
                } else {
                    IconAction(PlantIcons.Back, "Назад", enabled = ready, onClick = ::goBack)
                }
                val title = when (page) {
                    PhotoPage.Capture -> if (diagnosis) "Здоровье растения" else if (primary == null) "Добавить растение" else "Определение вида"
                    PhotoPage.Clarify -> "Нужно уточнение"
                    PhotoPage.Result -> if (diagnosis) "Результат диагностики" else "Определение вида"
                    PhotoPage.Catalog -> "Справочник растений"
                    PhotoPage.Setup -> "Новое растение"
                    PhotoPage.Symptoms -> "Справочник симптомов"
                }
                if (analysisJob == null) {
                    Text(title, Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Box(Modifier.size(48.dp))
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                busy?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                error?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
                when (page) {
                    PhotoPage.Capture -> {
                        val browse = {
                            if (diagnosis) {
                                error = null
                                page = PhotoPage.Symptoms
                            } else openCatalog()
                        }
                        if (primary == null) {
                            CaptureIntro(diagnosis, plantName, speciesId, ready,
                                onImport = { photoMenu = "import" }, onCamera = { openCamera(false) },
                                onBrowse = browse)
                        } else {
                            primary?.let { PhotoPreview(it, "Выбранное фото растения") }
                            if (!diagnosis) {
                                secondary?.let { PhotoPreview(it, "Крупный план того же растения") }
                                PhotoAltButton(
                                    if (secondary == null) "Добавить крупный план" else "Заменить крупный план",
                                    ready,
                                ) { photoMenu = "closeup" }
                                secondary?.let { path ->
                                    TextButton(enabled = ready, onClick = {
                                        photoCacheFile(context, path).delete()
                                        secondary = null
                                    }) { Text("Убрать крупный план") }
                                }
                            }
                            PhotoAnalysisDisclosure()
                            PhotoButton(if (diagnosis) "Проверить здоровье" else "Определить", ready, ::analyze)
                            SecondaryAction("Заменить фото", ready, { photoMenu = "replace" }, PlantIcons.Photo)
                            SecondaryAction(if (diagnosis) "Справочник симптомов" else "Добавить из каталога",
                                ready, browse, PlantIcons.Book)
                        }
                    }

                    PhotoPage.Clarify -> {
                        PhotoBody(question)
                        secondary?.let { PhotoPreview(it, "Дополнительное фото растения") }
                        SecondaryAction(if (secondary == null) "Добавить фото" else "Заменить фото",
                            ready, { photoMenu = "extra" }, PlantIcons.Camera)
                        GlassField(
                            value = answerDraft,
                            onValueChange = { answerDraft = it.take(200) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = ready,
                            label = { Text("Ответ на вопрос") },
                            supportingText = { Text("Можно отправить ответ, снимок или и то и другое.") },
                            minLines = 2,
                            maxLines = 4,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        )
                        PhotoAnalysisDisclosure()
                        PhotoButton(
                            "Продолжить анализ",
                            ready && (answerDraft.isNotBlank() || secondary != lastSentSecondary),
                            ::analyze,
                        )
                        if (!diagnosis) PhotoAltButton("Добавить из каталога", ready, ::openCatalog)
                    }

                    PhotoPage.Result -> {
                        if (diagnosis) {
                            val matches = result?.photoStrings("symptomIds").orEmpty().mapNotNull(symptoms::get)
                            if (matches.isEmpty()) {
                                PhotoBody("По этому фото не удалось определить симптомы. Сделайте новый снимок повреждённого участка.")
                                PhotoButton("Выбрать другое фото", ready, ::goBack)
                            } else {
                                plantName?.takeIf(String::isNotBlank)?.let {
                                    Text(it, style = MaterialTheme.typography.titleMedium)
                                }
                                PhotoBody("Возможные причины. Проверьте признаки на растении, прежде чем менять уход.")
                                matches.forEach { PhotoDiagnosisCard(it) { error = "Не удалось открыть источник." } }
                                PhotoButton("Готово", ready, ::close)
                            }
                        } else {
                            val matches = result?.photoStrings("candidateIds").orEmpty().mapNotNull(species::get)
                            when (matches.size) {
                                0 -> PhotoBody(
                                    if (result?.photoValue("reason") == "outside-catalog") {
                                        "Похоже, этого растения пока нет в справочнике. Можно проверить каталог по названию."
                                    } else {
                                        "По этому фото не удалось определить вид. Покажите крупно лист и место, где он крепится к стеблю, или найдите растение по названию."
                                    },
                                )
                                1 -> {
                                    PhotoBody("Возможный вид. Сравните форму листьев и стебля с фото из справочника.")
                                    primary?.let { PhotoPreview(it, "Ваше фото растения") }
                                    PhotoSpeciesCard(matches.first(), label = "Да, это оно", enabled = ready,
                                        showIdentificationHint = true) {
                                        chooseSpecies(matches.first())
                                    }
                                }
                                else -> {
                                    PhotoBody("Сравните растения со справочными фото и выберите похожее.")
                                    matches.forEach { item ->
                                        PhotoSpeciesCard(item, label = "Выбрать", enabled = ready,
                                            showIdentificationHint = true) { chooseSpecies(item) }
                                    }
                                }
                            }
                            PhotoAltButton("Найти по названию", ready, ::openCatalog)
                            PhotoAltButton("Выбрать другое фото", ready, ::goBack)
                        }
                    }

                    PhotoPage.Catalog -> Unit

                    PhotoPage.Symptoms -> {
                        PhotoBody("Сравните признаки с тем, что видите на растении. Это справочник, доступный без интернета.")
                        symptoms.values.forEach { item ->
                            PhotoDiagnosisCard(item) { error = "Не удалось открыть источник." }
                        }
                    }

                    PhotoPage.Setup -> {
                        chosenId?.let(species::get)?.let { item ->
                            Showpiece(item.string("id"), Modifier.fillMaxWidth().height(182.dp))
                            PhotoPanel { PhotoSpeciesInfo(item) }
                        }
                        GlassField(
                            value = name,
                            onValueChange = {
                                name = it.take(120)
                                error = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = ready,
                            singleLine = true,
                            label = { Text("Имя растения") },
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Sentences,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { savePlant(!photoStorageFull) }),
                        )
                        if (photoStorageFull) {
                            PhotoButton("Сохранить без фото", ready) { savePlant(withPhoto = false) }
                        } else {
                            PhotoButton("Сохранить растение", ready) { savePlant() }
                        }
                    }
                }
            }
        }
    }
    photoMenu?.let { mode ->
        val extra = mode == "closeup" || mode == "extra"
        GardenSheet({ photoMenu = null }) {
            SheetTitle(if (mode == "closeup") "Крупный план" else "Выбрать фото") { photoMenu = null }
            if (mode == "closeup") Muted("Покажите лист и место, где он крепится к стеблю.")
            if (mode != "import") SourceOption("Камера", "Сделать новый снимок", PlantIcons.Camera) {
                photoMenu = null
                openCamera(extra)
            }
            SourceOption("Галерея", "Выбрать снимок из альбома", PlantIcons.Photo) {
                photoMenu = null
                openPicker(extra)
            }
            SourceOption("Выбрать файл", "Открыть изображение на устройстве", PlantIcons.Folder) {
                photoMenu = null
                openPicker(extra, fromFiles = true)
            }
        }
    }
}

@Composable
private fun PlantCatalogBrowser(
    species: List<JSONObject>,
    query: String,
    onQuery: (String) -> Unit,
    enabled: Boolean,
    onBack: () -> Unit,
    onChoose: (JSONObject) -> Unit,
) {
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var category by rememberSaveable { mutableStateOf("") }
    val ordered = remember(species) {
        val collator = Collator.getInstance(Locale.forLanguageTag("ru"))
        species.sortedWith { a, b -> collator.compare(a.optString("name"), b.optString("name")) }
    }
    val matches = remember(ordered, query, category) {
        val search = catalogSearchKey(query)
        val tokens = search.split(' ').filter(String::isNotEmpty)
        ordered.mapNotNull { item ->
            if (category.isNotEmpty() && item.optString("category") != category) return@mapNotNull null
            val names = (listOf(item.optString("name"), item.optString("latinName")) + item.photoStrings("aliases"))
                .map(::catalogSearchKey)
            val rank = when {
                tokens.isEmpty() || search in names -> 0
                names.any { it.startsWith(search) } -> 1
                names.any { name -> tokens.all { it in name } } -> 2
                else -> return@mapNotNull null
            }
            item to rank
        }.sortedBy { it.second }.map { it.first }
    }
    LaunchedEffect(query, category) { list.scrollToItem(0) }
    LazyColumn(
        modifier = Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 24.dp),
        state = list,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BackAction(onBack)
                    Text("Каталог растений", style = MaterialTheme.typography.headlineSmall)
                }
                GlassField(
                    value = query,
                    onValueChange = { onQuery(it.take(100)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(PlantIcons.Search, null) },
                    label = { Text("Название растения") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = category.isEmpty(), onClick = { category = "" }, label = { Text("Все") })
                    catalogCategories.forEach { (key, label) ->
                        FilterChip(selected = category == key, onClick = { category = key }, label = { Text(label) })
                    }
                }
                if (matches.isEmpty()) PhotoBody("Виды не найдены. Проверьте название или выберите «Все».")
            }
        }
        items(matches, key = { it.optString("id") }) { item ->
            Surface(modifier = Modifier.glass(), onClick = { onChoose(item) }, enabled = enabled, shape = MaterialTheme.shapes.large,
                color = androidx.compose.ui.graphics.Color.Transparent) {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { PhotoSpeciesInfo(item) }
                    Icon(PlantIcons.Next, "Выбрать: ${item.optString("name")}",
                        tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

private val catalogSearchSeparators = Regex("[^\\p{L}\\p{N}]+")

private fun catalogSearchKey(value: String): String =
    value.lowercase(Locale.ROOT).replace('ё', 'е').replace(catalogSearchSeparators, " ").trim()

@Composable
private fun PhotoBody(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PhotoAnalysisDisclosure() {
    Text(
        "PlantAI получит фото и ответы. Для анализа они могут быть переданы в DeepSeek.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PhotoButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    PrimaryAction(text, enabled, onClick)
}

@Composable
private fun PhotoAltButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    SecondaryAction(text, enabled, onClick)
}

@Composable
private fun PhotoPanel(content: @Composable ColumnScope.() -> Unit) {
    SheetCard(content = content)
}

@Composable
private fun PhotoSpeciesInfo(item: JSONObject) {
    val name = item.optString("name")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        item.photoValue("photo")?.let { path ->
            PhotoPreview(path, description = "Фото из справочника: $name", asset = true)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            item.photoValue("latinName")?.let { Muted(it, small = true) }
        }
    }
}

@Composable
private fun PhotoSpeciesCard(
    item: JSONObject,
    label: String,
    enabled: Boolean,
    showIdentificationHint: Boolean = false,
    onClick: () -> Unit,
) {
    PhotoPanel {
        PhotoSpeciesInfo(item)
        if (showIdentificationHint) {
            item.photoValue("identificationHint")?.let { PhotoBody(it) }
        }
        PhotoAltButton(if (label == "Выбрать") "Выбрать: ${item.optString("name")}" else label, enabled, onClick)
    }
}

@Composable
private fun PhotoDiagnosisCard(item: JSONObject, onLinkError: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val source = item.photoValue("source")
    val uri = source?.let(Uri::parse)?.takeIf { it.scheme == "https" && !it.host.isNullOrBlank() }
    PhotoPanel {
        Text(item.optString("title"), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        item.photoStrings("steps").forEachIndexed { index, step ->
            PhotoBody("${index + 1}. $step")
        }
        if (uri != null) {
            TextButton(onClick = {
                try {
                    uriHandler.openUri(uri.toString())
                } catch (_: RuntimeException) {
                    onLinkError()
                }
            }) {
                Text("Источник: ${uri.host}")
            }
        }
    }
}

@Composable
internal fun PhotoPreview(
    path: String,
    description: String,
    asset: Boolean = false,
    fullWidthAsset: Boolean = false,
) {
    val context = LocalContext.current
    var bitmap by remember(context, path, asset, fullWidthAsset) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(context, path, asset, fullWidthAsset) {
        bitmap = withContext(Dispatchers.IO) {
            val maxSide = if (asset && !fullWidthAsset) 192 else 720
            try {
                decodePhotoBitmap(maxSide) {
                    if (asset) context.assets.open(path) else photoCacheFile(context, path).inputStream()
                }
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }
    }
    bitmap?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = description,
            modifier = when {
                fullWidthAsset -> Modifier.fillMaxSize()
                asset -> Modifier.size(64.dp).clip(RoundedCornerShape(12.dp))
                else -> Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(RoundedCornerShape(20.dp))
            },
            contentScale = if (asset) ContentScale.Crop else ContentScale.Fit,
        )
    }
}

private fun JSONObject.photoValue(key: String): String? = optString(key).takeIf { !isNull(key) && it.isNotBlank() }

private fun JSONObject.photoStrings(key: String): List<String> {
    val array = optJSONArray(key) ?: return emptyList()
    return List(array.length()) { array.opt(it) as? String }.filterNotNull()
}

private fun photoCacheFile(context: Context, name: String): File = File(File(context.cacheDir, "photos"), name)

private fun newPhotoCacheFile(context: Context, prefix: String): File {
    val directory = File(context.cacheDir, "photos")
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Photo cache unavailable")
    return File.createTempFile(prefix, ".jpg", directory)
}

private fun photoBase64(context: Context, name: String): String {
    val file = photoCacheFile(context, name)
    if (!file.isFile) throw FileNotFoundException(name)
    if (file.length() !in 1L..PHOTO_JPEG_LIMIT.toLong()) throw IOException("Invalid prepared JPEG")
    return Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
}

private fun decodePhotoBitmap(targetSide: Int, open: () -> InputStream): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid image dimensions")
    val longSide = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longSide / sample > targetSide * 2) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return open().use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException("Unable to decode bitmap")
}

private fun preparePhotoJpeg(open: () -> InputStream, destination: File) {
    val orientation = try {
        open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }
    var bitmap = decodePhotoBitmap(PHOTO_LONG_SIDE, open)
    try {
        val longSide = maxOf(bitmap.width, bitmap.height)
        val scale = minOf(1f, PHOTO_LONG_SIDE.toFloat() / longSide)
        val transform = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    setRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    setRotate(-90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
        if (scale < 1f) {
            val resized = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceIn(1, PHOTO_LONG_SIDE),
                (bitmap.height * scale).roundToInt().coerceIn(1, PHOTO_LONG_SIDE),
                true,
            )
            if (resized !== bitmap) {
                bitmap.recycle()
                bitmap = resized
            }
        }
        if (!transform.isIdentity) {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
                bitmap = rotated
            }
        }
        val output = ByteArrayOutputStream()
        for (quality in intArrayOf(86, 74, 60, 44)) {
            output.reset()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output) && output.size() in 1..PHOTO_JPEG_LIMIT) {
                destination.outputStream().use { output.writeTo(it) }
                return
            }
        }
        throw IOException("Unable to encode JPEG within size limit")
    } finally {
        bitmap.recycle()
    }
}
