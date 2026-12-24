package ru.plantai.mobile

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun DeleteAccountSheet(
    email: String,
    requestCode: suspend () -> String,
    delete: suspend (String) -> Unit,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sent by rememberSaveable(email) { mutableStateOf(false) }
    var seconds by rememberSaveable(email) { mutableIntStateOf(0) }
    // Never persist a confirmation code in saved instance state.
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(seconds) {
        if (seconds > 0) {
            delay(1000)
            seconds--
        }
    }
    fun submit(confirm: Boolean) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                if (confirm) {
                    delete(code)
                } else {
                    code = requestCode()
                    seconds = 60
                    sent = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiFailure) {
                error = failure.message ?: "Проверьте подключение и повторите попытку."
            } finally {
                busy = false
            }
        }
    }
    val dismiss = { if (!busy) close() }
    GardenSheet(dismiss) {
        SheetTitle("Удалить аккаунт?", dismiss)
        Muted("Все растения, фото, заметки и переписка будут удалены без возможности восстановления.")
        if (sent) {
            Text("Код для удаления отправлен на $email. Он действует 10 минут.")
            GlassField(code, { code = it.filter { c -> c in '0'..'9' }.take(6); error = "" },
                Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                label = { Text("Код удаления") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        } else {
            Muted("Для подтверждения отправим отдельный код на $email.")
        }
        if (error.isNotEmpty()) Banner(error, announce = true)
        if (sent) {
            Button({ submit(true) }, enabled = !busy && code.length == 6,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                Text("Удалить аккаунт")
            }
            SecondaryAction(if (seconds > 0) "Отправить повторно через $seconds с" else "Отправить код ещё раз",
                seconds == 0 && !busy, { submit(false) })
        } else {
            PrimaryAction(if (busy) "Отправляем…" else "Получить код удаления", !busy, { submit(false) })
        }
    }
}
