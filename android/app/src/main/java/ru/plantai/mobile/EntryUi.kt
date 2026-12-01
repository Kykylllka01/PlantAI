package ru.plantai.mobile

import android.os.SystemClock
import android.util.Patterns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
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

private enum class EntryPage { Identify, Care, Health, Email, Code }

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
    var developerCode by remember { mutableStateOf<String?>(null) }
    var resendAt by rememberSaveable { mutableStateOf(0L) }
    var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val resendSeconds = ((resendAt - now + 999) / 1000).coerceAtLeast(0)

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
                developerCode = null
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
                developerCode = response.optString("devCode").takeIf {
                    !response.isNull("devCode") && it.isNotBlank()
                }
                email = address
                code = ""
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
                developerCode = null
                onLoggedIn(response)
            }
        }
    }

    BackHandler(enabled = page != EntryPage.Identify) { goBack() }
    val scroll = rememberScrollState()
    LaunchedEffect(page) { scroll.scrollTo(0) }
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding(),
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
                    EntryTextAction("Назад", busy == null, ::goBack)
                    EntryHeading("Войдите, чтобы растения сохранились при смене телефона")
                    EntryBody("Профили, фото и расписание ухода будут храниться в аккаунте.")
                    OutlinedTextField(
                        value = email,
                        onValueChange = {
                            email = it
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = busy == null,
                        singleLine = true,
                        label = { Text("Электронная почта") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { sendCode() }),
                    )
                    EntryButton("Получить код", busy == null, ::sendCode)
                }

                EntryPage.Code -> {
                    EntryTextAction("Изменить почту", busy == null, ::goBack)
                    EntryHeading(if (developerCode == null) "Введите код из письма" else "Введите код для входа")
                    if (developerCode == null) {
                        EntryBody("Отправили на $email. Если письма нет, проверьте папку «Спам».")
                    } else {
                        EntryBody("Код для демонстрации: $developerCode")
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { value ->
                            code = value.filter { it in '0'..'9' }.take(6)
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = busy == null,
                        singleLine = true,
                        label = { Text("Код") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { confirmCode() }),
                    )
                    EntryButton("Подтвердить", busy == null, ::confirmCode)
                    EntryTextAction(
                        label = if (resendSeconds > 0) {
                            "Отправить ещё раз через $resendSeconds с"
                        } else {
                            "Отправить код ещё раз"
                        },
                        enabled = resendSeconds == 0L && busy == null,
                        onClick = ::sendCode,
                    )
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
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
        if (page != EntryPage.Health) EntryTextAction("Пропустить", true, onSkip)
    }

    when (page) {
        EntryPage.Identify -> {
            EntryRecognitionPreview()
            EntryHeading("Сфотографируйте — узнаете, что это за растение")
            EntryBody("Наведите камеру на листья. Если будем сомневаться, зададим вопрос или покажем похожие виды.")
        }

        EntryPage.Care -> {
            EntryExample {
                Text("Гоша · Гостиная", style = MaterialTheme.typography.titleMedium)
                EntryBody("Осенний режим")
                EntryBody("Полив · Раз в 8–10 дней")
                EntryBody("Свет · Яркий рассеянный")
                EntryBody("Подкормка · Пауза до марта")
                EntryBody("Пересадка · Весной")
            }
            EntryHeading("План ухода под ваш дом и сезон")
            EntryBody("Осенью монстеру поливают реже, чем летом. План ухода обновится со сменой сезона.")
        }

        EntryPage.Health -> {
            EntryExample {
                Text("Проверьте, нужен ли полив «Гоше»", style = MaterialTheme.typography.titleMedium)
                EntryBody("Потрогайте верхний слой грунта · Гостиная")
            }
            EntryExample {
                Text("Жёлтые листья с бурыми краями", style = MaterialTheme.typography.titleMedium)
                EntryBody("Проверьте влажность грунта и осмотрите обратную сторону листьев.")
            }
            EntryHeading("Напомним о поливе и подскажем, если растение заболело")
            EntryBody("Сфотографируйте больной лист — покажем вероятную причину и что делать по шагам.")
            EntryBody("Бесплатно до 3 растений")
        }

        EntryPage.Email, EntryPage.Code -> Unit
    }
    EntryButton(if (page == EntryPage.Health) "Начать" else "Далее", true, onNext)
}

@Composable
internal fun EntryLoading() {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(100.dp).background(colors.primaryContainer, RoundedCornerShape(30.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Image(painterResource(R.drawable.ic_leaf), contentDescription = null, modifier = Modifier.size(66.dp))
            }
            Text("PlantAI", style = MaterialTheme.typography.headlineMedium)
            LinearProgressIndicator(
                Modifier.size(width = 64.dp, height = 4.dp)
                    .semantics { contentDescription = "Загружаем PlantAI" },
            )
        }
    }
}

@Composable
private fun EntryRecognitionPreview() {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.65f).clip(RoundedCornerShape(24.dp))
                .background(colors.primaryContainer),
        ) {
            PhotoPreview(
                "photos/monstera-deliciosa.jpg", "Фотография монстеры", asset = true, fullWidthAsset = true,
            )
            Canvas(Modifier.matchParentSize()) {
                val inset = size.minDimension * .14f
                val length = size.minDimension * .14f
                for (x in listOf(inset, size.width - inset)) {
                    for (y in listOf(inset, size.height - inset)) {
                        val corner = Offset(x, y)
                        val horizontal = Offset(x + if (x == inset) length else -length, y)
                        val vertical = Offset(x, y + if (y == inset) length else -length)
                        for (end in listOf(horizontal, vertical)) {
                            drawLine(Color.Black.copy(alpha = .46f), corner, end, 5.dp.toPx(), StrokeCap.Round)
                            drawLine(Color.White, corner, end, 2.dp.toPx(), StrokeCap.Round)
                        }
                    }
                }
            }
        }
        EntryExample {
            Text("Возможное совпадение", style = MaterialTheme.typography.labelLarge, color = colors.secondary)
            Text("Монстера деликатесная", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun EntryExample(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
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
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
    ) { Text(label) }
}

@Composable
private fun EntryTextAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(label)
    }
}
