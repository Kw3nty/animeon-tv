package cc.animeon.tv.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text

/**
 * In-app voice search: the remote's mic goes to the system speech recognizer (ru-RU) and the text lands in our
 * search field. Without a recognition service (or without the mic permission) the system "speak now" activity
 * is used instead; when neither exists the user gets a clear message.
 */
class VoiceSearchState(private val ctx: Context, private val onResult: (String) -> Unit) {
    var listening by mutableStateOf(false)
        private set
    var partial by mutableStateOf("")
        private set
    var level by mutableStateOf(0f)
        private set
    var error by mutableStateOf<String?>(null)

    internal var askPermission: () -> Unit = {}
    internal var launchSystem: () -> Boolean = { false }
    private var sr: SpeechRecognizer? = null

    fun start() {
        error = null
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermission(); return
        }
        startNow()
    }

    internal fun onPermission(granted: Boolean) {
        if (granted) startNow()
        else if (!launchSystem()) error = "Нет доступа к микрофону. Разрешите его: Настройки → Приложения → AnimeOn → Разрешения."
    }

    internal fun deliver(text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) { error = null; onResult(t) }
    }

    fun intent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажите название аниме")
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)

    private fun noService() {
        if (!launchSystem()) error = "На телевизоре нет службы распознавания речи. Установите или обновите приложение «Google» / «Распознавание речи Google»."
    }

    private fun startNow() {
        stop()
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) { noService(); return }
        val r = try { SpeechRecognizer.createSpeechRecognizer(ctx) } catch (e: Exception) { null }
        if (r == null) { noService(); return }
        sr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { level = 0f }
            override fun onError(code: Int) {
                listening = false; release()
                if (code == 9 && launchSystem()) return // ERROR_INSUFFICIENT_PERMISSIONS of the service itself
                error = voiceError(code)
            }
            override fun onResults(results: Bundle?) {
                listening = false
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                release()
                if (t.isNotEmpty()) deliver(t) else error = voiceError(7)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { partial = it }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        partial = ""; level = 0f; listening = true
        try {
            r.startListening(intent())
        } catch (e: Exception) {
            listening = false; release(); noService()
        }
    }

    fun stop() {
        sr?.let { try { it.cancel() } catch (_: Exception) {} }
        release()
        listening = false
    }

    private fun release() {
        sr?.let { try { it.destroy() } catch (_: Exception) {} }
        sr = null
    }
}

/** SpeechRecognizer.ERROR_* (numbers: several constants are newer than our minSdk). */
fun voiceError(code: Int): String = when (code) {
    1, 2 -> "Нет связи с сервисом распознавания речи. Проверьте интернет и попробуйте ещё раз."
    3 -> "Не удалось записать звук с микрофона пульта. Проверьте, что пульт подключён (Bluetooth), и повторите."
    4, 11 -> "Сервис распознавания речи сейчас не отвечает. Попробуйте позже или введите название вручную."
    5 -> "Распознавание прервано. Нажмите кнопку микрофона ещё раз."
    6 -> "Ничего не услышали. Нажмите микрофон и скажите название аниме."
    7 -> "Не удалось разобрать фразу. Попробуйте сказать название чётче."
    8 -> "Микрофон занят другим приложением (например, ассистентом). Подождите пару секунд и повторите."
    9 -> "Нет доступа к микрофону. Разрешите его: Настройки → Приложения → AnimeOn → Разрешения."
    10 -> "Слишком много запросов к распознаванию. Подождите минуту."
    12, 13 -> "Русский язык для распознавания недоступен. Скачайте его в настройках голосового ввода."
    else -> "Голосовой поиск не сработал (код $code). Попробуйте ещё раз или введите название вручную."
}

@Composable
fun rememberVoiceSearch(onResult: (String) -> Unit): VoiceSearchState {
    val ctx = LocalContext.current
    val cb = rememberUpdatedState(onResult)
    val s = remember { VoiceSearchState(ctx) { cb.value(it) } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { s.onPermission(it) }
    val sys = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { s.deliver(it) }
    }
    s.askPermission = { perm.launch(Manifest.permission.RECORD_AUDIO) }
    s.launchSystem = {
        try { sys.launch(s.intent()); true } catch (e: ActivityNotFoundException) { false } catch (e: Exception) { false }
    }
    DisposableEffect(Unit) { onDispose { s.stop() } }
    return s
}

/** "Speak now" overlay while our recognizer listens. Back or the button cancels. */
@Composable
fun VoiceOverlay(s: VoiceSearchState) {
    if (!s.listening) return
    BackHandler { s.stop() }
    val fr = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(480.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val k = 1f + s.level * 0.35f
            Box(
                Modifier.size(96.dp).graphicsLayer { scaleX = k; scaleY = k }.clip(CircleShape).background(C.Accent),
                contentAlignment = Alignment.Center,
            ) { Icon(Ic.Mic, null, Modifier.size(44.dp), tint = Color.White) }
            Spacer(Modifier.height(18.dp))
            Text("Говорите…", style = T.h2)
            Spacer(Modifier.height(8.dp))
            Text(s.partial.ifEmpty { "Скажите название аниме" }, style = T.body, color = C.Text2, maxLines = 2)
            Spacer(Modifier.height(20.dp))
            TvButton("Отмена", { s.stop() }, Modifier.focusRequester(fr).testTag("voice:cancel"), icon = Ic.Close)
        }
    }
    LaunchedEffect(Unit) { fr.tryFocus() }
}
