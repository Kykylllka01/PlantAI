package ru.plantai.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import android.util.Patterns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private enum class EntryPage(val plant: String) {
    Identify("monstera-deliciosa"),
    Care("ficus-elastica"),
    Health("phalaenopsis-hybrids"),
    Email("pilea-peperomioides"),
    Code("echeveria-elegans")
}

@Composable
fun EntryScreen(
    onLoggedIn: (JSONObject) -> Unit,
    requestCode: suspend (String) -> JSONObject,
    verify: suspend (String, String) -> JSONObject,
) {
    var page by rememberSaveable { mutableStateOf(EntryPage.Identify) }
    var emailBackPage by rememberSaveable { mutableStateOf(EntryPage.Health) }
    var email by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var resendAt by rememberSaveable { mutableStateOf(0L) }
    var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val resendSeconds = ((resendAt - now + 999) / 1000).coerceAtLeast(0)

    // Keep navigation synchronous even on the first pass through the slides.
    val context = LocalContext.current
    var ready by remember(context) { mutableStateOf(false) }
    LaunchedEffect(context) {
        preloadPlantArt(context, EntryPage.entries.map { it.plant })
        ready = true
    }
    if (!ready) {
        EntryLoading()
        return
    }

    LaunchedEffect(page, resendAt) {
        now = SystemClock.elapsedRealtime()
        while (page == EntryPage.Code && now < resendAt) {
            delay(1000)
            now = SystemClock.elapsedRealtime()
        }
    }

    fun goBack() {
        if (busy != null) return
        focus.clearFocus()
        error = null
        page = when (page) {
            EntryPage.Identify -> EntryPage.Identify
            EntryPage.Care -> EntryPage.Identify
            EntryPage.Health -> EntryPage.Care
            EntryPage.Email -> emailBackPage
            EntryPage.Code -> {
                code = ""
                EntryPage.Email
            }
        }
    }

    fun sendCode() {
        if (busy != null || (page == EntryPage.Code && resendSeconds > 0)) return
        val address = email.trim()
        if (!Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
            error = "Проверьте адрес электронной почты."
            return
        }
        focus.clearFocus()
        busy = "Отправляем код…"
        error = null
        scope.launch {
            try {
                val response = requestCode(address)
                email = address
                code = response.optString("devCode").takeIf { it.length == 6 && it.all(Char::isDigit) }.orEmpty()
                now = SystemClock.elapsedRealtime()
                resendAt = now + 60_000
                page = EntryPage.Code
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiFailure) {
                error = when (failure.code) {
                    "CODE_COOLDOWN" -> "Подождите минуту перед повторной отправкой кода."
                    "RATE_LIMITED" -> "Слишком много запросов кода. Попробуйте позже."
                    else -> "Не удалось отправить код. Попробуйте ещё раз."
                }
            } catch (_: Exception) {
                error = "Не удалось отправить код. Проверьте подключение и попробуйте ещё раз."
            } finally {
                busy = null
            }
        }
    }

    fun confirmCode() {
        if (busy != null) return
        if (code.length != 6) {
            error = "Введите шесть цифр из письма."
            return
        }
        focus.clearFocus()
        busy = "Проверяем код…"
        error = null
        scope.launch {
            val response = try {
                verify(email, code).also {
                    check(!it.isNull("token") && it.optString("token").isNotBlank())
                    checkNotNull(it.optJSONObject("state"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiFailure) {
                error = when (failure.code) {
                    "INVALID_CODE" -> "Код неверный или истёк. Проверьте цифры или запросите новый код."
                    "RATE_LIMITED" -> "Слишком много попыток входа. Попробуйте позже."
                    else -> "Не удалось подтвердить код. Попробуйте ещё раз."
                }
                null
            } catch (_: Exception) {
                error = "Не удалось подтвердить код. Проверьте подключение и попробуйте ещё раз."
                null
            } finally {
                busy = null
            }
            if (response != null) {
                code = ""
                onLoggedIn(response)
            }
        }
    }

    BackHandler(enabled = page != EntryPage.Identify) { goBack() }
    val scroll = rememberScrollState()
    LaunchedEffect(page) { scroll.scrollTo(0) }
    Box(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxSize()
                .verticalScroll(scroll).padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (page) {
                EntryPage.Identify, EntryPage.Care, EntryPage.Health -> EntryOnboarding(
                    page = page,
                    onSkip = {
                        emailBackPage = page
                        page = EntryPage.Email
                    },
                    onNext = {
                        if (page == EntryPage.Health) emailBackPage = page
                        page = EntryPage.entries[page.ordinal + 1]
                    },
                )

                EntryPage.Email -> {
                    EntryHeader(busy == null, ::goBack)
                    EntryIntro("Вход в PlantAI", page.plant,
                        "Введите почту, чтобы сохранить растения, фотографии и календарь ухода.")
                    GlassField(
                        value = email,
                        onValueChange = {
                            email = it
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = busy == null,
                        singleLine = true,
                        label = { Text("Электронная почта") },
                        leadingIcon = { Icon(PlantIcons.Mail, null, Modifier.size(22.dp)) },
                        isError = error != null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { sendCode() }),
                    )
                    EntryButton("Получить код", busy == null, ::sendCode)
                }

                EntryPage.Code -> {
                    EntryHeader(busy == null, ::goBack)
                    EntryIntro("Код для входа", page.plant, "Введите шесть цифр из письма")
                    Box(Modifier.fillMaxWidth(), Alignment.Center) {
                        Row(Modifier.glass(CircleShape)
                            .clickable(enabled = busy == null, role = Role.Button, onClickLabel = "Изменить почту", onClick = ::goBack)
                            .heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(email, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center)
                            Icon(PlantIcons.Edit, "Изменить почту", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    GlassField(
                        value = code,
                        onValueChange = { value ->
                            code = value.filter { it in '0'..'9' }.take(6)
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Код" },
                        enabled = busy == null,
                        singleLine = true,
                        isError = error != null,
                        textStyle = MaterialTheme.typography.headlineSmall.copy(
                            textAlign = TextAlign.Center, letterSpacing = 8.sp, fontWeight = FontWeight.SemiBold),
                        placeholder = {
                            Text("– – – – – –", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.titleLarge)
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { confirmCode() }),
                    )
                    EntryButton("Подтвердить", busy == null, ::confirmCode)
                    if (resendSeconds > 0) {
                        Text("Повторная отправка через $resendSeconds с", Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium)
                    } else SecondaryAction("Отправить код ещё раз", busy == null, ::sendCode)
                }
            }
            busy?.let {
                EntryBody(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            error?.let {
                Text(
                    text = it,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun EntryOnboarding(page: EntryPage, onSkip: () -> Unit, onNext: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val showBrand = androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.25f
        if (showBrand) Box(Modifier.weight(1f)) { Brand() }
        Row(
            modifier = Modifier.semantics { contentDescription = "Шаг ${page.ordinal + 1} из 3" },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(3) { index ->
                val selected = index == page.ordinal
                Box(
                    Modifier.size(width = if (selected) 24.dp else 8.dp, height = 8.dp)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape,
                        ),
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (page != EntryPage.Health) EntryTextAction("Пропустить", true, onSkip)
        }
    }

    val (title, description) = when (page) {
        EntryPage.Identify -> Pair("Что за растение?",
            "Сфотографируйте листья или найдите растение по названию в каталоге.")
        EntryPage.Care -> Pair("Уход по дням",
            "Планируйте полив и пересадку в календаре. Отмечайте сделанное и оставляйте заметки.")
        EntryPage.Health -> Pair("Здоровье растения",
            "Откройте карточку растения и покажите повреждённый лист. Сравните симптомы с примерами.")
        else -> return
    }
    Showpiece(page.plant, Modifier.fillMaxWidth().padding(top=14.dp).aspectRatio(1.06f), title)
    EntryHeading(title)
    EntryBody(description)
    EntryButton(if (page == EntryPage.Health) "Начать" else "Далее", true, onNext)
}

@Composable
internal fun EntryLoading() {
    var showProgress by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        showProgress = true
    }
    if (!showProgress) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LinearProgressIndicator(
            Modifier.size(width = 64.dp, height = 4.dp)
                .semantics { contentDescription = "Загружаем PlantAI" },
        )
    }
}

@Composable
private fun EntryHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun EntryBody(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun EntryButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    PrimaryAction(label, enabled, onClick)
}

@Composable
private fun EntryTextAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(label)
    }
}

@Composable
private fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Image(painterResource(R.drawable.ic_leaf), null, Modifier.size(32.dp))
        Text("PlantAI",style=MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun EntryHeader(enabled: Boolean, back: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        IconAction(PlantIcons.Back, "Назад", enabled, onClick = back)
        Brand()
        Spacer(Modifier.size(48.dp))
    }
}

@Composable
private fun EntryIntro(title: String, plant: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PottedPlant(plant, Modifier.size(164.dp))
        Text(title, Modifier.semantics { heading() }, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
        Text(description, Modifier.widthIn(max = 320.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
