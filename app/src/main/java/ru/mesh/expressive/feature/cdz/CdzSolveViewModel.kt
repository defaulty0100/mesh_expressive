package ru.mesh.expressive.feature.cdz

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import android.webkit.CookieManager
import ru.mesh.expressive.data.ai.AiEndpointStore
import ru.mesh.expressive.data.local.CdzSessionBootstrap
import ru.mesh.expressive.data.local.CookieJarStore
import ru.mesh.expressive.data.local.SessionManager
import ru.mesh.expressive.data.remote.RegionRegistry
import ru.mesh.expressive.data.repository.CdzEomAuthRequiredException
import ru.mesh.expressive.data.repository.CdzFizikonClient
import ru.mesh.expressive.data.repository.CdzInvalidLaunchLinkException
import ru.mesh.expressive.data.repository.CdzSolveClient
import ru.mesh.expressive.data.repository.CdzSolveException
import ru.mesh.expressive.util.DownloadResult
import ru.mesh.expressive.util.MeshFileDownloader

enum class CdzPhase { Loading, Choice, Game }

data class CdzSolveResult(val score: Int, val max: Int)

/** Завершённая попытка для списка истории. */
data class CdzHistoryEntry(
    val attemptId: Long,
    val number: Int,
    val startedAt: String,
    val completedAt: String,
    val score: Double,
    val maxScore: Double,
)

/**
 * Состояние нативного прохождения ЦДЗ (порт MESHFOSS `CdzNativeViewModel`).
 *
 * Сеть, черновики и навигация по заданиям живут здесь; Compose-экран только
 * рисует состояние и вызывает команды. Попытка создаётся только явным
 * действием пользователя («Начать»/«Продолжить»), автостарта нет.
 */
class CdzSolveViewModel(
    private val app: Application,
    private val sessionManager: SessionManager,
    private val startUrl: String,
    private val refreshLaunchUrl: (suspend () -> String?)? = null,
    private val materialUuid: String? = null,
    private val homeworkEntryId: Long? = null,
) : ViewModel() {

    private var activeStartUrl: String = startUrl

    var phase by mutableStateOf(CdzPhase.Loading)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var requiresEomAuth by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    val eomAuthEntryUrl: String
        get() {
            val region = RegionRegistry.currentRegion
            val rgn = region.rgn.takeIf { it > 0 }?.toString() ?: "77"
            val isCollege = region.isCollege || sessionManager.oauthClientScopeIsCollege
            val role = if (isCollege) "2:${sessionManager.collegeRoleId}" else "2:1"
            return CdzSessionBootstrap.libraryOAuthEntryUrl(rgn = rgn, role = role)
        }

    var attemptCount by mutableIntStateOf(0)
        private set
    var allowedTries by mutableIntStateOf(0)
        private set
    var lastAttemptId by mutableStateOf<String?>(null)
        private set
    var attemptError by mutableStateOf<String?>(null)
        private set

    var historyVisible by mutableStateOf(false)
        private set
    var historyLoading by mutableStateOf(false)
        private set
    var historyAttempts by mutableStateOf<List<CdzHistoryEntry>>(emptyList())
        private set
    var historyError by mutableStateOf<String?>(null)
        private set

    var tasks by mutableStateOf<List<CdzTask>>(emptyList())
        private set
    var attemptId by mutableLongStateOf(0L)
        private set
    var current by mutableIntStateOf(0)
        private set

    var saved by mutableStateOf<Set<Long>>(emptySet())
        private set
    var draft by mutableStateOf<Map<Long, JSONObject>>(emptyMap())
        private set

    var result by mutableStateOf<CdzSolveResult?>(null)
        private set

    /** Настройки ИИ читаются экраном ЦДЗ для кнопки молнии. */
    val aiEndpoints = AiEndpointStore(sessionManager)

    private var client: CdzSolveClient? = null
    private var fizikonClient: CdzFizikonClient? = null
    private var challenge = ""
    private var attemptStartedAt = ""
    private val prefs = app.getSharedPreferences("cdz_drafts", Context.MODE_PRIVATE)
    private val maxPrefillAttempts = 10

    val total: Int get() = tasks.size
    val challengeCode: String get() = challenge
    val currentTask: CdzTask? get() = tasks.getOrNull(current)
    val currentAnswer: JSONObject get() = currentTask?.let { answerOf(it.id) } ?: JSONObject()
    val solvedCount: Int get() = tasks.count { isDone(it.id) }
    val hasUnsaved: Boolean get() = tasks.any { isAnswered(it.id) && it.id !in saved }

    var delayedSendStatus by mutableStateOf<String?>(null)
        private set
    var autoSolveDurationMinutes by mutableIntStateOf(0)
        private set

    /** Заполнять ЦДЗ по молнии ИИ постепенно (по одному заданию), а не все сразу. */
    var aiGradualInsert by mutableStateOf(false)
        private set

    /** Пауза между заданиями при постепенном заполнении. */
    fun aiPerTaskDelaySec(taskCount: Int): Int =
        if (autoSolveDurationMinutes > 0) {
            ((autoSolveDurationMinutes * 60) / taskCount.coerceAtLeast(1)).coerceAtLeast(3)
        } else {
            15
        }

    fun updateAiGradualInsert(enabled: Boolean) {
        aiGradualInsert = enabled
        sessionManager.aiGradualCdzInsert = enabled
    }

    var autoFinishRemainingSec by mutableLongStateOf(0L)
        private set
    var autoFinishActive by mutableStateOf(false)
        private set
    private var autoFinishJob: Job? = null

    init {
        autoSolveDurationMinutes = sessionManager.aiGradualCdzMinutes.coerceIn(0, 60)
        aiGradualInsert = sessionManager.aiGradualCdzInsert
        openChallenge()
    }

    fun setAutoSolveDuration(minutes: Int) {
        val clamped = minutes.coerceIn(0, 60)
        autoSolveDurationMinutes = clamped
        sessionManager.aiGradualCdzMinutes = clamped
    }

    fun answerOf(taskId: Long): JSONObject = draft[taskId] ?: JSONObject()
    fun isAnswered(taskId: Long): Boolean = hasAnswer(answerOf(taskId))
    fun isSaved(taskId: Long): Boolean = taskId in saved
    fun isDone(taskId: Long): Boolean = isSaved(taskId) && isAnswered(taskId)

    fun seedEomWebViewCookies() {
        val region = RegionRegistry.currentRegion
        val isCollege = region.isCollege || sessionManager.oauthClientScopeIsCollege
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        manager.setCookie(
            CdzSolveClient.BASE,
            "Session-Id-External=; Max-Age=0; Path=/; Secure"
        )
        manager.setCookie(
            CdzSolveClient.BASE,
            "Session-Eom-Profile=; Max-Age=0; Path=/; Secure"
        )
        val loginCookies = CookieJarStore.webLoginCookies(
            token = sessionManager.authToken,
            isCollege = isCollege,
            studentPersonId = sessionManager.cachedProfile?.contingentGuid
                ?.takeIf { it.isNotBlank() }
                ?: sessionManager.personId.takeIf { it > 0L }?.toString(),
        )
        val savedCookies = CookieJarStore.parseAuthCookies(sessionManager.authCookies)
        val domains = linkedSetOf(
            CdzSolveClient.BASE,
            "https://school.mos.ru",
            region.authBaseUrl.trimEnd('/'),
            region.apiBaseUrl.trimEnd('/'),
        ).filter { it.startsWith("https://") }
        for (url in domains) {
            savedCookies.forEach { (k, v) ->
                if (v.isNotBlank() &&
                    !k.equals("Session-Id-External", ignoreCase = true) &&
                    !k.equals("Session-Eom-Profile", ignoreCase = true)
                ) {
                    manager.setCookie(url, "$k=$v; Path=/; Secure")
                }
            }
            loginCookies.forEach { (k, v) ->
                if (v.isNotBlank()) manager.setCookie(url, "$k=$v; Path=/; Secure")
            }
        }
        manager.flush()
    }

    fun onEomAuthCompleted(capturedCookies: Map<String, String> = emptyMap()) {
        if (capturedCookies.isNotEmpty()) {
            val merged = LinkedHashMap<String, String>()
            merged.putAll(CookieJarStore.parseAuthCookies(sessionManager.authCookies))
            capturedCookies.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) {
                    merged[key] = value
                }
            }
            if (merged.isNotEmpty()) {
                sessionManager.authCookies = com.google.gson.Gson().toJson(merged)
            }
        }
        requiresEomAuth = false
        error = null
        attemptError = null
        message = null
        if (phase != CdzPhase.Game) {
            openChallenge()
        }
    }

    fun openChallenge() {
        val shouldRefreshLink = error != null && refreshLaunchUrl != null
        phase = CdzPhase.Loading
        error = null
        attemptError = null
        allowedTries = 0
        requiresEomAuth = false
        viewModelScope.launch {
            busy = true
            try {
                if (shouldRefreshLink) {
                    val refreshed = runCatching { refreshLaunchUrl?.invoke() }.getOrNull()
                    if (!refreshed.isNullOrBlank()) {
                        activeStartUrl = refreshed
                    }
                }
                val currentStartUrl = activeStartUrl
                val derivedPage = CdzSolveClient.derivePageUrl(currentStartUrl)
                val derivedChallenge = CdzSolveClient.challengeOf(currentStartUrl)
                    ?: derivedPage?.let { CdzSolveClient.challengeOf(it) }
                val fizikonTarget = derivedPage ?: currentStartUrl
                if (derivedChallenge == null && CdzFizikonClient.isFizikonUrl(fizikonTarget)) {
                    val fiz = CdzFizikonClient.open(app, sessionManager, fizikonTarget)
                    fizikonClient = fiz
                    client = null
                    challenge = "fizikon_${fiz.sessionId}"
                    attemptId = fiz.sessionId
                    tasks = fiz.tasks
                    current = 0
                    restoreDraft()
                    phase = CdzPhase.Game
                    return@launch
                }
                val created = CdzSolveClient.create(app, sessionManager, currentStartUrl)
                val id = CdzSolveClient.challengeOf(created.pageUrl)
                    ?: throw CdzSolveException("В ссылке запуска нет задания ЦДЗ.")
                fizikonClient = null
                challenge = id
                client = created
                created.ensureSession()
                loadAttempts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (authError: CdzEomAuthRequiredException) {
                requiresEomAuth = true
                error = authError.message ?: "Требуется авторизация в Библиотеке МЭШ."
            } catch (failure: Exception) {
                error = failure.message ?: "Не удалось открыть ЦДЗ нативно."
            } finally {
                busy = false
            }
        }
    }

    /**
     * Скачивает видео из условия ЦДЗ.
     *
     * Плеера в expressive нет, поэтому видео не открывается, а сохраняется
     * в «Загрузки». Если в блоке только `atomic_id`, сначала берём прямой
     * `custom_meta.file_url` из read-only метаданных CMS.
     */
    fun downloadTaskMedia(block: JSONObject) {
        viewModelScope.launch {
            message = null
            try {
                val direct = cdzDirectVideoUrl(block)
                val resolved = direct.ifBlank {
                    val api = client
                    cdzMediaIdCandidates(block).firstNotNullOfOrNull { id ->
                        api?.materialMetadata(id)
                            ?.let { JSONObject(it.toString()) }
                            ?.let(::cdzVideoUrlFromMetadata)
                    }.orEmpty()
                }
                if (resolved.isBlank()) {
                    message = "Не удалось получить ссылку на видео."
                    return@launch
                }
                message = when (
                    val result = MeshFileDownloader.downloadFile(
                        context = app,
                        url = resolved,
                        suggestedFileName = cdzVideoDownloadName(block, resolved),
                        sessionManager = sessionManager,
                        cookieHeader = client?.cookieHeader(),
                    )
                ) {
                    is DownloadResult.Success -> "Видео сохранено: ${result.fileName}"
                    is DownloadResult.Error -> "Не удалось скачать видео: ${result.message}"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = "Не удалось скачать видео: ${failure.message ?: "ошибка сети"}"
            }
        }
    }

    private suspend fun loadAttempts() {
        val api = client ?: return
        // Сетевой слой — Gson; модель ЦДЗ исторически на org.json, поэтому
        // на границе явно переводим ответ в JSONObject.
        val info = JSONObject(api.challengeInfo(challenge).toString())
        attemptCount = maxOf(info.optInt("number_of_attempt", 0), readLocalAttempts().size)
        allowedTries = info.optInt("allowed_tries", 0).coerceAtLeast(0)
        lastAttemptId = info.optString("last_attempt_id")
            .takeIf { it.isNotBlank() && it != "null" }
        phase = CdzPhase.Choice
    }

    /** Старт и продолжение — один серверный вызов, только по кнопке. */
    fun beginAttempt() {
        if (busy) return
        val api = client ?: return
        error = null
        attemptError = null
        viewModelScope.launch {
            busy = true
            try {
                var rawAttempt: com.google.gson.JsonObject? = null
                if (refreshLaunchUrl != null) {
                    var lastLinkError: CdzInvalidLaunchLinkException? = null
                    try {
                        rawAttempt = api.startAttempt(challenge, allowEmptyFallback = false)
                    } catch (linkErr: CdzInvalidLaunchLinkException) {
                        lastLinkError = linkErr
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "CDZ_SOLVE",
                            "beginAttempt: link rejected on first try ($challenge): ${linkErr.message?.take(160)}"
                        )
                        for (refreshIndex in 0 until 2) {
                            val freshUrl = runCatching { refreshLaunchUrl.invoke() }.getOrNull()
                            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                                "CDZ_SOLVE",
                                "beginAttempt: refresh #${refreshIndex + 1} -> ${if (freshUrl.isNullOrBlank()) "empty" else "ok"}"
                            )
                            if (!freshUrl.isNullOrBlank()) {
                                val freshClient = runCatching {
                                    CdzSolveClient.create(app, sessionManager, freshUrl).also {
                                        it.ensureSession()
                                    }
                                }.getOrNull()
                                if (freshClient != null) {
                                    val freshId = CdzSolveClient.challengeOf(freshClient.pageUrl) ?: challenge
                                    activeStartUrl = freshUrl
                                    client = freshClient
                                    challenge = freshId
                                    try {
                                        rawAttempt = freshClient.startAttempt(freshId, allowEmptyFallback = true)
                                    } catch (retryErr: CdzInvalidLaunchLinkException) {
                                        lastLinkError = retryErr
                                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                                            "CDZ_SOLVE",
                                            "beginAttempt: refreshed link rejected (try ${refreshIndex + 1}): ${retryErr.message?.take(160)}"
                                        )
                                    }
                                    if (rawAttempt != null) break
                                }
                            }
                            if (refreshIndex == 1 && rawAttempt == null) {
                                // Последний шанс на текущем клиенте с fallback-телом.
                                val currentApi = client ?: api
                                try {
                                    rawAttempt = currentApi.startAttempt(challenge, allowEmptyFallback = true)
                                } catch (lastErr: CdzInvalidLaunchLinkException) {
                                    lastLinkError = lastErr
                                }
                            }
                        }
                    }
                    if (rawAttempt == null) {
                        throw CdzInvalidLaunchLinkException(
                            "Ссылка для запуска ЦДЗ не принята сервером (HTTP 422). " +
                                "Обновите страницу домашнего задания и попробуйте снова " +
                                "или откройте тест во встроенном браузере."
                        )
                    }
                } else {
                    rawAttempt = api.startAttempt(challenge, allowEmptyFallback = true)
                }
                val attempt = JSONObject(rawAttempt!!.toString())
                attemptId = attempt.optLong("challenge_attempt_id")
                attemptStartedAt = attempt.optString("challenge_attempt_started_at")
                val parsed = parseTasks(attempt)
                if (parsed.isEmpty()) throw CdzSolveException("В попытке нет заданий.")
                tasks = parsed
                current = 0
                restoreDraft()
                phase = CdzPhase.Game
                val startedAttemptId = attemptId
                viewModelScope.launch { prefillFromPreviousAttempts(parsed, startedAttemptId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (authError: CdzEomAuthRequiredException) {
                requiresEomAuth = true
                val errText = authError.message ?: "Требуется авторизация в Библиотеке МЭШ."
                attemptError = errText
                message = errText
            } catch (failure: Exception) {
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "CDZ_SOLVE",
                    "beginAttempt failed ($challenge): ${failure.javaClass.simpleName}: ${failure.message?.take(220)}"
                )
                val errText = failure.message ?: "Не удалось начать попытку."
                attemptError = errText
                message = errText
            } finally {
                busy = false
            }
        }
    }

    fun selectTask(index: Int) {
        if (index in tasks.indices) current = index
    }

    /**
     * Черновик хранится только в приложении: на сервер уходит лишь
     * [saveCurrent]. Пустой ответ удаляет задание из черновика.
     */
    fun updateAnswer(taskId: Long, answer: JSONObject) {
        draft = if (!hasAnswer(answer)) {
            draft - taskId
        } else {
            draft + (taskId to answer)
        }
        if (taskId in saved) saved = saved - taskId
        persistDraft()
    }

    fun saveCurrent() {
        val task = currentTask ?: return
        if (!isAnswered(task.id)) {
            val materializedOrder = when (task.type) {
                "answer/order" -> {
                    val ids = orderIds(answerOf(task.id), parseOptions(task.answer))
                    if (ids.isEmpty()) null else JSONObject()
                        .put("@answer_type", task.type)
                        .put("ids_order", org.json.JSONArray(ids))
                }
                "answer/order/multiple" -> {
                    val groups = parseOrderMultiple(task.answer)
                    if (groups.isEmpty()) null else orderMultipleAnswer(orderMultipleSelections(answerOf(task.id), groups))
                }
                else -> null
            }
            if (materializedOrder != null && hasAnswer(materializedOrder)) {
                updateAnswer(task.id, materializedOrder)
            } else {
                message = "Выберите ответ или введите текст"
                return
            }
        }
        if (busy) return
        val api = client
        val fiz = fizikonClient
        if (api == null && fiz == null) return
        val answer = answerOf(task.id)
        viewModelScope.launch {
            busy = true
            try {
                if (fiz != null) {
                    fiz.sendAnswer(task.id, answer)
                } else {
                    api!!.sendAnswer(
                        task.id,
                        attemptId,
                        JsonParser.parseString(answer.toString()).asJsonObject
                    )
                }
                saved = saved + task.id
                persistDraft()
                message = "Ответ сохранён на сервере"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: "Не удалось сохранить ответ."
            } finally {
                busy = false
            }
        }
    }

    /**
     * Авторешение только сохраняет ответы на сервере.
     *
     * Попытку здесь и вообще в фоновых/AI-потоках завершать нельзя: это
     * отдельное явное действие пользователя в диалоге подтверждения.
     */
    suspend fun applyAndSaveAiScriptAnswers(
        rawScript: String,
        targetTasks: List<CdzTask> = tasks,
        delayPerTaskSec: Int = 0,
    ): CdzAiBatchSaveReport {
        val api = client
        val fiz = fizikonClient
        if (api == null && fiz == null) {
            return CdzAiBatchSaveReport(
                savedCount = 0,
                totalAttempted = 0,
                warnings = emptyList(),
                fatalError = "Клиент ЦДЗ ещё не инициализирован.",
            )
        }
        if (phase != CdzPhase.Game || attemptId <= 0L || tasks.isEmpty()) {
            return CdzAiBatchSaveReport(
                savedCount = 0,
                totalAttempted = 0,
                warnings = emptyList(),
                fatalError = "Сначала начните или откройте попытку.",
            )
        }
        if (busy) {
            return CdzAiBatchSaveReport(
                savedCount = 0,
                totalAttempted = 0,
                warnings = emptyList(),
                fatalError = "Дождитесь завершения текущего запроса.",
            )
        }

        val parsed = parseAiScriptResponse(rawScript, targetTasks)
        if (parsed.error != null) {
            return CdzAiBatchSaveReport(
                savedCount = 0,
                totalAttempted = parsed.totalInScript,
                warnings = parsed.warnings,
                fatalError = parsed.error,
            )
        }

        val warnings = parsed.warnings.toMutableList()
        val updatedDraft = draft.toMutableMap()
        val updatedSaved = saved.toMutableSet()
        var savedCount = 0
        val taskNumberById = tasks.mapIndexed { idx, task -> task.id to (idx + 1) }.toMap()

        busy = true
        try {
            val entries = parsed.answersByTaskId.entries.toList()
            val totalToSend = entries.size
            entries.forEachIndexed { idx, (taskId, answerJson) ->
                val num = taskNumberById[taskId] ?: (idx + 1)
                if (delayPerTaskSec > 0) {
                    val taskIndex = (taskNumberById[taskId] ?: 1) - 1
                    if (taskIndex in tasks.indices) current = taskIndex
                    val baseSec = if (idx == 0) (delayPerTaskSec / 2).coerceIn(4, 10) else delayPerTaskSec
                    val jitter = (baseSec * 0.25).toInt().coerceAtLeast(1)
                    val waitSec = (baseSec + Random.nextInt(-jitter, jitter + 1)).coerceAtLeast(3)
                    for (rem in waitSec downTo 1) {
                        delayedSendStatus = "Задание $num из ${tasks.size} · отправка через ${rem}с"
                        delay(1000L)
                    }
                    delayedSendStatus = "Сохранение ${idx + 1} из $totalToSend..."
                }
                updatedDraft[taskId] = answerJson
                // При постепенном заполнении показываем ответ в задании сразу,
                // чтобы пользователь видел, как они вставляются по одному.
                if (delayPerTaskSec > 0) {
                    draft = LinkedHashMap(updatedDraft)
                    persistDraft()
                }
                try {
                    if (fiz != null) {
                        fiz.sendAnswer(taskId, answerJson)
                    } else {
                        api!!.sendAnswer(
                            taskId,
                            attemptId,
                            JsonParser.parseString(answerJson.toString()).asJsonObject,
                        )
                    }
                    updatedSaved += taskId
                    savedCount++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    updatedSaved -= taskId
                    warnings += "Задание $num: не удалось сохранить (${failure.message ?: "ошибка сети"})"
                }
                if (delayPerTaskSec > 0) {
                    draft = LinkedHashMap(updatedDraft)
                    saved = updatedSaved.toSet()
                    persistDraft()
                }
            }
            draft = updatedDraft
            saved = updatedSaved
            persistDraft()
        } finally {
            delayedSendStatus = null
            busy = false
        }

        return CdzAiBatchSaveReport(
            savedCount = savedCount,
            totalAttempted = parsed.answersByTaskId.size,
            warnings = warnings,
        )
    }

    fun startAutoFinishIn(hours: Int, minutes: Int, seconds: Int) {
        val totalSec = (hours.coerceAtLeast(0) * 3600L) +
            (minutes.coerceAtLeast(0) * 60L) +
            seconds.coerceAtLeast(0).toLong()
        if (totalSec <= 0L) {
            message = "Укажите время больше 0 секунд"
            return
        }
        launchAutoFinishCountdown(totalSec)
    }

    fun startAutoFinishAtTime(hourOfDay: Int, minute: Int, second: Int) {
        val now = java.util.Calendar.getInstance()
        val target = (now.clone() as java.util.Calendar).apply {
            set(java.util.Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
            set(java.util.Calendar.MINUTE, minute.coerceIn(0, 59))
            set(java.util.Calendar.SECOND, second.coerceIn(0, 59))
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= now.timeInMillis) {
                add(java.util.Calendar.DAY_OF_MONTH, 1)
            }
        }
        val diffSec = ((target.timeInMillis - now.timeInMillis) / 1000L).coerceAtLeast(1L)
        launchAutoFinishCountdown(diffSec)
    }

    private fun launchAutoFinishCountdown(totalSec: Long) {
        autoFinishJob?.cancel()
        autoFinishRemainingSec = totalSec
        autoFinishActive = true
        autoFinishJob = viewModelScope.launch {
            var rem = totalSec
            while (rem > 0L) {
                autoFinishRemainingSec = rem
                delay(1000L)
                rem--
            }
            autoFinishRemainingSec = 0L
            autoFinishActive = false
            if (phase == CdzPhase.Game && !busy) {
                finishAttempt()
            }
        }
    }

    fun cancelAutoFinish() {
        autoFinishJob?.cancel()
        autoFinishJob = null
        autoFinishRemainingSec = 0L
        autoFinishActive = false
    }

    override fun onCleared() {
        autoFinishJob?.cancel()
        super.onCleared()
    }

    fun showHistory() {
        historyVisible = true
        if (historyLoading) return
        val api = client ?: return
        historyLoading = true
        historyError = null
        historyAttempts = historyEntriesFor(readLocalAttempts())
        viewModelScope.launch {
            try {
                val history = JSONObject(api.attemptHistory(challenge).toString())
                val apiAttempts = history.optJSONArray("attempts")
                val remote = mutableListOf<JSONObject>()
                if (apiAttempts != null) {
                    for (i in 0 until apiAttempts.length()) {
                        apiAttempts.optJSONObject(i)?.let { remote += it }
                    }
                }
                val merged = mergeAttempts(remote)
                writeLocalAttempts(merged)
                historyAttempts = historyEntriesFor(merged)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val local = readLocalAttempts()
                if (local.isEmpty()) {
                    historyError = failure.message ?: "Не удалось загрузить историю."
                } else {
                    historyAttempts = historyEntriesFor(local)
                }
            } finally {
                historyLoading = false
            }
        }
    }

    fun dismissHistory() {
        historyVisible = false
    }

    fun finishAttempt() {
        if (busy) return
        val api = client
        val fiz = fizikonClient
        if (api == null && fiz == null) return
        viewModelScope.launch {
            busy = true
            try {
                if (fiz != null) {
                    val summary = fiz.completeAttempt()
                    result = CdzSolveResult(
                        score = summary.optInt("raw", -1),
                        max = summary.optInt("max", -1),
                    )
                    return@launch
                }
                api!!.completeAttempt(challenge)
                // Локальная история не должна терять только что завершённую
                // попытку: серверный список обновляется с задержкой.
                storeLocalAttempt(
                    JSONObject()
                        .put("attempt_id", attemptId)
                        .put("attempt_num", readLocalAttempts().size + 1)
                        .put("start_attempt", attemptStartedAt)
                        .put("complete_attempt", "")
                        .put("got_score", -1)
                        .put("max_score", -1)
                )
                attemptCount = maxOf(attemptCount, readLocalAttempts().size)
                lastAttemptId = null
                val raw = try {
                    JSONObject(api.attemptResult(challenge, attemptId).toString())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    JSONObject()
                }
                val info = raw.optJSONObject("attempt_info")
                if (info != null) storeLocalAttempt(info)
                val score = info?.optInt("got_score", -1) ?: -1
                val max = info?.optInt("max_score", -1) ?: -1
                ru.mesh.expressive.data.local.CdzLocalResultCache.record(
                    context = app,
                    sessionManager = sessionManager,
                    materialUuid = materialUuid,
                    homeworkEntryId = homeworkEntryId,
                    challengeId = challenge.takeIf { it.isNotBlank() }
                        ?: CdzSolveClient.challengeOf(activeStartUrl),
                    attemptId = attemptId,
                    score = score,
                    maxScore = max,
                )
                result = CdzSolveResult(score = score, max = max)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: "Не удалось завершить попытку."
            } finally {
                busy = false
            }
        }
    }

    fun dismissResult() {
        result = null
    }

    fun consumeMessage() {
        message = null
    }

    /**
     * Ищет верные ответы в завершённых попытках, подставляет их только в пустые
     * черновики и сразу сохраняет на сервере: это не локальный черновик.
     */
    private suspend fun prefillFromPreviousAttempts(parsed: List<CdzTask>, targetAttemptId: Long) {
        val api = client ?: return
        if (attemptId != targetAttemptId) return
        if (lastAttemptId == targetAttemptId.toString()) return
        if (attemptCount <= 0 && readLocalAttempts().isEmpty()) return

        val ids = linkedSetOf<Long>()
        readLocalAttempts().asReversed().forEach { item ->
            attemptIdOf(item).takeIf { it > 0L }?.let(ids::add)
        }
        lastAttemptId?.toLongOrNull()?.takeIf { it > 0L }?.let(ids::add)
        val history = try {
            JSONObject(api.attemptHistory(challenge).toString())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        history?.optJSONArray("attempts")?.let { attempts ->
            for (index in 0 until attempts.length()) {
                attempts.optJSONObject(index)?.let { item ->
                    attemptIdOf(item).takeIf { it > 0L }?.let(ids::add)
                }
            }
        }
        ids.remove(targetAttemptId)
        if (ids.isEmpty()) return

        val previous = mutableListOf<CdzResultTask>()
        for (id in ids.sortedDescending().take(maxPrefillAttempts)) {
            val raw = try {
                api.attemptResult(challenge, id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            previous += parseResultTasks(JSONObject(raw.toString()))
            val pending = parsed.count { task ->
                task.serverAnswer == null && task.id !in saved &&
                    !hasAnswer(draft[task.id] ?: JSONObject())
            }
            if (pending == 0) break
            if (prefillAnswers(parsed, previous, draft, saved).size >= pending) break
        }

        val prefills = prefillAnswers(parsed, previous, draft, saved)
        if (prefills.isEmpty()) return
        if (attemptId != targetAttemptId) return

        var applied = 0
        var failed = 0
        busy = true
        try {
            prefills.forEach { (taskId, answer) ->
                if (attemptId != targetAttemptId) return@forEach
                if (taskId in saved || hasAnswer(draft[taskId] ?: JSONObject())) {
                    return@forEach
                }
                try {
                    api.sendAnswer(
                        taskId,
                        targetAttemptId,
                        JsonParser.parseString(answer.toString()).asJsonObject,
                    )
                    // Пока шёл запрос, пользователь мог начать вводить свой
                    // ответ. Не затираем его и не считаем задание сохранённым:
                    // его нужно отправить отдельно.
                    if (!hasAnswer(draft[taskId] ?: JSONObject())) {
                        draft = draft + (taskId to answer)
                        saved = saved + taskId
                        applied++
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed++
                }
            }
        } finally {
            persistDraft()
            busy = false
        }

        message = when {
            applied > 0 && failed > 0 ->
                "Ответы из прошлой попытки сохранены на сервере: $applied. Не удалось: $failed."
            applied > 0 ->
                "Ответы из прошлой попытки сохранены на сервере: $applied."
            failed > 0 ->
                "Не удалось сохранить ответы из прошлой попытки: $failed."
            else -> null
        }
    }

    private fun scopeKey(): String = sessionManager.personId.toString()

    private fun historyKey(): String = "cdz_history_${scopeKey()}_$challenge"

    private fun attemptIdOf(item: JSONObject): Long = item.optLong("attempt_id", 0L)

    private fun readLocalAttempts(): List<JSONObject> {
        val raw = prefs.getString(historyKey(), null).orEmpty()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    private fun writeLocalAttempts(attempts: List<JSONObject>) {
        val array = JSONArray()
        attempts.forEach { array.put(it) }
        prefs.edit().putString(historyKey(), array.toString()).apply()
    }

    private fun storeLocalAttempt(info: JSONObject) {
        val id = attemptIdOf(info)
        if (id <= 0L) return
        val attempts = readLocalAttempts().toMutableList()
        val index = attempts.indexOfFirst { attemptIdOf(it) == id }
        if (index >= 0) attempts[index] = info else attempts += info
        writeLocalAttempts(attempts)
    }

    private fun mergeAttempts(remote: List<JSONObject>): List<JSONObject> {
        val merged = mutableListOf<JSONObject>()
        val seen = mutableSetOf<Long>()
        remote.forEach { item ->
            val id = attemptIdOf(item)
            if (id == 0L || seen.add(id)) merged += item
        }
        readLocalAttempts().forEach { item ->
            val id = attemptIdOf(item)
            if (id == 0L || seen.add(id)) merged += item
        }
        return merged
    }

    private fun historyEntriesFor(attempts: List<JSONObject>): List<CdzHistoryEntry> =
        attempts.mapNotNull { item ->
            val id = attemptIdOf(item)
            if (id <= 0L) return@mapNotNull null
            CdzHistoryEntry(
                attemptId = id,
                number = item.optInt("attempt_num", 0),
                startedAt = item.optString("start_attempt"),
                completedAt = item.optString("complete_attempt"),
                score = item.optDouble("got_score", -1.0),
                maxScore = item.optDouble("max_score", -1.0),
            )
        }

    private fun draftKey(): String =
        "cdz_draft_${scopeKey()}_${challenge}_$attemptId"

    private fun restoreDraft() {
        val raw = prefs.getString(draftKey(), null)
        val local = runCatching { JSONObject(raw.orEmpty()) }.getOrDefault(JSONObject())
        val localSaved = prefs.getString("${draftKey()}_saved", null)
            .orEmpty()
            .split(',')
            .mapNotNull { it.toLongOrNull() }
            .toSet()

        val answers = LinkedHashMap<Long, JSONObject>()
        val savedIds = linkedSetOf<Long>()
        tasks.forEach { task ->
            val localAnswer = local.optJSONObject(task.id.toString())
            when {
                localAnswer != null -> {
                    answers[task.id] = localAnswer
                    if (task.id in localSaved) savedIds += task.id
                }
                task.serverAnswer != null -> {
                    answers[task.id] = task.serverAnswer
                    savedIds += task.id
                }
            }
        }
        draft = answers
        saved = savedIds
    }

    private fun persistDraft() {
        val json = JSONObject()
        draft.forEach { (taskId, answer) -> json.put(taskId.toString(), answer) }
        prefs.edit()
            .putString(draftKey(), json.toString())
            .putString("${draftKey()}_saved", saved.joinToString(","))
            .apply()
    }

    class Factory(
        private val app: Application,
        private val sessionManager: SessionManager,
        private val url: String,
        private val refreshLaunchUrl: (suspend () -> String?)? = null,
        private val materialUuid: String? = null,
        private val homeworkEntryId: Long? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(CdzSolveViewModel::class.java))
            return CdzSolveViewModel(
                app = app,
                sessionManager = sessionManager,
                startUrl = url,
                refreshLaunchUrl = refreshLaunchUrl,
                materialUuid = materialUuid,
                homeworkEntryId = homeworkEntryId,
            ) as T
        }
    }
}

data class CdzAiBatchSaveReport(
    val savedCount: Int,
    val totalAttempted: Int,
    val warnings: List<String>,
    val fatalError: String? = null,
)