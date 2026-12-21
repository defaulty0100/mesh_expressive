package ru.mesh.expressive.data.repository

import okhttp3.MediaType.Companion.toMediaType

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import ru.mesh.expressive.core.SoftSkillsPeriods
import ru.mesh.expressive.data.local.SessionManager
import ru.mesh.expressive.data.model.*
import ru.mesh.expressive.data.remote.*
import ru.mesh.expressive.util.groupVisitsByDate
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

data class AutoCompleteResult(
    val completedCount: Int,
    val totalStarsEarned: Int,
    val message: String
)

internal data class ParsedHomeworkMaterialsAmount(
    val hasDigitalTest: Boolean,
    val refs: List<HomeworkMaterialRef>,
    val totalCount: Int
)

internal fun isExplicitDigitalTest(
    type: String?,
    typeName: String?,
    actionId: Int? = null
): Boolean {
    if (actionId == 1) return true
    val normType = type.orEmpty().trim().lowercase()
    val normTypeName = typeName.orEmpty().trim().lowercase()
    return normType in DIGITAL_TEST_MATERIAL_TYPES ||
        normType.contains("test") ||
        normType.contains("digital_teacher") ||
        normType.contains("smart_task") ||
        normType.contains("partner") ||
        normType.contains("fizikon") ||
        normType.contains("physicon") ||
        normTypeName.contains("тест") ||
        normTypeName.contains("кратковремен") ||
        normTypeName.contains("цдз") ||
        normTypeName.contains("цифровой учитель") ||
        normTypeName.contains("облако знаний") ||
        normTypeName.contains("облака знаний") ||
        normTypeName.contains("физкон")
}

/** «Облако знаний» не поддерживается нативно и всегда открывается в WebView. */
internal fun isCloudKnowledgeMaterial(
    type: String? = null,
    typeName: String? = null,
    title: String? = null,
    url: String? = null,
): Boolean {
    val values = listOf(type, typeName, title, url)
    return values.any { value ->
        val low = value.orEmpty().lowercase()
        low.contains("fizikon") ||
            low.contains("physicon") ||
            low.contains("облако знаний") ||
            low.contains("облака знаний") ||
            low.contains("физкон")
    }
}

internal fun partitionTestAndFileMaterials(
    files: List<LessonMaterialItem>,
    tests: List<LessonMaterialItem>
): Pair<List<LessonMaterialItem>, List<LessonMaterialItem>> {
    val normalizedFiles = mutableListOf<LessonMaterialItem>()
    val normalizedTests = mutableListOf<LessonMaterialItem>()
    tests.forEach { item ->
        if (item.isLessonMaterial) {
            normalizedFiles.add(if (item.isFile) item else item.copy(isFile = true))
        } else {
            normalizedTests.add(if (item.isFile) item.copy(isFile = false) else item)
        }
    }
    files.forEach { item ->
        if (!item.isLessonMaterial && isExplicitDigitalTest(type = null, typeName = item.typeName)) {
            normalizedTests.add(item.copy(isFile = false))
        } else {
            normalizedFiles.add(item)
        }
    }
    val dedupKey: (LessonMaterialItem) -> String = { item ->
        item.materialUuid?.takeIf { it.isNotBlank() }?.let { "uuid_$it" }
            ?: "${item.title.trim().lowercase()}_${item.url?.trim().orEmpty()}"
    }
    val dedupedTests = normalizedTests
        .sortedByDescending { it.homeworkEntryId != null }
        .distinctBy(dedupKey)
    return normalizedFiles.distinctBy(dedupKey) to dedupedTests
}

internal fun isDigitalTestMaterial(
    isHomeworkMaterial: Boolean,
    selectedMode: String?,
    type: String,
    typeName: String,
    actionName: String,
    title: String,
    actionId: Int? = null
): Boolean {
    // Материалы из details.additional_materials (purpose = "for_lesson") относятся к самому уроку,
    // а не к домашнему заданию — официальный клиент не считает их прикреплёнными тестами ЦДЗ.
    if (!isHomeworkMaterial) return false

    val mode = selectedMode.orEmpty().trim().lowercase()
    if (mode == "homework_creation") return false
    if (isExplicitDigitalTest(type, typeName, actionId)) return true

    if (type in LESSON_SCENARIO_MATERIAL_TYPES) return false
    if (actionName.contains("изучить")) return false
    if (mode == "execute") return true

    val hasActionOrTestHint = title.contains("тест") ||
        typeName.contains("тест") ||
        typeName.contains("цифровой учитель") ||
        actionName.contains("пройти") ||
        actionName.contains("выполнить")
    if (hasActionOrTestHint) return true

    if (mode == "learn") return false
    return false
}

internal fun parseHomeworkMaterialsAmount(
    materialsAmount: com.google.gson.JsonElement?,
    homeworkEntryStudentId: Long?
): ParsedHomeworkMaterialsAmount {
    if (materialsAmount == null || !materialsAmount.isJsonArray) {
        return ParsedHomeworkMaterialsAmount(false, emptyList(), 0)
    }
    var hasDigitalTest = false
    var totalCount = 0
    val refs = mutableListOf<HomeworkMaterialRef>()
    try {
        for (el in materialsAmount.asJsonArray) {
            if (!el.isJsonObject) {
                totalCount += 1
                continue
            }
            val obj = el.asJsonObject
            val mode = obj.get("selected_mode")
                ?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val uuidsArr = obj.get("uuids")
                ?.takeIf { it.isJsonArray }?.asJsonArray
            val amount = obj.get("amount")
                ?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
            val uuids = uuidsArr?.mapNotNull { u ->
                u.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() }
            }.orEmpty()

            totalCount += when {
                uuids.isNotEmpty() -> uuids.size
                amount > 0 -> amount
                else -> 1
            }

            if (mode.equals("execute", ignoreCase = true) && (uuids.isNotEmpty() || amount > 0)) {
                hasDigitalTest = true
            }

            val resolvedMode = mode.ifBlank { "learn" }
            uuids.forEach { uuid ->
                refs.add(
                    HomeworkMaterialRef(
                        uuid = uuid,
                        selectedMode = resolvedMode,
                        homeworkEntryStudentId = homeworkEntryStudentId
                    )
                )
            }
        }
    } catch (_: Exception) {}
    return ParsedHomeworkMaterialsAmount(
        hasDigitalTest = hasDigitalTest,
        refs = refs.distinctBy { "${it.uuid}_${it.selectedMode}" },
        totalCount = totalCount
    )
}

internal fun mergeHomeworkLists(
    primaryHwList: List<HomeworkItem>,
    extraHwList: List<HomeworkItem>
): List<HomeworkItem> {
    val merged = linkedMapOf<String, HomeworkItem>()
    val entryIdToKey = mutableMapOf<Long, String>()
    val lessonSubjectToKey = mutableMapOf<Pair<Long, String>, String>()
    val subjectDateDescs = mutableMapOf<Pair<String, String>, MutableSet<String>>()
    val primaryBySubjectDate = mutableMapOf<Pair<String, String>, MutableList<String>>()

    fun normalizeHwText(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase()

    fun normalizeIsoDate(raw: String): String =
        raw.substringBefore("T").substringBefore(" ").trim()

    fun isCombinedDuplicate(item: HomeworkItem, subjectKey: Pair<String, String>): Boolean {
        val existingDescs = subjectDateDescs[subjectKey] ?: return false
        if (existingDescs.isEmpty()) return false
        val normFull = normalizeHwText(item.description)
        if (normFull.isBlank() || normFull in existingDescs) return true
        val parts = item.description.split(Regex("[;\n\r]+"))
            .map { normalizeHwText(it) }
            .filter { it.isNotBlank() }
        if (parts.size >= 2 && parts.all { part ->
                part in existingDescs || existingDescs.any { ex -> ex.contains(part) || part.contains(ex) }
            }
        ) {
            return true
        }
        val matchedCount = existingDescs.count { ex -> ex.length >= 3 && normFull.contains(ex) }
        if (matchedCount >= 2) {
            var remainder = normFull
            existingDescs.sortedByDescending { it.length }.forEach { ex ->
                if (ex.length >= 3) remainder = remainder.replace(ex, "")
            }
            if (remainder.replace(Regex("[\\s;,.•·\\-]+"), "").isBlank()) {
                return true
            }
        }
        return false
    }

    fun upsertItem(item: HomeworkItem, isPrimary: Boolean) {
        val dateKey = normalizeIsoDate(item.rawTargetDate.ifBlank { item.rawDueDate })
        val subjectNorm = item.subject.trim().lowercase()
        val subjectDateKey = subjectNorm to dateKey
        val entryId = item.homeworkEntryStudentId?.takeIf { it > 0L }
        val lessonKey = item.lessonId?.takeIf { it > 0L }?.let { it to subjectNorm }
        val fallbackKey = "${subjectNorm}_${normalizeHwText(item.description)}_$dateKey"

        // Если элемент из вторичного источника (eventcalendar) без entryId, но primaryHwList
        // уже содержит ДЗ по этому предмету на эту дату, не создаём дубль при изменении текста ДЗ.
        if (!isPrimary && entryId == null) {
            val primaryKeys = primaryBySubjectDate[subjectDateKey]
            if (!primaryKeys.isNullOrEmpty()) {
                if (primaryKeys.size == 1) {
                    val pk = primaryKeys.first()
                    val existing = merged[pk]
                    if (existing != null) {
                        merged[pk] = existing.copy(
                            homeworkEntryId = existing.homeworkEntryId ?: item.homeworkEntryId,
                            lessonId = existing.lessonId ?: item.lessonId,
                            hasDigitalTest = existing.hasDigitalTest || item.hasDigitalTest,
                            digitalTestUrl = existing.digitalTestUrl ?: item.digitalTestUrl,
                            materialsCount = maxOf(existing.materialsCount, item.materialsCount),
                            materialRefs = existing.materialRefs?.takeIf { it.isNotEmpty() } ?: item.materialRefs,
                            type = existing.type ?: item.type
                        )
                    }
                }
                return
            }
        }

        val existingKey = (entryId?.let { entryIdToKey[it] })
            ?: (if (entryId == null) lessonKey?.let { lessonSubjectToKey[it] } else null)
            ?: fallbackKey

        val existing = merged[existingKey]
        if (existing == null) {
            if (entryId == null && isCombinedDuplicate(item, subjectDateKey)) {
                return
            }
            merged[existingKey] = item
            if (entryId != null) entryIdToKey[entryId] = existingKey
            if (lessonKey != null) lessonSubjectToKey.putIfAbsent(lessonKey, existingKey)
            if (isPrimary && dateKey.isNotBlank()) {
                primaryBySubjectDate.getOrPut(subjectDateKey) { mutableListOf() }.add(existingKey)
            }
            val normDesc = normalizeHwText(item.description)
            if (normDesc.isNotBlank()) {
                subjectDateDescs.getOrPut(subjectDateKey) { mutableSetOf() }.add(normDesc)
            }
        } else {
            merged[existingKey] = existing.copy(
                lessonId = existing.lessonId ?: item.lessonId,
                homeworkEntryStudentId = existing.homeworkEntryStudentId ?: item.homeworkEntryStudentId,
                homeworkEntryId = existing.homeworkEntryId ?: item.homeworkEntryId,
                isDone = existing.isDone || item.isDone,
                hasDigitalTest = existing.hasDigitalTest || item.hasDigitalTest,
                digitalTestUrl = existing.digitalTestUrl ?: item.digitalTestUrl,
                materialsCount = maxOf(existing.materialsCount, item.materialsCount),
                materialRefs = existing.materialRefs?.takeIf { it.isNotEmpty() } ?: item.materialRefs,
                type = existing.type ?: item.type
            )
            if (entryId != null) entryIdToKey[entryId] = existingKey
        }
    }

    primaryHwList.forEach { upsertItem(it, isPrimary = true) }
    extraHwList.forEach { upsertItem(it, isPrimary = false) }
    return merged.values.toList()
}

/**
 * Определяет, является ли запись из рейтинга/списка класса текущим пользователем.
 * Сравнивает по gamificationId и profileId; сравнение по ФИО (имя + фамилия) используется
 * только как fallback, когда оба идентификатора отсутствуют.
 */
internal fun isCurrentUserRatingItem(
    item: PersonRatingItem,
    myGamifId: String,
    myProfileId: Long,
    myFirstName: String,
    myLastName: String
): Boolean {
    if (myGamifId.isNotBlank() && item.gamificationId.equals(myGamifId, ignoreCase = true)) {
        return true
    }
    if (myProfileId > 0L && item.profileId == myProfileId) {
        return true
    }
    if (myGamifId.isBlank() && myProfileId <= 0L &&
        myFirstName.isNotBlank() && myLastName.isNotBlank()
    ) {
        return item.firstName.trim().equals(myFirstName.trim(), ignoreCase = true) &&
            item.lastName.trim().equals(myLastName.trim(), ignoreCase = true)
    }
    return false
}

object DemoMockDataProvider {
    val studentProfile = StudentProfile(
        id = "demo_student_1",
        personId = 999001L,
        contingentGuid = "00000000-0000-0000-0000-000000000001",
        classUid = "demo_class_uid_1",
        classUnitId = 10001L,
        classLevelId = 8,
        firstName = "Алексей",
        lastName = "Смирнов",
        middleName = "Иванович",
        className = "8-Б",
        schoolName = "ГБОУ Лицей № 1580",
        gpa = 4.67
    )

    val scheduleToday = listOf(
        LessonScheduleItem(
            id = "demo_1",
            subject = "Алгебра",
            lessonNumber = 1,
            startTime = "08:30",
            endTime = "09:15",
            room = "Каб. 304",
            teacherName = "Иванова Е.А.",
            mark = 5,
            rawMark = "5*",
            isPointCorrected = true,
            hasCorrection = true,
            markWeight = 1.5,
            markControlForm = "Контрольная работа",
            markComment = "Работа пересдана, точка исправлена на отлично",
            homework = "№ 244 (а, б), № 248"
        ),
        LessonScheduleItem(
            id = "demo_2",
            subject = "Физика",
            lessonNumber = 2,
            startTime = "09:30",
            endTime = "10:15",
            room = "Каб. 210",
            teacherName = "Петров С.В.",
            homework = "Параграф 14, вопросы 1-5"
        ),
        LessonScheduleItem(
            id = "demo_3",
            subject = "Русский язык",
            lessonNumber = 3,
            startTime = "10:35",
            endTime = "11:20",
            room = "Каб. 412",
            teacherName = "Смирнова О.Н.",
            mark = 4,
            homework = "Упр. 118 по заданию"
        ),
        LessonScheduleItem(
            id = "demo_4",
            subject = "Литература",
            lessonNumber = 4,
            startTime = "11:40",
            endTime = "12:25",
            room = "Каб. 412",
            teacherName = "Смирнова О.Н.",
            homework = "Читать гл. 3-4"
        ),
        LessonScheduleItem(
            id = "demo_5",
            subject = "История",
            lessonNumber = 5,
            startTime = "12:45",
            endTime = "13:30",
            room = "Каб. 108",
            teacherName = "Ковалев Д.М.",
            mark = 5,
            homework = "Конспект в тетради"
        ),
        LessonScheduleItem(
            id = "demo_pt",
            subject = "Химия",
            lessonNumber = 6,
            startTime = "13:45",
            endTime = "14:30",
            room = "Каб. 302",
            teacherName = "Морозова Т.В.",
            rawMark = "•",
            isPoint = true,
            pointDate = "2026-12-15",
            markControlForm = "Самостоятельная работа",
            homework = "Таблица растворимости"
        )
    )

    val homeworkList = listOf(
        HomeworkItem(
            id = "hw_1",
            subject = "Алгебра",
            description = "№ 244 (а, б), № 248 на стр. 62",
            date = "18 августа",
            dueDate = "19 августа",
            isDone = false
        ),
        HomeworkItem(
            id = "hw_2",
            subject = "Физика",
            description = "Параграф 14, ответить на вопросы в конце",
            date = "18 августа",
            dueDate = "19 августа",
            isDone = true
        )
    )

    val subjectSummaries = listOf(
        SubjectSummary(
            subject = "Алгебра",
            averageMark = 4.80,
            finalMark = "5",
            marks = listOf(
                MarkItem(
                    id = "m1",
                    subject = "Алгебра",
                    value = 5,
                    rawValue = "5*",
                    weight = 1.5,
                    date = "15.08",
                    topic = "Квадратные уравнения",
                    controlFormName = "Контрольная работа",
                    comment = "Работа пересдана, точка закрыта на отлично",
                    isPointCorrected = true,
                    hasCorrection = true
                ),
                MarkItem(id = "m2", subject = "Алгебра", value = 5, weight = 1.5, date = "12.08", topic = "Контрольная работа", isExam = true),
                MarkItem(id = "m3", subject = "Алгебра", value = 4, weight = 1.0, date = "08.08", topic = "Самостоятельная работа"),
                MarkItem(
                    id = "m_pt",
                    subject = "Алгебра",
                    value = 0,
                    rawValue = ".",
                    weight = 1.0,
                    date = "18.08",
                    topic = "Тест по формулам",
                    isPoint = true,
                    pointDate = "2026-12-15"
                )
            ),
            periods = listOf(
                SubjectPeriodInfo(title = "1 четверть", average = 4.80, value = "4.80", fixedValue = "5"),
                SubjectPeriodInfo(title = "2 четверть", average = 4.75, value = "4.75", fixedValue = null)
            ),
            targetMark = 4.60,
            teacher = "Иванова Е.А."
        ),
        SubjectSummary(
            subject = "Физическая культура",
            averageMark = 0.0,
            finalMark = "З",
            marks = listOf(
                MarkItem(id = "m_pe1", subject = "Физическая культура", value = 5, rawValue = "З", weight = 1.0, date = "14.08", topic = "Нормативы ГТО")
            ),
            periods = listOf(
                SubjectPeriodInfo(title = "1 четверть", average = 0.0, value = "", fixedValue = "З"),
                SubjectPeriodInfo(title = "2 четверть", average = 0.0, value = "", fixedValue = null)
            ),
            teacher = "Семенов В.А."
        ),
        SubjectSummary(
            subject = "Изобразительное искусство",
            averageMark = 0.0,
            finalMark = "А",
            marks = listOf(
                MarkItem(id = "m_art1", subject = "Изобразительное искусство", value = 5, rawValue = "А", weight = 1.0, date = "13.08", topic = "Натюрморт акварелью")
            ),
            periods = listOf(
                SubjectPeriodInfo(title = "1 четверть", average = 0.0, value = "", fixedValue = "А"),
                SubjectPeriodInfo(title = "2 четверть", average = 0.0, value = "", fixedValue = null)
            ),
            teacher = "Кузнецова Е.П."
        ),
        SubjectSummary(
            subject = "ОБЖ",
            averageMark = 0.0,
            finalMark = "ОСВ",
            marks = emptyList(),
            periods = listOf(
                SubjectPeriodInfo(title = "1 четверть", average = 0.0, value = "", fixedValue = "ОСВ")
            ),
            teacher = "Громов А.С."
        ),
        SubjectSummary(
            subject = "Физика",
            averageMark = 4.50,
            finalMark = "4",
            marks = listOf(
                MarkItem(id = "m4", subject = "Физика", value = 5, weight = 1.0, date = "14.08", topic = "Законы Ньютона"),
                MarkItem(id = "m5", subject = "Физика", value = 4, weight = 1.0, date = "10.08", topic = "Лабораторная работа")
            ),
            periods = listOf(
                SubjectPeriodInfo(title = "1 четверть", average = 4.50, value = "4.50", fixedValue = "4")
            ),
            targetMark = 4.60,
            teacher = "Петров С.В."
        ),
        SubjectSummary(
            subject = "Русский язык",
            averageMark = 4.70,
            finalMark = "5",
            marks = listOf(
                MarkItem(id = "m6", subject = "Русский язык", value = 5, weight = 1.0, date = "16.08", topic = "Причастный оборот"),
                MarkItem(id = "m7", subject = "Русский язык", value = 4, weight = 1.0, date = "11.08", topic = "Диктант")
            ),
            periods = listOf(
                SubjectPeriodInfo(title = "1 четверть", average = 4.70, value = "4.70", fixedValue = "5")
            ),
            targetMark = 4.60,
            teacher = "Смирнова О.Н."
        )
    )

    val gamificationProfile = GamificationProfile(
        id = 10001L,
        gamificationId = "DEMO1001",
        coinsCount = 50,
        coinsSpent = 120,
        level = 3,
        currentXp = 450,
        nextLevelXp = 1000,
        dailyGiftAvailable = true,
        infiniteStarsOverride = false
    )

    val starLeaders = listOf(
        StarLeaderItem(rank = 1, name = "Алексей Смирнов (Вы)", className = "8-Б", spentStars = 120, gamificationId = "DEMO1001", isCurrentUser = true),
        StarLeaderItem(rank = 2, name = "Дарья В.", className = "8-Б", spentStars = 80, gamificationId = "DEMO1002"),
        StarLeaderItem(rank = 3, name = "Иван К.", className = "8-Б", spentStars = 50, gamificationId = "DEMO1003"),
        StarLeaderItem(rank = 4, name = "Мария П.", className = "8-Б", spentStars = 30, gamificationId = "DEMO1004"),
        StarLeaderItem(rank = 5, name = "Никита С.", className = "8-Б", spentStars = 0, gamificationId = "DEMO1005")
    )

    val classmates = listOf(
        ClassmateItem(profileId = 1L, gamificationId = "DEMO1001", firstName = "Алексей", lastName = "Смирнов", rank = 1, spentStars = 120, isCurrentUser = true),
        ClassmateItem(profileId = 2L, gamificationId = "DEMO1002", firstName = "Дарья", lastName = "Васильева", rank = 2, spentStars = 80, isBirthdayToday = true),
        ClassmateItem(profileId = 3L, gamificationId = "DEMO1003", firstName = "Иван", lastName = "Кузнецов", rank = 3, spentStars = 50),
        ClassmateItem(profileId = 4L, gamificationId = "DEMO1004", firstName = "Мария", lastName = "Попова", rank = 4, spentStars = 30),
        ClassmateItem(profileId = 5L, gamificationId = "DEMO1005", firstName = "Никита", lastName = "Соколов", rank = 5, spentStars = 0)
    )

    val rewards = listOf(
        RewardItem(id = "306", title = "Брдыщ", costStars = 150, remainingStock = 3352, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Brdish_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Brdish_160.png"),
        RewardItem(id = "305", title = "Манул", costStars = 250, remainingStock = 3266, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Manul_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Manul_kid_1600.png"),
        RewardItem(id = "304", title = "Черемша", costStars = 250, remainingStock = 4525, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Cheremsha_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Cheremsha_160.png"),
        RewardItem(id = "303", title = "Гиацинт", costStars = 200, remainingStock = 2547, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Гиацинт.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Гиацинт_160.png"),
        RewardItem(id = "302", title = "Робот на ДР", costStars = 200, remainingStock = 3354, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Robot_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Robot_kid_160.png"),
        RewardItem(id = "301", title = "НЛО и Корова", costStars = 200, remainingStock = 2525, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/NLO_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/NLO_kid_160.png"),
        RewardItem(id = "300", title = "Сова МЭШ", costStars = 200, remainingStock = 3990, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Owl_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Owl_kid_160.png"),
        RewardItem(id = "298", title = "Гитара", costStars = 200, remainingStock = 3765, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Guitar_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Guitar_kid_160.png"),
        RewardItem(id = "297", title = "Дракон", costStars = 200, remainingStock = 3906, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Dinosaur_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Dinosaur_kid_160.png"),
        RewardItem(id = "296", title = "Гусь", costStars = 200, remainingStock = 1179, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Goose_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Goose_kid_160.png"),
        RewardItem(id = "295", title = "Котик с флагом", costStars = 200, remainingStock = 3949, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Cat_flag_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Cat_flag_kid_160.png"),
        RewardItem(id = "294", title = "Капибара в ванной", costStars = 200, remainingStock = 3105, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Capibara_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Capibara_kid_160.png"),
        RewardItem(id = "293", title = "Кактус", costStars = 200, remainingStock = 4367, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Cactus_kid_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Cactus_kid_160.png"),
        RewardItem(id = "281", title = "Баскетбол", costStars = 20, remainingStock = 179, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Basketball.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Basketball_160.png"),
        RewardItem(id = "60", title = "Геймпад", costStars = 25, remainingStock = 131002, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Joystick_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Joystick_160.png"),
        RewardItem(id = "59", title = "Футбол", costStars = 25, remainingStock = 127402, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Football_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Football_160.png"),
        RewardItem(id = "56", title = "Холодная роза", costStars = 30, remainingStock = 19248, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/Frozen_Rose_160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Frozen_Rose_160.png"),
        RewardItem(id = "46", title = "Букет", costStars = 25, remainingStock = 101291, animationUrl = "https://school.mos.ru/storage/gamification/rewards/animations/flower-160.webp", iconName = "https://school.mos.ru/storage/gamification/rewards/images/small/Floweer_160.png")
    )

    val works = listOf(
        WorkItem(id = "w_1", title = "ЦДЗ: Проверочный тест по алгебре", description = "Выполнить интерактивное тестирование", rewardStars = 50, state = "ACCESSIBLE", isPointsAvailable = true),
        WorkItem(id = "w_2", title = "ЦДЗ: Лабораторный опрос по физике", description = "Ответить на вопросы к уроку", rewardStars = 50, state = "ACCESSIBLE", isPointsAvailable = true)
    )

    val mealsBalance = MealsBalance(
        clientBalanceRub = 150.00,
        dailyLimitRub = 300.00,
        hotMealSubscribed = true,
        cardId = "770012345",
        transactions = listOf(
            MealTransaction(id = "tx1", title = "Буфет (Обед комплексный)", amountRub = 120.00, timestamp = "18.08 12:10", isDebit = true),
            MealTransaction(id = "tx2", title = "Пополнение счета", amountRub = 500.00, timestamp = "17.08 18:40", isDebit = false)
        )
    )

    val ratingInfo = RatingInfo(classRank = 3, totalInClass = 28, parallelRank = 12, totalInParallel = 115, score = 88, rankChange = 2)

    val attendance = AttendanceSummary(
        totalLessons = 48,
        attendedLessons = 46,
        excusedAbsences = 2,
        unexcusedAbsences = 0,
        percentage = 95.8,
        emiasCertificates = listOf(
            EmiasRecord(
                id = "3829104",
                certificateNumber = "Справка 095/у №3829104",
                clinicName = "Детская городская поликлиника №125 ДЗМ",
                startDate = "2026-01-15",
                endDate = "2026-01-22",
                diagnosis = "ОРВИ, острый ринофарингит",
                physicalCultureExemptionUntil = "2026-02-05",
                status = "Действительна"
            )
        ),
        visits = listOf(
            SchoolVisitRecord(
                date = "Сегодня, 3 сентября",
                timeIn = "08:14",
                timeOut = "15:20",
                duration = "7 ч 6 мин",
                isCurrentlyInSchool = false
            ),
            SchoolVisitRecord(
                date = "Вчера, 2 сентября",
                timeIn = "08:22",
                timeOut = "14:45",
                duration = "6 ч 23 мин",
                isCurrentlyInSchool = false
            ),
            SchoolVisitRecord(
                date = "Понедельник, 1 сентября",
                timeIn = "08:30",
                timeOut = "12:15",
                duration = "3 ч 45 мин",
                isCurrentlyInSchool = false
            )
        )
    )
}

class MeshRepository(val sessionManager: SessionManager) {

    internal val _studentProfile = MutableStateFlow(StudentProfile())
    val studentProfile: StateFlow<StudentProfile> = _studentProfile.asStateFlow()

    internal val _childrenList = MutableStateFlow<List<ChildProfileSummary>>(sessionManager.cachedChildrenList.orEmpty())
    val childrenList: StateFlow<List<ChildProfileSummary>> = _childrenList.asStateFlow()

    internal val _isParentAccount = MutableStateFlow(sessionManager.isParentAccount)
    val isParentAccount: StateFlow<Boolean> = _isParentAccount.asStateFlow()

    internal val _weekSchedule = MutableStateFlow<Map<String, List<LessonScheduleItem>>>(emptyMap())
    val weekSchedule: StateFlow<Map<String, List<LessonScheduleItem>>> = _weekSchedule.asStateFlow()

    /**
     * Кэш ФИО учителя / замены / отмены из web-расписания.
     *
     * Учителя уже сохраняются в кэше расписания приложения
     * (`sessionManager.cachedWeekSchedule`), поэтому web дёргаем только для
     * дней, где ФИО ещё нет, и переиспользуем ответы между обновлениями.
     */
    private data class WebScheduleDay(
        val fetchedAtMs: Long,
        val lessons: Map<String, WebScheduleLesson>
    )

    private val webScheduleCache =
        java.util.concurrent.ConcurrentHashMap<String, WebScheduleDay>()

    private val webScheduleTtlMs = 30 * 60 * 1000L

    internal val _scheduleToday = MutableStateFlow<List<LessonScheduleItem>>(emptyList())
    val scheduleToday: StateFlow<List<LessonScheduleItem>> = _scheduleToday.asStateFlow()

    internal val _scheduleTomorrow = MutableStateFlow<List<LessonScheduleItem>>(emptyList())
    val scheduleTomorrow: StateFlow<List<LessonScheduleItem>> = _scheduleTomorrow.asStateFlow()

    internal val _homeworkList = MutableStateFlow<List<HomeworkItem>>(emptyList())
    val homeworkList: StateFlow<List<HomeworkItem>> = _homeworkList.asStateFlow()

    internal val _subjectSummaries = MutableStateFlow<List<SubjectSummary>>(emptyList())
    val subjectSummaries: StateFlow<List<SubjectSummary>> = _subjectSummaries.asStateFlow()

    internal val _gamificationProfile = MutableStateFlow(GamificationProfile())
    internal var realCoinsCount: Int? = null
    val gamificationProfile: StateFlow<GamificationProfile> = _gamificationProfile.asStateFlow()

    internal val _starLeaders = MutableStateFlow<List<StarLeaderItem>>(emptyList())
    val starLeaders: StateFlow<List<StarLeaderItem>> = _starLeaders.asStateFlow()

    internal val _classmates = MutableStateFlow<List<ClassmateItem>>(emptyList())
    val classmates: StateFlow<List<ClassmateItem>> = _classmates.asStateFlow()

    internal val _isClassmatesLoading = MutableStateFlow(false)
    val isClassmatesLoading: StateFlow<Boolean> = _isClassmatesLoading.asStateFlow()

    internal val launchUrlCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    internal val materialToHomeworkEntryCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
    internal val entryStudentToHomeworkEntryCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    internal val challengeToMaterialEntryCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    @Volatile
    private var eventsFeedBackoffUntilMs: Long = 0L

    internal val _rewards = MutableStateFlow<List<RewardItem>>(DemoMockDataProvider.rewards)
    val rewards: StateFlow<List<RewardItem>> = _rewards.asStateFlow()

    internal val _profileRewards = MutableStateFlow<List<ProfileRewardItem>>(emptyList())
    val profileRewards: StateFlow<List<ProfileRewardItem>> = _profileRewards.asStateFlow()

    internal val _works = MutableStateFlow<List<WorkItem>>(emptyList())
    val works: StateFlow<List<WorkItem>> = _works.asStateFlow()

    internal val _ratingInfo = MutableStateFlow(RatingInfo())
    val ratingInfo: StateFlow<RatingInfo> = _ratingInfo.asStateFlow()

    internal val _academicClassRanks = MutableStateFlow<List<AcademicClassRankItem>>(emptyList())
    val academicClassRanks: StateFlow<List<AcademicClassRankItem>> = _academicClassRanks.asStateFlow()

    internal val _collegeStudentCard = MutableStateFlow<StudentCardDTO?>(null)
    val collegeStudentCard: StateFlow<StudentCardDTO?> = _collegeStudentCard.asStateFlow()

    internal val _collegeStudentCardQr = MutableStateFlow<StudentCardQrDTO?>(null)
    val collegeStudentCardQr: StateFlow<StudentCardQrDTO?> = _collegeStudentCardQr.asStateFlow()

    internal val _isCollegeStudentCardLoading = MutableStateFlow(false)
    val isCollegeStudentCardLoading: StateFlow<Boolean> = _isCollegeStudentCardLoading.asStateFlow()

    internal val _collegeStudentCardNotFound = MutableStateFlow(false)
    val collegeStudentCardNotFound: StateFlow<Boolean> = _collegeStudentCardNotFound.asStateFlow()

    internal val _collegeStudentCardError = MutableStateFlow<String?>(null)
    val collegeStudentCardError: StateFlow<String?> = _collegeStudentCardError.asStateFlow()

    internal val _collegeAttestations = MutableStateFlow<Map<String, AttestationResponseDTO>>(emptyMap())
    val collegeAttestations: StateFlow<Map<String, AttestationResponseDTO>> = _collegeAttestations.asStateFlow()

    internal val _isCollegeAttestationLoading = MutableStateFlow(false)
    val isCollegeAttestationLoading: StateFlow<Boolean> = _isCollegeAttestationLoading.asStateFlow()

    internal val _collegeAttestationError = MutableStateFlow<String?>(null)
    val collegeAttestationError: StateFlow<String?> = _collegeAttestationError.asStateFlow()

    internal val _cachedSubjectRanksMap = java.util.concurrent.ConcurrentHashMap<Long, List<AcademicClassRankItem>>()
    internal val _cachedLessonRanksMap = java.util.concurrent.ConcurrentHashMap<String, List<AcademicClassRankItem>>()
    internal val personDataNameCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile internal var isGamificationProfileEndpointUnavailable = false

    internal data class ResolvedClassmateIdentity(
        val displayName: String,
        val gamificationId: String,
        val profileId: Long
    )

    private fun extractPersonNameFromJson(el: com.google.gson.JsonElement?): String {
        val root = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return ""
        val obj = listOf("person", "data", "payload", "profile")
            .firstNotNullOfOrNull { key -> root.get(key)?.takeIf { it.isJsonObject }?.asJsonObject }
            ?: root
        val ln = (obj.get("last_name") ?: obj.get("lastName"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        val fn = (obj.get("first_name") ?: obj.get("firstName"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        val fullName = (obj.get("full_name") ?: obj.get("fullName") ?: obj.get("fio"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        return when {
            ln.isNotBlank() && fn.isNotBlank() -> "$fn $ln"
            fn.isNotBlank() -> fn
            ln.isNotBlank() -> ln
            fullName.isNotBlank() -> fullName
            else -> ""
        }
    }

    internal suspend fun resolveClassmateIdentity(
        bearerToken: String,
        dynamicProfileId: Long,
        guid: String,
        classmatesByPid: Map<Long, ClassmateItem>,
        classmatesByGamif: Map<String, ClassmateItem>
    ): ResolvedClassmateIdentity {
        if (guid.isBlank()) return ResolvedClassmateIdentity("", "", 0L)
        var name = ""
        var gamifId = ""
        var pid = 0L

        if (!isGamificationProfileEndpointUnavailable) {
            try {
                val profResp = MeshNetworkClient.gamificationApi.getGamificationProfile(
                    token = bearerToken,
                    profileId = dynamicProfileId,
                    subsystem = RegionRegistry.currentRegion.mesSubsystem,
                    clientType = "diary-mobile",
                    personId = guid
                )
                if (profResp.isSuccessful && profResp.body() != null) {
                    val p = profResp.body()!!
                    val fn = p.firstName.orEmpty()
                    val ln = p.lastName.orEmpty()
                    gamifId = p.gamificationId.orEmpty()
                    pid = p.id ?: 0L
                    val cm = classmatesByPid[pid] ?: classmatesByGamif[gamifId]
                    val fullLn = cm?.lastName?.ifBlank { ln } ?: ln
                    name = if (fn.isNotBlank()) "$fn $fullLn".trim() else ""
                } else if (profResp.code() == 404) {
                    isGamificationProfileEndpointUnavailable = true
                }
            } catch (_: Exception) {}
        }

        if (name.isBlank()) {
            val cached = personDataNameCache[guid.lowercase()]
            if (!cached.isNullOrBlank()) {
                name = cached
            } else {
                try {
                    val pdResp = MeshExtendedNetworkClient.additionalServicesApi.getPersonData(
                        token = bearerToken,
                        personId = guid
                    )
                    if (pdResp.isSuccessful && pdResp.body() != null) {
                        val parsed = extractPersonNameFromJson(pdResp.body())
                        if (parsed.isNotBlank()) {
                            personDataNameCache[guid.lowercase()] = parsed
                            name = parsed
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        return ResolvedClassmateIdentity(name, gamifId, pid)
    }

    private fun extractHomeworkDescriptionFromLessonJson(lObj: com.google.gson.JsonObject): String? {
        val parts = mutableListOf<String>()
        listOf("homework", "homework_to_give", "homework_text", "description").forEach { key ->
            val el = lObj.get(key)
            if (el != null && !el.isJsonNull && el.isJsonPrimitive) {
                val s = el.asString.trim()
                if (s.isNotBlank()) parts.add(s)
            } else if (el != null && el.isJsonObject) {
                val obj = el.asJsonObject
                val d = (obj.get("description") ?: obj.get("text"))?.takeIf { !it.isJsonNull }?.asString?.trim()
                if (!d.isNullOrBlank()) parts.add(d)
                obj.getAsJsonArray("descriptions")?.forEach { descEl ->
                    if (descEl.isJsonPrimitive && descEl.asString.isNotBlank()) parts.add(descEl.asString.trim())
                }
            }
        }
        lObj.getAsJsonArray("homeworks")?.forEach { hwEl ->
            if (hwEl.isJsonPrimitive && hwEl.asString.isNotBlank()) {
                parts.add(hwEl.asString.trim())
            } else if (hwEl.isJsonObject) {
                val d = (hwEl.asJsonObject.get("description") ?: hwEl.asJsonObject.get("homework"))?.takeIf { !it.isJsonNull }?.asString?.trim()
                if (!d.isNullOrBlank()) parts.add(d)
            }
        }
        return parts.distinct().takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private fun deduplicateHomeworkText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("\n")
        return cleaned.ifBlank { null }
    }

    private fun combineLessonHomeworkTexts(rawTexts: List<String?>?): String? {
        if (rawTexts.isNullOrEmpty()) return null
        val parts = rawTexts
            .mapNotNull { deduplicateHomeworkText(it) }
            .distinct()
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun mapEventMarks(ev: EventCalendarItemDTO, dateKey: String): List<MarkItem> {
        return ev.marks.orEmpty().map { m ->
            val rawStr = m.value?.trim().orEmpty()
            val isPt = m.isPoint == true || rawStr.endsWith(".") || rawStr == "."
            val cleanVal = rawStr.removeSuffix(".").removeSuffix("*").trim().toIntOrNull() ?: 0
            val isCorrected = rawStr.contains("*") || rawStr.endsWith("*")
            MarkItem(
                id = m.id?.toString() ?: "",
                subject = ev.subjectName ?: "Урок",
                subjectId = ev.subjectId ?: 0L,
                value = cleanVal,
                rawValue = rawStr,
                isPoint = isPt,
                pointDate = m.pointDate,
                weight = m.weight ?: 1.0,
                date = dateKey,
                topic = m.comment ?: "",
                isExam = m.isExam == true,
                comment = m.comment,
                isPointCorrected = isCorrected,
                hasCorrection = isCorrected
            )
        }
    }

    internal val _mealsBalance = MutableStateFlow(MealsBalance())
    val mealsBalance: StateFlow<MealsBalance> = _mealsBalance.asStateFlow()

    internal val _attendance = MutableStateFlow(AttendanceSummary())
    val attendance: StateFlow<AttendanceSummary> = _attendance.asStateFlow()
    private var rawAttendanceDto: AttendanceResponseDTO? = null

    internal val _periodsSchedules = MutableStateFlow<List<PeriodScheduleItemDTO>>(emptyList())
    val periodsSchedules: StateFlow<List<PeriodScheduleItemDTO>> = _periodsSchedules.asStateFlow()

    internal val _corePeriods = MutableStateFlow<List<CorePeriodItemDTO>>(emptyList())
    val corePeriods: StateFlow<List<CorePeriodItemDTO>> = _corePeriods.asStateFlow()

    internal val _vacationPeriods = MutableStateFlow<List<VacationPeriodInfo>>(emptyList())
    val vacationPeriods: StateFlow<List<VacationPeriodInfo>> = _vacationPeriods.asStateFlow()

    internal val _upcomingVacation = MutableStateFlow<VacationPeriodInfo?>(null)
    val upcomingVacation: StateFlow<VacationPeriodInfo?> = _upcomingVacation.asStateFlow()

    internal val _portfolioAchievements = MutableStateFlow<List<PortfolioAchievementItem>>(emptyList())
    val portfolioAchievements: StateFlow<List<PortfolioAchievementItem>> = _portfolioAchievements.asStateFlow()

    internal val _portfolioDiagnostics = MutableStateFlow<List<PortfolioDiagnosticItem>>(emptyList())
    val portfolioDiagnostics: StateFlow<List<PortfolioDiagnosticItem>> = _portfolioDiagnostics.asStateFlow()

    internal val _govExams = MutableStateFlow<List<GovExamItem>>(emptyList())
    val govExams: StateFlow<List<GovExamItem>> = _govExams.asStateFlow()

    internal val _egeOgeExams = MutableStateFlow<List<EgeOgeExamDTO>>(emptyList())
    val egeOgeExams: StateFlow<List<EgeOgeExamDTO>> = _egeOgeExams.asStateFlow()

    internal val _isOffline = MutableStateFlow(false)
    val isOffline: StateFlow<Boolean> = _isOffline.asStateFlow()

    internal val _epguSyncError = MutableStateFlow<String?>(null)
    val epguSyncError: StateFlow<String?> = _epguSyncError.asStateFlow()

    internal val _epguRegions = MutableStateFlow<List<ru.mesh.expressive.data.remote.EpguRegionModelDto>>(emptyList())
    val epguRegions: StateFlow<List<ru.mesh.expressive.data.remote.EpguRegionModelDto>> = _epguRegions.asStateFlow()

    internal val _softSkillsState = MutableStateFlow(SoftSkillsUiState())
    val softSkillsState: StateFlow<SoftSkillsUiState> = _softSkillsState.asStateFlow()

    internal val _workbookState = MutableStateFlow(WorkbookUiState())
    val workbookState: StateFlow<WorkbookUiState> = _workbookState.asStateFlow()

    internal val _eventsFeed = MutableStateFlow<List<FeedEventItem>>(emptyList())
    val eventsFeed: StateFlow<List<FeedEventItem>> = _eventsFeed.asStateFlow()

    internal val _isEventsFeedLoading = MutableStateFlow(false)
    val isEventsFeedLoading: StateFlow<Boolean> = _isEventsFeedLoading.asStateFlow()

    internal val _aeGroups = MutableStateFlow<List<AeGroupItem>>(emptyList())
    val aeGroups: StateFlow<List<AeGroupItem>> = _aeGroups.asStateFlow()

    internal val _circleSearchResults = MutableStateFlow<List<CircleItem>>(emptyList())
    val circleSearchResults: StateFlow<List<CircleItem>> = _circleSearchResults.asStateFlow()

    internal val _isCircleSearching = MutableStateFlow(false)
    val isCircleSearching: StateFlow<Boolean> = _isCircleSearching.asStateFlow()

    internal val _circleSearchError = MutableStateFlow<String?>(null)
    val circleSearchError: StateFlow<String?> = _circleSearchError.asStateFlow()

    internal val _unauthorizedEvent = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val unauthorizedEvent: kotlinx.coroutines.flow.SharedFlow<Unit> = _unauthorizedEvent.asSharedFlow()

    internal val _tokenRefreshedEvent = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val tokenRefreshedEvent: kotlinx.coroutines.flow.SharedFlow<String> = _tokenRefreshedEvent.asSharedFlow()

    @Volatile
    private var lastUnauthorizedNotifyMs: Long = 0L

    private val syncRefreshMutex = kotlinx.coroutines.sync.Mutex()

    internal fun isNetworkFailure(err: Throwable?): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is java.io.IOException) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    internal suspend fun refreshTokenWithOutcome(
        failedToken: String? = null,
        force: Boolean = false,
        is403Trigger: Boolean = false
    ): MeshNetworkClient.TokenRefreshOutcome = syncRefreshMutex.withLock {
        if (!sessionManager.isLoggedIn) {
            return@withLock MeshNetworkClient.TokenRefreshOutcome(
                newToken = null,
                shouldNotifyUnauthorized = false
            )
        }
        val prevToken = ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(sessionManager.authToken)
        val failedRaw = ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(failedToken)
        if (!force &&
            prevToken.length > 20 &&
            !ru.mesh.expressive.data.local.TokenUtils.isJwtExpired(prevToken) &&
            failedRaw.isNotEmpty() &&
            prevToken != failedRaw
        ) {
            return@withLock MeshNetworkClient.TokenRefreshOutcome(
                newToken = prevToken,
                shouldNotifyUnauthorized = false
            )
        }

        val region = sessionManager.getActiveRegion()
        if (region.isGosuslugiProvider) {
            val res = gosuslugiAuth.refreshSession(forceEsiaRefresh = true)
            val newToken = res.getOrNull()
                ?.let { ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(it) }
                ?.takeIf { it.isNotBlank() }
            return@withLock if (newToken != null) {
                sessionManager.authToken = newToken
                _tokenRefreshedEvent.tryEmit(newToken)
                MeshNetworkClient.TokenRefreshOutcome(
                    newToken = newToken,
                    shouldNotifyUnauthorized = false
                )
            } else {
                val netErr = isNetworkFailure(res.exceptionOrNull())
                MeshNetworkClient.TokenRefreshOutcome(
                    newToken = null,
                    shouldNotifyUnauthorized = !netErr,
                    networkError = netErr
                )
            }
        }

        val oauthRes = runCatching {
            ru.mesh.expressive.data.remote.OAuthManager.refreshMeshOrCookieSession(
                sessionManager = sessionManager,
                failedToken = failedToken,
                force = force
            )
        }.getOrElse { Result.failure(it) }

        val refreshedToken = oauthRes.getOrNull()
            ?.let { ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(it) }
            ?.takeIf { it.isNotBlank() }
        if (refreshedToken != null) {
            sessionManager.authToken = refreshedToken
            _tokenRefreshedEvent.tryEmit(refreshedToken)
            return@withLock MeshNetworkClient.TokenRefreshOutcome(
                newToken = refreshedToken,
                shouldNotifyUnauthorized = false
            )
        }

        val oauthNetErr = isNetworkFailure(oauthRes.exceptionOrNull())
        val curAfter = ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(sessionManager.authToken)
        if (curAfter.isNotBlank() &&
            curAfter != prevToken &&
            !ru.mesh.expressive.data.local.TokenUtils.isJwtExpired(curAfter)
        ) {
            _tokenRefreshedEvent.tryEmit(curAfter)
            return@withLock MeshNetworkClient.TokenRefreshOutcome(
                newToken = curAfter,
                shouldNotifyUnauthorized = false
            )
        }

        if (oauthNetErr) {
            return@withLock MeshNetworkClient.TokenRefreshOutcome(
                newToken = null,
                shouldNotifyUnauthorized = false,
                networkError = true
            )
        }

        val hasAnyRefreshMaterial = !sessionManager.meshRefreshToken.isNullOrBlank() ||
            (region.usesMosRuOAuth && !sessionManager.mosRefreshToken.isNullOrBlank()) ||
            (region.usesMosRuOAuth && !sessionManager.authCookies.isNullOrBlank())
        if (is403Trigger &&
            !hasAnyRefreshMaterial &&
            ru.mesh.expressive.data.local.TokenUtils.isTokenValidAndNotExpired(curAfter)
        ) {
            return@withLock MeshNetworkClient.TokenRefreshOutcome(
                newToken = null,
                shouldNotifyUnauthorized = false
            )
        }

        MeshNetworkClient.TokenRefreshOutcome(
            newToken = null,
            shouldNotifyUnauthorized = true
        )
    }

    internal suspend fun refreshAuthTokenSynchronously(
        failedToken: String? = null,
        force: Boolean = false
    ): String? = refreshTokenWithOutcome(failedToken = failedToken, force = force).newToken

    fun notifyUnauthorized() {
        if (!sessionManager.isLoggedIn) return
        val now = System.currentTimeMillis()
        if (now - lastUnauthorizedNotifyMs < 5_000L) return
        lastUnauthorizedNotifyMs = now
        _unauthorizedEvent.tryEmit(Unit)
    }

    private val isFetchingRemote = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pendingForceRefresh = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        MeshNetworkClient.currentAuthTokenProvider = {
            ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(sessionManager.authToken)
                .takeIf { it.isNotBlank() }
        }
        MeshNetworkClient.synchronousTokenRefresher = { failedToken, is403 ->
            kotlinx.coroutines.runBlocking {
                refreshTokenWithOutcome(
                    failedToken = failedToken,
                    force = false,
                    is403Trigger = is403
                )
            }
        }
        MeshNetworkClient.onUnauthorizedListener = {
            notifyUnauthorized()
        }
        if (sessionManager.isLoggedIn) {
            loadCachedData()
            CoroutineScope(Dispatchers.IO).launch {
                fetchRemoteData()
            }
        } else {
            loadDemoData()
        }
    }

    fun calculateLiveGpa(showWeighted: Boolean = sessionManager.showWeightedGpa): Double {
        if (_studentProfile.value.gpa > 0.0) return _studentProfile.value.gpa
        if (_ratingInfo.value.score > 0) return _ratingInfo.value.score / 20.0
        val validSubjAvgs = _subjectSummaries.value.map { it.averageMark }.filter { it > 0.0 }
        if (validSubjAvgs.isNotEmpty()) return validSubjAvgs.average()
        return 0.0
    }

    private fun sortServerRankItems(
        items: List<AcademicClassRankItem>,
        currentUserGuid: String
    ): List<AcademicClassRankItem> {
        if (items.isEmpty()) return emptyList()

        val normalized = items.map { item ->
            val isCurrent = item.isCurrentUser ||
                (currentUserGuid.isNotBlank() && item.personId.equals(currentUserGuid, ignoreCase = true)) ||
                item.displayName.contains("(Вы)", ignoreCase = true)
            if (isCurrent && !item.isCurrentUser) item.copy(isCurrentUser = true) else item
        }

        val rated = normalized
            .filter { it.averageMark > 0.0 || it.rankPlace > 0 }
            .sortedWith(
                compareBy<AcademicClassRankItem> { if (it.rankPlace > 0) it.rankPlace else Int.MAX_VALUE }
                    .thenByDescending { it.averageMark }
            )
        val unrated = normalized
            .filter { it.averageMark <= 0.0 && it.rankPlace <= 0 }
            .map { it.copy(rankPlace = 0) }

        return rated + unrated
    }

    fun refreshLiveGpaAndRating() {
        sessionManager.cachedRatingInfo?.let { _ratingInfo.value = it }
        sessionManager.cachedProfile?.let { _studentProfile.value = it }
    }

    private fun deduplicateDayLessons(lessons: List<LessonScheduleItem>): List<LessonScheduleItem> {
        if (lessons.size <= 1) return lessons
        val seenIds = mutableSetOf<String>()
        val seenSlots = mutableSetOf<String>()
        val result = mutableListOf<LessonScheduleItem>()
        for (l in lessons) {
            val idKey = l.id.trim()
            if (idKey.isNotEmpty() && !idKey.startsWith("ev_") && !seenIds.add(idKey)) {
                val prevIdx = result.indexOfFirst { it.id.trim() == idKey }
                if (prevIdx >= 0) {
                    val prev = result[prevIdx]
                    val nextReplaced = prev.isReplaced || l.isReplaced
                    val nextLessonType = prev.lessonType ?: l.lessonType
                    if (nextReplaced != prev.isReplaced || nextLessonType != prev.lessonType) {
                        result[prevIdx] = prev.copy(isReplaced = nextReplaced, lessonType = nextLessonType)
                    }
                }
                continue
            }
            val slotKey = "${l.startTime.trim()}|${l.endTime.trim()}|${l.subject.trim().lowercase()}|${l.homework.orEmpty().trim()}"
            if (l.startTime.isNotBlank() && !seenSlots.add(slotKey)) {
                val prevIdx = result.indexOfFirst {
                    "${it.startTime.trim()}|${it.endTime.trim()}|${it.subject.trim().lowercase()}|${it.homework.orEmpty().trim()}" == slotKey
                }
                if (prevIdx >= 0) {
                    val prev = result[prevIdx]
                    val nextReplaced = prev.isReplaced || l.isReplaced
                    val nextLessonType = prev.lessonType ?: l.lessonType
                    if (nextReplaced != prev.isReplaced || nextLessonType != prev.lessonType) {
                        result[prevIdx] = prev.copy(isReplaced = nextReplaced, lessonType = nextLessonType)
                    }
                }
                continue
            }
            result.add(l)
        }
        return result.mapIndexed { idx, item ->
            if (item.lessonNumber == idx + 1) item else item.copy(lessonNumber = idx + 1)
        }
    }

    private fun parseMealsMenuJson(
        el: com.google.gson.JsonElement?,
        defaultCategory: String,
        fallbackDate: String,
        out: MutableList<MealMenuItem>
    ) {
        val arr = when {
            el == null || el.isJsonNull -> null
            el.isJsonArray -> el.asJsonArray
            el.isJsonObject -> {
                val o = el.asJsonObject
                o.getAsJsonArray("items")
                    ?: o.getAsJsonArray("complexes")
                    ?: o.getAsJsonArray("menu")
                    ?: o.getAsJsonArray("payload")
                    ?: o.getAsJsonArray("dishes")
            }
            else -> null
        } ?: return

        fun extractDishes(obj: com.google.gson.JsonObject): List<String> {
            val direct = (obj.getAsJsonArray("dishes") ?: obj.getAsJsonArray("items"))?.mapNotNull { dEl ->
                if (dEl.isJsonObject) {
                    val dObj = dEl.asJsonObject
                    val nestedDish = dObj.getAsJsonObject("dish")
                    (nestedDish?.get("name") ?: dObj.get("name") ?: dObj.get("title"))
                        ?.takeIf { !it.isJsonNull }?.asString?.trim()
                } else if (dEl.isJsonPrimitive) dEl.asString.trim() else null
            }.orEmpty()
            val complexItems = obj.getAsJsonArray("complexItems")?.mapNotNull { ciEl ->
                if (ciEl.isJsonObject) {
                    val ciObj = ciEl.asJsonObject
                    val dishObj = ciObj.getAsJsonObject("dish")
                    (dishObj?.get("name") ?: ciObj.get("name") ?: ciObj.get("title"))
                        ?.takeIf { !it.isJsonNull }?.asString?.trim()
                } else null
            }.orEmpty()
            return (direct + complexItems).filter { it.isNotBlank() }.distinct()
        }

        fun resolveCategory(obj: com.google.gson.JsonObject, title: String): String {
            val kind = (obj.get("mealType") ?: obj.get("kind") ?: obj.get("categoryName") ?: obj.get("category"))
                ?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            return when {
                kind == "0" || kind.contains("breakfast", ignoreCase = true) || title.contains("завтрак", ignoreCase = true) -> "Завтрак"
                kind == "1" || kind.contains("lunch", ignoreCase = true) || kind.contains("dinner", ignoreCase = true) || title.contains("обед", ignoreCase = true) -> "Обед"
                kind == "2" || kind.contains("snack", ignoreCase = true) || title.contains("полдник", ignoreCase = true) -> "Полдник"
                else -> defaultCategory
            }
        }

        arr.forEach { entry ->
            if (!entry.isJsonObject) return@forEach
            val obj = entry.asJsonObject
            val dateRaw = (obj.get("onDate") ?: obj.get("date") ?: obj.get("day"))
                ?.takeIf { !it.isJsonNull }?.asString.orEmpty().take(10).ifBlank { fallbackDate }

            val nestedComplexes = obj.getAsJsonArray("complexes")
            val dayItems = obj.getAsJsonArray("items")
            val addressesArr = obj.getAsJsonArray("addresses")

            if (nestedComplexes != null && nestedComplexes.size() > 0) {
                nestedComplexes.forEach { cEl ->
                    if (!cEl.isJsonObject) return@forEach
                    val cObj = cEl.asJsonObject
                    val title = (cObj.get("name") ?: cObj.get("title"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    val dishesList = extractDishes(cObj)
                    val rawPrice = (cObj.get("price") ?: cObj.get("totalPrice"))?.takeIf { !it.isJsonNull }?.asLong
                    val priceRub = rawPrice?.let { if (it > 0) it / 100.0 else null }
                    if (title.isNotBlank() || dishesList.isNotEmpty()) {
                        val cat = resolveCategory(cObj, title)
                        out.add(MealMenuItem(date = dateRaw, category = cat, title = title.ifBlank { cat }, dishes = dishesList, priceRub = priceRub))
                    }
                }
            } else if (addressesArr != null && addressesArr.size() > 0) {
                val firstAddr = addressesArr[0]?.takeIf { it.isJsonObject }?.asJsonObject
                val buffetItems = firstAddr?.getAsJsonArray("items")
                if (buffetItems != null && buffetItems.size() > 0) {
                    val byCategory = linkedMapOf<String, MutableList<String>>()
                    buffetItems.forEach { bEl ->
                        val bObj = bEl?.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                        val dishObj = bObj.getAsJsonObject("dish") ?: bObj
                        val isDeleted = (bObj.get("isDeleted") ?: dishObj.get("isDeleted"))
                            ?.takeIf { !it.isJsonNull }?.asBoolean == true
                        val isAvailable = (bObj.get("isAvailable") ?: bObj.get("available") ?: bObj.get("inStock")
                            ?: dishObj.get("isAvailable") ?: dishObj.get("available") ?: dishObj.get("inStock"))
                            ?.takeIf { !it.isJsonNull }?.asBoolean
                        if (isDeleted || isAvailable == false) return@forEach
                        val dName = (dishObj.get("name") ?: dishObj.get("title"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        if (dName.isBlank()) return@forEach
                        val dCat = dishObj.get("categoryName")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty().ifBlank { "Буфет" }
                        val dPrice = dishObj.get("price")?.takeIf { !it.isJsonNull }?.asLong
                        val line = if (dPrice != null && dPrice > 0) "$dName — ${dPrice / 100} ₽" else dName
                        byCategory.getOrPut(dCat) { mutableListOf() }.add(line)
                    }
                    byCategory.entries
                        .sortedBy { it.key.lowercase() }
                        .forEach { (catName, dishes) ->
                            out.add(
                                MealMenuItem(
                                    date = dateRaw,
                                    category = "Буфет",
                                    title = catName,
                                    dishes = dishes.distinct().sorted(),
                                    priceRub = null
                                )
                            )
                        }
                }
            } else if (dayItems != null && dayItems.size() > 0 && obj.get("name") == null && obj.get("title") == null) {
                dayItems.forEach { cEl ->
                    if (!cEl.isJsonObject) return@forEach
                    val cObj = cEl.asJsonObject
                    val title = (cObj.get("name") ?: cObj.get("title"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    val dishesList = extractDishes(cObj)
                    val rawPrice = (cObj.get("price") ?: cObj.get("totalPrice"))?.takeIf { !it.isJsonNull }?.asLong
                    val priceRub = rawPrice?.let { if (it > 0) it / 100.0 else null }
                    if (title.isNotBlank() || dishesList.isNotEmpty()) {
                        val cat = resolveCategory(cObj, title)
                        out.add(MealMenuItem(date = dateRaw, category = cat, title = title.ifBlank { cat }, dishes = dishesList, priceRub = priceRub))
                    }
                }
            } else {
                val title = (obj.get("name") ?: obj.get("title"))?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val dishesList = extractDishes(obj)
                val rawPrice = (obj.get("price") ?: obj.get("totalPrice"))?.takeIf { !it.isJsonNull }?.asLong
                val priceRub = rawPrice?.let { if (it > 0) it / 100.0 else null }
                if (title.isNotBlank() || dishesList.isNotEmpty()) {
                    val cat = resolveCategory(obj, title)
                    out.add(MealMenuItem(date = dateRaw, category = cat, title = title.ifBlank { cat }, dishes = dishesList, priceRub = priceRub))
                }
            }
        }
    }

    private fun formatFeedEventDateTime(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim()
        return try {
            val zone = java.time.ZoneId.systemDefault()
            val normalizedIso = trimmed.replace(" ", "T")
                .replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2")

            val zoned: java.time.ZonedDateTime? = runCatching {
                java.time.OffsetDateTime.parse(normalizedIso).atZoneSameInstant(zone)
            }.getOrNull()
                ?: runCatching {
                    java.time.ZonedDateTime.parse(normalizedIso).withZoneSameInstant(zone)
                }.getOrNull()
                ?: runCatching {
                    java.time.Instant.parse(normalizedIso).atZone(zone)
                }.getOrNull()

            val localDateTime: java.time.LocalDateTime? = zoned?.toLocalDateTime()
                ?: runCatching {
                    java.time.LocalDateTime.parse(normalizedIso)
                }.getOrNull()

            val date: java.time.LocalDate
            val timePart: String
            if (localDateTime != null) {
                date = localDateTime.toLocalDate()
                timePart = localDateTime.toLocalTime()
                    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            } else {
                val dateOnly = normalizedIso.substringBefore("T").trim()
                date = runCatching { java.time.LocalDate.parse(dateOnly) }.getOrNull()
                    ?: java.time.LocalDate.parse(
                        dateOnly,
                        java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                    )
                timePart = ""
            }

            val today = java.time.LocalDate.now(zone)
            val prefix = when (date) {
                today -> "Сегодня"
                today.minusDays(1) -> "Вчера"
                else -> {
                    val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale("ru"))
                    date.format(fmt)
                }
            }
            if (timePart.isNotBlank()) "$prefix в $timePart" else prefix
        } catch (_: Exception) {
            trimmed.take(16)
        }
    }

    suspend fun refreshEventsFeed() = withContext(Dispatchers.IO) {
        if (RegionRegistry.currentRegion.isGosuslugiProvider) return@withContext
        val rawToken = sessionManager.authToken?.removePrefix("Bearer ")?.trim().orEmpty()
        if (rawToken.isBlank()) return@withContext
        val studentId = sessionManager.studentId.takeIf { it > 0L }
            ?: _studentProfile.value.id.toLongOrNull()?.takeIf { it > 0L }
            ?: return@withContext
        val profileId = sessionManager.profileId?.toLongOrNull()?.takeIf { it > 0L } ?: studentId

        _isEventsFeedLoading.value = true
        try {
            val nowMs = System.currentTimeMillis()
            if (nowMs < eventsFeedBackoffUntilMs) {
                val fallback = buildLocalEventsFeedFallback()
                if (fallback.isNotEmpty() && _eventsFeed.value.isEmpty()) {
                    _eventsFeed.value = fallback
                    sessionManager.cachedEventsFeed = fallback
                }
                return@withContext
            }
            val resp = MeshNetworkClient.familyMobileApi.getNotificationsFeed(
                token = "Bearer $rawToken",
                profileId = profileId,
                subsystem = RegionRegistry.currentRegion.mesSubsystem,
                studentId = studentId
            )
            if (resp.isSuccessful && resp.body() != null) {
                eventsFeedBackoffUntilMs = 0L
                val root = resp.body()!!
                val arr = when {
                    root.isJsonArray -> root.asJsonArray
                    root.isJsonObject && root.asJsonObject.has("payload") -> root.asJsonObject.getAsJsonArray("payload")
                    root.isJsonObject && root.asJsonObject.has("items") -> root.asJsonObject.getAsJsonArray("items")
                    else -> null
                }
                if (arr != null) {
                    val list = mutableListOf<FeedEventItem>()
                    arr.forEachIndexed { idx, el ->
                        if (!el.isJsonObject) return@forEachIndexed
                        val obj = el.asJsonObject
                        fun str(key: String): String? =
                            obj.get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotBlank() }

                        val eventType = str("event_type") ?: return@forEachIndexed
                        val dt = str("datetime") ?: str("created_at") ?: ""
                        val subject = str("subject_name") ?: "Предмет"
                        val teacher = str("teacher_name") ?: ""
                        val controlForm = str("control_form_name")
                        val newMark = str("new_mark_value")
                        val oldMark = str("old_mark_value")
                        val markWeight = obj.get("new_mark_weight")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asDouble ?: 1.0
                        val isPoint = obj.get("new_mark_is_point")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asBoolean == true ||
                            newMark?.endsWith(".") == true
                        val newHw = str("new_hw_description")
                        val oldHw = str("old_hw_description")
                        val markComment = str("new_mark_comment") ?: str("old_mark_comment")
                        val lessonComment = str("new_lesson_comment") ?: str("old_lesson_comment")
                        val preparedFor = str("new_date_prepared_for")?.take(10)

                        val category = when {
                            eventType.contains("comment") -> "Комментарий"
                            eventType.contains("mark") -> "Оценка"
                            eventType.contains("homework") -> "Задание"
                            else -> "Событие"
                        }
                        val actionLabel = when {
                            eventType.startsWith("create") -> "Добавлено"
                            eventType.startsWith("update") -> "Изменено"
                            eventType.startsWith("delete") -> "Удалено"
                            else -> "Событие"
                        }
                        val desc = when (eventType) {
                            "create_mark" -> buildString {
                                if (!controlForm.isNullOrBlank()) append("$controlForm. ")
                                append(if (isPoint) "Выставлена точка" else "Получена новая оценка")
                            }
                            "update_mark" -> buildString {
                                if (!controlForm.isNullOrBlank()) append("$controlForm. ")
                                append("Оценка изменена")
                            }
                            "delete_mark" -> "Удалена оценка${if (!oldMark.isNullOrBlank()) " ($oldMark)" else ""}"
                            "create_homework", "update_homework" -> newHw ?: oldHw ?: "Домашнее задание"
                            "create_mark_comment", "update_mark_comment" -> markComment ?: "Комментарий к оценке"
                            "create_lesson_comment", "update_lesson_comment" -> lessonComment ?: "Комментарий к уроку"
                            "delete_lesson_comment" -> "Удалён комментарий${if (!lessonComment.isNullOrBlank()) ": $lessonComment" else ""}"
                            else -> newHw ?: markComment ?: lessonComment ?: controlForm ?: eventType
                        }

                        val idStr = str("id") ?: str("event_id") ?: "${eventType}_${dt}_${idx}"
                        list.add(
                            FeedEventItem(
                                id = idStr,
                                eventType = eventType,
                                category = category,
                                actionLabel = actionLabel,
                                subjectName = subject,
                                teacherName = teacher,
                                datetime = dt,
                                formattedTime = formatFeedEventDateTime(dt),
                                description = desc,
                                markValue = newMark,
                                oldMarkValue = oldMark,
                                markWeight = markWeight,
                                isPoint = isPoint,
                                controlFormName = controlForm,
                                preparedForDate = preparedFor
                            )
                        )
                    }
                    _eventsFeed.value = list
                    sessionManager.cachedEventsFeed = list
                }
            } else {
                val code = resp.code()
                val errBody = runCatching { resp.errorBody()?.string().orEmpty() }.getOrDefault("")
                if (code in setOf(502, 503, 504) ||
                    (code == 500 && errBody.contains("BAD_GATEWAY", ignoreCase = true))
                ) {
                    eventsFeedBackoffUntilMs = System.currentTimeMillis() + 10L * 60L * 1000L
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EVENTS_FEED",
                        "notifications/search HTTP $code (rgn=${RegionRegistry.currentRegion.rgn}), backoff 10m"
                    )
                }
                val fallback = buildLocalEventsFeedFallback()
                if (fallback.isNotEmpty() && _eventsFeed.value.isEmpty()) {
                    _eventsFeed.value = fallback
                    sessionManager.cachedEventsFeed = fallback
                }
            }
        } catch (_: Exception) {
            val fallback = buildLocalEventsFeedFallback()
            if (fallback.isNotEmpty() && _eventsFeed.value.isEmpty()) {
                _eventsFeed.value = fallback
                sessionManager.cachedEventsFeed = fallback
            }
        } finally {
            _isEventsFeedLoading.value = false
        }
    }

    private fun buildLocalEventsFeedFallback(): List<FeedEventItem> {
        val items = mutableListOf<FeedEventItem>()
        _subjectSummaries.value.forEach { subj ->
            subj.marks.forEach { m ->
                val dt = m.createdAt?.takeIf { it.isNotBlank() } ?: m.date
                val markStr = m.rawValue.ifBlank { m.value.toString() }
                val desc = buildString {
                    if (!m.controlFormName.isNullOrBlank()) append("${m.controlFormName}. ")
                    append(if (m.isPoint) "Выставлена точка" else "Получена оценка")
                    if (!m.comment.isNullOrBlank()) append(" (${m.comment})")
                }
                items.add(
                    FeedEventItem(
                        id = "local_mark_${m.id}_${subj.subjectId}",
                        eventType = "create_mark",
                        category = "Оценка",
                        actionLabel = "Добавлено",
                        subjectName = m.subject.ifBlank { subj.subject },
                        teacherName = "",
                        datetime = dt,
                        formattedTime = formatFeedEventDateTime(dt),
                        description = desc,
                        markValue = markStr,
                        markWeight = m.weight,
                        isPoint = m.isPoint,
                        controlFormName = m.controlFormName
                    )
                )
            }
        }
        _homeworkList.value.forEach { hw ->
            val dt = hw.createdAt?.takeIf { it.isNotBlank() }
                ?: hw.assignedDate.ifBlank { hw.rawTargetDate.ifBlank { hw.date } }
            items.add(
                FeedEventItem(
                    id = "local_hw_${hw.id}",
                    eventType = "create_homework",
                    category = "Задание",
                    actionLabel = "Добавлено",
                    subjectName = hw.subject.ifBlank { "Предмет" },
                    teacherName = "",
                    datetime = dt,
                    formattedTime = formatFeedEventDateTime(dt),
                    description = hw.description.ifBlank { "Домашнее задание" },
                    preparedForDate = hw.rawTargetDate.takeIf { it.isNotBlank() }
                )
            )
        }
        return items
            .sortedByDescending { it.datetime }
            .take(60)
    }

    suspend fun refreshAeGroups() = withContext(Dispatchers.IO) {
        try {
            val rawToken = sessionManager.authToken?.removePrefix("Bearer ")?.trim().orEmpty()
            val studentId = sessionManager.studentId.takeIf { it > 0L }
                ?: _studentProfile.value.id.toLongOrNull()?.takeIf { it > 0L }
                ?: return@withContext
            if (rawToken.isBlank()) return@withContext
            val resp = MeshNetworkClient.additionalEducationApi.getAeGroups(
                authToken = rawToken,
                studentId = studentId
            )
            if (resp.isSuccessful) {
                val root = resp.body()
                val arr = when {
                    root == null || root.isJsonNull -> null
                    root.isJsonArray -> root.asJsonArray
                    root.isJsonObject -> root.asJsonObject.getAsJsonArray("items")
                        ?: root.asJsonObject.getAsJsonArray("groups")
                        ?: root.asJsonObject.getAsJsonArray("payload")
                    else -> null
                }
                val items = mutableListOf<AeGroupItem>()
                arr?.forEach { elem ->
                    if (!elem.isJsonObject) return@forEach
                    val obj = elem.asJsonObject
                    fun str(vararg keys: String): String {
                        for (k in keys) {
                            val v = obj.get(k)
                            if (v != null && !v.isJsonNull) {
                                val s = v.asString.trim()
                                if (s.isNotBlank()) return s
                            }
                        }
                        return ""
                    }
                    val id = obj.get("id")?.takeIf { !it.isJsonNull }?.asLong
                        ?: obj.get("group_id")?.takeIf { !it.isJsonNull }?.asLong
                        ?: 0L
                    val name = str("name", "title", "group_name", "association_name")
                    if (name.isNotBlank() || id > 0L) {
                        items.add(
                            AeGroupItem(
                                id = id,
                                name = name.ifBlank { "Группа #$id" },
                                organizationName = str("organization_name", "school_name"),
                                address = str("address"),
                                teacherName = str("teacher_name", "teacher"),
                                scheduleText = str("schedule", "schedule_string")
                            )
                        )
                    }
                }
                _aeGroups.value = items
            }
        } catch (_: Exception) {
        }
    }

    suspend fun searchCircles(
        rawQuery: String,
        onlyOpen: Boolean? = null
    ): List<CircleItem> = withContext(Dispatchers.IO) {
        _isCircleSearching.value = true
        _circleSearchError.value = null
        try {
            val rawToken = sessionManager.authToken?.removePrefix("Bearer ")?.trim().orEmpty()
            if (rawToken.isBlank()) {
                _circleSearchError.value = "Требуется авторизация"
                return@withContext emptyList()
            }
            val bearerToken = "Bearer $rawToken"
            val trimmed = rawQuery.trim()
            val cleanedIdText = trimmed
                .removePrefix("#")
                .removePrefix("id:")
                .removePrefix("ID:")
                .trim()
            val numericId = cleanedIdText.toLongOrNull()?.takeIf { it > 0L }

            val combined = LinkedHashMap<Long, CircleItem>()

            if (numericId != null) {
                val byIdResp = runCatching {
                    MeshNetworkClient.circlesApi.getCirclesByIds(
                        token = bearerToken,
                        authToken = rawToken,
                        ids = numericId,
                        excludeScheduleSlots = false
                    )
                }.getOrNull()
                if (byIdResp?.isSuccessful == true) {
                    byIdResp.body()?.searchResItems?.forEach { item ->
                        combined[item.serviceId] = item
                    }
                }
            }

            if (numericId == null || cleanedIdText.length <= 5) {
                val textResp = runCatching {
                    MeshNetworkClient.circlesApi.searchCircles(
                        token = bearerToken,
                        authToken = rawToken,
                        body = CircleSearchRequest(
                            searchString = trimmed.takeIf { it.isNotBlank() },
                            searchResultLimit = CircleSearchLimit(1, 25),
                            isOpen = onlyOpen ?: if (trimmed.isBlank()) true else null,
                            excludeScheduleSlots = false
                        )
                    )
                }.getOrNull()
                if (textResp?.isSuccessful == true) {
                    textResp.body()?.searchResItems?.forEach { item ->
                        combined.putIfAbsent(item.serviceId, item)
                    }
                } else if (combined.isEmpty() && textResp != null) {
                    _circleSearchError.value = "Ошибка поиска кружков (${textResp.code()})"
                }
            }

            val resultList = combined.values.toList()
            _circleSearchResults.value = resultList
            resultList
        } catch (e: Exception) {
            _circleSearchError.value = e.message ?: "Не удалось загрузить кружки"
            emptyList()
        } finally {
            _isCircleSearching.value = false
        }
    }

    suspend fun refreshMealsMenu() = withContext(Dispatchers.IO) {
        try {
            val rawToken = sessionManager.authToken?.removePrefix("Bearer ")?.trim().orEmpty()
            if (rawToken.isBlank()) return@withContext
            val bearerToken = "Bearer $rawToken"
            val mealsGuid = _studentProfile.value.contingentGuid.ifBlank { sessionManager.cachedProfile?.contingentGuid.orEmpty() }
            if (mealsGuid.isBlank()) return@withContext
            val todayStr = java.time.LocalDate.now().toString()
            val clientIdObjectJson = "{\"personId\":\"$mealsGuid\"}"
            val parsedMenu = mutableListOf<MealMenuItem>()

            val v3Complex = runCatching {
                MeshNetworkClient.mealsApi.getComplexMenu(bearerToken, "familymp", "diary-mobile", clientIdObjectJson, todayStr, todayStr, "in")
            }.getOrNull()
            if (v3Complex?.isSuccessful == true) {
                parseMealsMenuJson(v3Complex.body(), "Комплекс", todayStr, parsedMenu)
            } else {
                val v2Complex = runCatching {
                    MeshNetworkClient.mealsApi.getComplexMenuV2(bearerToken, "familymp", "diary-mobile", todayStr, mealsGuid)
                }.getOrNull()
                if (v2Complex?.isSuccessful == true) {
                    parseMealsMenuJson(v2Complex.body(), "Комплекс", todayStr, parsedMenu)
                }
            }

            val v3Buffet = runCatching {
                MeshNetworkClient.mealsApi.getBuffetMenu(bearerToken, "familymp", "diary-mobile", clientIdObjectJson, todayStr, todayStr, "in")
            }.getOrNull()
            if (v3Buffet?.isSuccessful == true) {
                parseMealsMenuJson(v3Buffet.body(), "Буфет", todayStr, parsedMenu)
            } else {
                val v2Buffet = runCatching {
                    MeshNetworkClient.mealsApi.getBuffetMenuV2(bearerToken, "familymp", "diary-mobile", todayStr, mealsGuid)
                }.getOrNull()
                if (v2Buffet?.isSuccessful == true) {
                    parseMealsMenuJson(v2Buffet.body(), "Буфет", todayStr, parsedMenu)
                }
            }

            if (parsedMenu.isNotEmpty()) {
                val updated = _mealsBalance.value.copy(menuItems = parsedMenu)
                _mealsBalance.value = updated
                sessionManager.cachedMealsBalance = updated
            }
        } catch (_: Exception) {}
    }

    private fun syncMarksIntoSchedule(
        summaries: List<SubjectSummary>,
        todayStr: String,
        tomorrowStr: String
    ) {
        val marksById = summaries
            .flatMap { it.marks }
            .filter { it.id.isNotBlank() }
            .associateBy { it.id }
        if (marksById.isEmpty()) return

        var changed = false
        val updatedWeek = _weekSchedule.value.mapValues { (_, lessons) ->
            lessons.map { lesson ->
                val updatedMarksList = lesson.marks.map { lm ->
                    val fresh = marksById[lm.id]
                    if (fresh != null && (fresh.value != lm.value || fresh.rawValue != lm.rawValue || fresh.isPoint != lm.isPoint)) {
                        changed = true
                        lm.copy(
                            value = fresh.value,
                            rawValue = fresh.rawValue,
                            isPoint = fresh.isPoint,
                            pointDate = fresh.pointDate,
                            isPointCorrected = fresh.isPointCorrected,
                            hasCorrection = fresh.hasCorrection
                        )
                    } else lm
                }
                val primaryId = lesson.markId?.toString()
                val freshPrimary = primaryId?.let { marksById[it] } ?: updatedMarksList.firstOrNull()
                if (freshPrimary != null && (freshPrimary.value != (lesson.mark ?: 0) || freshPrimary.rawValue != lesson.rawMark || freshPrimary.isPoint != lesson.isPoint)) {
                    changed = true
                    lesson.copy(
                        mark = if (freshPrimary.isPoint) null else freshPrimary.value.takeIf { it > 0 },
                        rawMark = freshPrimary.rawValue,
                        isPoint = freshPrimary.isPoint,
                        pointDate = freshPrimary.pointDate,
                        marks = updatedMarksList
                    )
                } else if (updatedMarksList != lesson.marks) {
                    lesson.copy(marks = updatedMarksList)
                } else {
                    lesson
                }
            }
        }
        if (changed) {
            _weekSchedule.value = updatedWeek
            sessionManager.cachedWeekSchedule = updatedWeek
            _scheduleToday.value = updatedWeek[todayStr].orEmpty()
            _scheduleTomorrow.value = updatedWeek[tomorrowStr].orEmpty()
            sessionManager.cachedScheduleToday = _scheduleToday.value
            sessionManager.cachedScheduleTomorrow = _scheduleTomorrow.value
        }
    }

    private suspend fun fetchWebScheduleAsEventMap(
        dates: List<String>,
        rawToken: String,
        bearerToken: String,
        profileId: Long,
        studentId: Long
    ): MutableMap<String, MutableList<LessonScheduleItem>> = coroutineScope {
        val result = mutableMapOf<String, MutableList<LessonScheduleItem>>()
        if (dates.isEmpty() || studentId <= 0L) return@coroutineScope result
        val roleOrder = if (RegionRegistry.currentRegion.isCollege) {
            listOf(RegionRegistry.collegeRoleId, "1").distinct()
        } else {
            listOf("1")
        }
        for (tryRoleId in roleOrder) {
            val dayResponses = dates.map { dateStr ->
                async {
                    dateStr to runCatching {
                        MeshNetworkClient.familyWebApi.getSchedule(
                            token = rawToken,
                            profileId = profileId,
                            roleId = tryRoleId,
                            studentId = studentId,
                            date = dateStr,
                            bearerToken = bearerToken
                        )
                    }.getOrNull()
                }
            }.awaitAll()

            var gotAnySuccess = false
            for ((dateKey, resp) in dayResponses) {
                if (resp?.isSuccessful == true && resp.body() != null) {
                    gotAnySuccess = true
                    val activities = resp.body()!!.activities.orEmpty()
                    val dayLessons = result.getOrPut(dateKey) { mutableListOf() }
                    var idx = 0
                    for (act in activities) {
                        val lesson = act.lesson ?: continue
                        val subj = lesson.subjectName?.takeIf { it.isNotBlank() } ?: continue
                        idx++
                        val roomStr = when {
                            !act.roomNumber.isNullOrBlank() -> "Каб. ${act.roomNumber}"
                            !act.roomName.isNullOrBlank() && !act.roomName.equals("Колледж", ignoreCase = true) -> "Каб. ${act.roomName}"
                            else -> ""
                        }
                        val teacherStr = formatTeacherFio(lesson.teacher)
                        dayLessons.add(
                            LessonScheduleItem(
                                id = lesson.scheduleItemId?.toString() ?: "web_${idx}_$dateKey",
                                subject = subj,
                                subjectId = lesson.subjectId ?: 0L,
                                date = dateKey,
                                lessonNumber = idx,
                                startTime = act.beginTime.orEmpty(),
                                endTime = act.endTime.orEmpty(),
                                room = roomStr,
                                teacherName = teacherStr,
                                isOngoing = false,
                                isCanceled = lesson.isCancelled == true,
                                isReplaced = lesson.replaced == true,
                                attendanceStatus = if (lesson.isMissedLesson == true) AttendanceType.ABSENT_UNEXCUSED else AttendanceType.PRESENT,
                                lessonType = lesson.lessonType
                            )
                        )
                    }
                }
            }
            if (result.values.any { it.isNotEmpty() } || gotAnySuccess) {
                break
            }
        }
        result
    }

    private fun parseScheduleShortIntoMap(
        body: com.google.gson.JsonElement?,
        todayStr: String,
        tomorrowStr: String,
        extraHwList: MutableList<HomeworkItem>? = null
    ): MutableMap<String, MutableList<LessonScheduleItem>> {
        val eventMap = mutableMapOf<String, MutableList<LessonScheduleItem>>()
        val rootObj = body?.takeIf { it.isJsonObject }?.asJsonObject ?: return eventMap
        val payloadArr = rootObj.getAsJsonArray("payload") ?: return eventMap
        payloadArr.forEach { dayEl ->
            val dayObj = dayEl.asJsonObject
            val dateKey = dayObj.get("date")?.asString ?: return@forEach
            val lessonsArr = dayObj.getAsJsonArray("lessons") ?: return@forEach
            val dayLessons = eventMap.getOrPut(dateKey) { mutableListOf() }
            lessonsArr.forEachIndexed { idx, lEl ->
                val lObj = lEl.asJsonObject
                val subj = lObj.get("subject_name")?.takeIf { !it.isJsonNull }?.asString ?: "Урок"
                val bTime = lObj.get("begin_time")?.takeIf { !it.isJsonNull }?.asString ?: ""
                val eTime = lObj.get("end_time")?.takeIf { !it.isJsonNull }?.asString ?: ""
                val topic = lObj.get("lesson_name")?.takeIf { !it.isJsonNull }?.asString
                val lId = lObj.get("schedule_item_id")?.takeIf { !it.isJsonNull }?.asLong
                    ?: lObj.get("lesson_id")?.takeIf { !it.isJsonNull }?.asLong
                val sId = lObj.get("subject_id")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                val hwDesc = extractHomeworkDescriptionFromLessonJson(lObj)
                val lReplaced = (lObj.get("replaced")?.takeIf { !it.isJsonNull }?.asBoolean == true) ||
                    (lObj.get("is_replaced")?.takeIf { !it.isJsonNull }?.asBoolean == true)
                val lType = lObj.get("lesson_type")?.takeIf { !it.isJsonNull }?.asString
                dayLessons.add(
                    LessonScheduleItem(
                        id = lId?.toString() ?: "po_${idx}_$dateKey",
                        subject = subj,
                        subjectId = sId,
                        date = dateKey,
                        lessonNumber = idx + 1,
                        startTime = bTime,
                        endTime = eTime,
                        room = "",
                        teacherName = "",
                        isOngoing = false,
                        isCanceled = false,
                        isReplaced = lReplaced,
                        homework = hwDesc,
                        topic = topic,
                        lessonType = lType
                    )
                )
                if (!hwDesc.isNullOrBlank() && extraHwList != null) {
                    val formattedDate = formatApiDateToReadable(dateKey, todayStr, tomorrowStr)
                    extraHwList.add(
                        HomeworkItem(
                            id = "po_hw_${lId ?: 0}_${dateKey}_${idx}_${hwDesc.hashCode()}",
                            lessonId = lId,
                            subject = subj,
                            subjectId = sId,
                            description = hwDesc,
                            date = dateKey,
                            dueDate = formattedDate,
                            isDone = false,
                            rawDueDate = dateKey,
                            rawTargetDate = dateKey,
                            targetDate = formattedDate,
                            assignedDate = dateKey
                        )
                    )
                }
            }
        }
        return eventMap
    }

    /**
     * Дополняет школьное EventCalendar-расписание ФИО учителя, заменой и
     * отменой из web-расписания (`api/family/web/v1/schedule`).
     *
     * EventCalendar не отдаёт `teacher`, а web-расписание отдаёт —
     * склеиваем по `schedule_item_id` (он же `LessonScheduleItem.id`).
     *
     * Учителя уже лежат в кэше расписания приложения, поэтому web вызываем
     * только для дней, где ФИО ещё нет, а ответы кэшируем и не повторяем
     * запрос на каждом обновлении.
     */
    private suspend fun enrichSchoolScheduleFromWeb(
        eventMap: Map<String, List<LessonScheduleItem>>,
        studentId: Long,
        profileId: Long,
        rawToken: String,
        bearerToken: String
    ): Map<String, List<LessonScheduleItem>> = coroutineScope {
        val dates = eventMap.keys.filter { it.isNotBlank() }
        if (dates.isEmpty()) return@coroutineScope eventMap

        val existingById = _weekSchedule.value.values
            .flatten()
            .associateBy { it.id }
        val todayStr = java.time.LocalDate.now().toString()

        fun freshWebLessons(date: String): Map<String, WebScheduleLesson>? {
            val day = webScheduleCache[date] ?: return null
            val fresh = (date < todayStr && day.lessons.isNotEmpty()) ||
                System.currentTimeMillis() - day.fetchedAtMs < webScheduleTtlMs
            return if (fresh) day.lessons else null
        }

        // Запрашиваем только те дни, для которых ФИО ещё неизвестно.
        val toFetch = if (studentId <= 0L) {
            emptyList()
        } else {
            dates.filter { date ->
                if (freshWebLessons(date) != null) return@filter false
                date >= todayStr || eventMap[date].orEmpty().any { item ->
                    val haveTeacher =
                        isRealTeacherName(existingById[item.id]?.teacherName) ||
                            isRealTeacherName(formatTeacherFio(webScheduleCache[date]?.lessons?.get(item.id)?.teacher))
                    // Замену перепроверяем, чтобы подхватить нового учителя.
                    !haveTeacher || item.isReplaced
                }
            }
        }

        val fetched: Map<String, Map<String, WebScheduleLesson>> = if (toFetch.isEmpty()) {
            emptyMap()
        } else {
            toFetch.map { date ->
                async {
                    val previous = webScheduleCache[date]?.lessons.orEmpty()
                    val lessons = runCatching {
                        val resp = MeshNetworkClient.familyWebApi.getSchedule(
                            token = rawToken,
                            profileId = profileId,
                            studentId = studentId,
                            date = date,
                            bearerToken = bearerToken
                        )
                        val result = mutableMapOf<String, WebScheduleLesson>()
                        if (resp.isSuccessful) {
                            resp.body()?.activities.orEmpty().forEach { activity ->
                                val lesson = activity.lesson ?: return@forEach
                                val id = lesson.scheduleItemId?.toString() ?: return@forEach
                                result[id] = lesson
                            }
                        }
                        result
                    }.getOrDefault(emptyMap())
                    // Даже при пустом ответе/ошибке запоминаем время попытки,
                    // чтобы не долбить API на каждом обновлении.
                    val merged = if (lessons.isNotEmpty()) lessons else previous
                    webScheduleCache[date] = WebScheduleDay(System.currentTimeMillis(), merged)
                    date to merged
                }
            }.awaitAll().toMap()
        }

        mergeScheduleMeta(eventMap, existingById) { date ->
            fetched[date] ?: webScheduleCache[date]?.lessons.orEmpty()
        }
    }

    private fun isRealTeacherName(name: String?): Boolean =
        !name.isNullOrBlank() && name != "Учитель"

    /**
     * Переносит уже известные ФИО/замены/отмены на свежее EventCalendar-расписание
     * без сетевых запросов.
     */
    private fun mergeScheduleMeta(
        eventMap: Map<String, List<LessonScheduleItem>>,
        existingById: Map<String, LessonScheduleItem>,
        webLessonsByDate: (String) -> Map<String, WebScheduleLesson>
    ): Map<String, List<LessonScheduleItem>> = eventMap.mapValues { (date, lessons) ->
        val webLessons = webLessonsByDate(date)
        lessons.map { item ->
            val webLesson = webLessons[item.id]
            val webTeacher = formatTeacherFio(webLesson?.teacher)
            val knownTeacher = when {
                webTeacher.isNotBlank() -> webTeacher
                isRealTeacherName(existingById[item.id]?.teacherName) ->
                    existingById[item.id]?.teacherName.orEmpty()
                else -> item.teacherName
            }
            item.copy(
                teacherName = knownTeacher,
                isReplaced = item.isReplaced || webLesson?.replaced == true,
                isCanceled = item.isCanceled || webLesson?.isCancelled == true,
                lessonType = item.lessonType ?: webLesson?.lessonType
            )
        }
    }

    private fun formatTeacherFio(teacher: TeacherResponseDTO?): String {
        if (teacher == null) return ""
        val first = teacher.firstName?.firstOrNull()?.let { "$it." } ?: ""
        val middle = teacher.middleName?.firstOrNull()?.let { "$it." } ?: ""
        return "${teacher.lastName ?: ""} $first$middle".trim()
    }

    private fun mergeScheduleWeekAndCache(
        eventMap: Map<String, List<LessonScheduleItem>>,
        todayStr: String,
        tomorrowStr: String
    ) {
        if (eventMap.isEmpty()) return
        val cutoffStr = java.time.LocalDate.now().minusDays(21).toString()
        val merged = _weekSchedule.value
            .filterKeys { it >= cutoffStr }
            .toMutableMap()
        eventMap.forEach { (dateKey, lessons) ->
            merged[dateKey] = deduplicateDayLessons(lessons)
        }
        _weekSchedule.value = merged
        sessionManager.cachedWeekSchedule = merged
        _scheduleToday.value = merged[todayStr].orEmpty()
        _scheduleTomorrow.value = merged[tomorrowStr].orEmpty()
        sessionManager.cachedScheduleToday = _scheduleToday.value
        sessionManager.cachedScheduleTomorrow = _scheduleTomorrow.value
    }

    fun loadCachedData() {
        try {
            loadCachedDataFromPrefs()
        } catch (e: Exception) {
            // После обновления старый кэш может не содержать новых полей:
            // Gson оставляет не-null списки null, и разбор кэша падает прямо
            // в init на главном потоке. Не роняем запуск — чистим кэш,
            // данные подтянутся из сети.
            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                "CACHE",
                "incompatible cached data (${e.javaClass.simpleName}), cleared"
            )
            runCatching { sessionManager.clearCache() }
            clearToEmpty()
        }
    }

    private fun loadCachedDataFromPrefs() {
        val todayDate = java.time.LocalDate.now()
        val todayStr = todayDate.toString()
        val tomorrowStr = todayDate.plusDays(1).toString()
        val cutoffStr = todayDate.minusDays(21).toString()

        sessionManager.cachedProfile?.let { _studentProfile.value = it }
        sessionManager.cachedWeekSchedule?.let { cachedWeek ->
            val normalizedWeek = cachedWeek
                .filterKeys { it >= cutoffStr }
                .mapValues { (_, lessons) ->
                    deduplicateDayLessons(lessons).map { l ->
                        val (nFiles, nTests) = partitionTestAndFileMaterials(
            l.fileMaterials.orEmpty(),
            l.testMaterials.orEmpty()
        )
                        l.copy(fileMaterials = nFiles, testMaterials = nTests)
                    }
                }
            _weekSchedule.value = normalizedWeek
        }
        val weekFromCache = _weekSchedule.value
        if (weekFromCache.containsKey(todayStr)) {
            _scheduleToday.value = weekFromCache[todayStr].orEmpty()
        } else {
            sessionManager.cachedScheduleToday?.let { today ->
                val validToday = today.filter { it.date.isBlank() || it.date == todayStr }
                _scheduleToday.value = deduplicateDayLessons(validToday).map { l ->
                    val (nFiles, nTests) = partitionTestAndFileMaterials(
            l.fileMaterials.orEmpty(),
            l.testMaterials.orEmpty()
        )
                    l.copy(fileMaterials = nFiles, testMaterials = nTests)
                }
            }
        }
        if (weekFromCache.containsKey(tomorrowStr)) {
            _scheduleTomorrow.value = weekFromCache[tomorrowStr].orEmpty()
        } else {
            sessionManager.cachedScheduleTomorrow?.let { tomorrow ->
                val validTomorrow = tomorrow.filter { it.date.isBlank() || it.date == tomorrowStr }
                _scheduleTomorrow.value = deduplicateDayLessons(validTomorrow).map { l ->
                    val (nFiles, nTests) = partitionTestAndFileMaterials(
            l.fileMaterials.orEmpty(),
            l.testMaterials.orEmpty()
        )
                    l.copy(fileMaterials = nFiles, testMaterials = nTests)
                }
            }
        }
        sessionManager.cachedHomeworkList?.let { cachedHw ->
            _homeworkList.value = cachedHw.map { hw ->
                val (nFiles, nTests) = partitionTestAndFileMaterials(
                    hw.teacherFiles.orEmpty(),
                    hw.testMaterials.orEmpty()
                )
                hw.copy(
                    teacherFiles = nFiles,
                    testMaterials = nTests,
                    hasDigitalTest = hw.hasDigitalTest || nTests.isNotEmpty()
                )
            }
        }
        sessionManager.cachedSubjectSummaries?.let { _subjectSummaries.value = it }
        sessionManager.cachedGamificationProfile?.let { cached ->
            if (cached.coinsCount != 999999999) {
                realCoinsCount = cached.coinsCount
            }
            _gamificationProfile.value = cached.copy(
                infiniteStarsOverride = sessionManager.infiniteStarsOverride,
                coinsCount = if (cached.coinsCount == 999999999) (realCoinsCount ?: 0) else cached.coinsCount
            )
        }
        sessionManager.cachedStarLeaders?.let { _starLeaders.value = it }
        sessionManager.cachedClassmates?.let { _classmates.value = it }
        sessionManager.cachedWorks?.let { _works.value = it }
        sessionManager.cachedRewards?.let { _rewards.value = it }
        sessionManager.cachedProfileRewards?.let { _profileRewards.value = it }
        sessionManager.cachedMealsBalance?.let { _mealsBalance.value = it }
        sessionManager.cachedRatingInfo?.let {
            _ratingInfo.value = it
        }
        val cachedRanks = sessionManager.cachedAcademicClassRanks
        if (!cachedRanks.isNullOrEmpty()) {
            val myGuid = sessionManager.cachedProfile?.contingentGuid.orEmpty()
            _academicClassRanks.value = sortServerRankItems(cachedRanks, myGuid)
        }
        sessionManager.cachedAttendance?.let { _attendance.value = it }
        sessionManager.cachedPeriodsSchedules?.let { raw ->
            val sanitized = sanitizePeriodSchedule(raw)
            _periodsSchedules.value = sanitized
            val vacs = calculateVacationPeriods(sanitized)
            _vacationPeriods.value = vacs
            _upcomingVacation.value = vacs.find { v -> v.isCurrent || v.isUpcoming }
        }
        sessionManager.cachedCorePeriods?.let { cachedCore ->
            _corePeriods.value = cachedCore
        }
        sessionManager.cachedPortfolioAchievements?.let { _portfolioAchievements.value = it }
        sessionManager.cachedPortfolioDiagnostics?.let { cached ->
            val valid = cached.filter { it.id > 0L || it.percent > 0.0 || it.resultMark > 0 }
            if (valid.isNotEmpty()) _portfolioDiagnostics.value = valid
        }
        sessionManager.cachedGovExams?.let { _govExams.value = it }
        sessionManager.cachedEgeOgeExams?.let { _egeOgeExams.value = it }
        sessionManager.cachedCollegeStudentCard?.let { _collegeStudentCard.value = it }
        sessionManager.cachedCollegeStudentCardQr?.let { _collegeStudentCardQr.value = it }
        sessionManager.cachedCollegeAttestations?.let { _collegeAttestations.value = it }
        sessionManager.cachedEventsFeed?.let { cached ->
            _eventsFeed.value = cached.map { item ->
                if (item.datetime.isNotBlank()) {
                    item.copy(formattedTime = formatFeedEventDateTime(item.datetime))
                } else {
                    item
                }
            }
        }
    }

    suspend fun saveAuthToken(token: String) {
        sessionManager.clearCache()
        launchUrlCache.clear()
        materialToHomeworkEntryCache.clear()
        entryStudentToHomeworkEntryCache.clear()
        challengeToMaterialEntryCache.clear()
        lastUnauthorizedNotifyMs = 0L
        MeshNetworkClient.resetAuthState()
        ru.mesh.expressive.data.remote.OAuthManager.resetGlobalRefreshState()
        val clean = ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(token)
        sessionManager.authToken = clean
        ru.mesh.expressive.data.remote.OAuthManager.syncAupdCookieIfPresent(sessionManager, clean)
        clearToEmpty()
        fetchRemoteData(forceRefresh = true)
    }

    private fun clearToEmpty() {
        launchUrlCache.clear()
        materialToHomeworkEntryCache.clear()
        entryStudentToHomeworkEntryCache.clear()
        challengeToMaterialEntryCache.clear()
        _studentProfile.value = StudentProfile()
        _weekSchedule.value = emptyMap()
        _scheduleToday.value = emptyList()
        _scheduleTomorrow.value = emptyList()
        _homeworkList.value = emptyList()
        _subjectSummaries.value = emptyList()
        _gamificationProfile.value = GamificationProfile()
        _starLeaders.value = emptyList()
        _classmates.value = emptyList()
        _rewards.value = emptyList()
        _profileRewards.value = emptyList()
        _works.value = emptyList()
        _mealsBalance.value = MealsBalance()
        _ratingInfo.value = RatingInfo()
        _attendance.value = AttendanceSummary()
        _portfolioAchievements.value = emptyList()
        _portfolioDiagnostics.value = emptyList()
        _govExams.value = emptyList()
        _egeOgeExams.value = emptyList()
        _collegeStudentCard.value = null
        _collegeStudentCardQr.value = null
        _collegeStudentCardNotFound.value = false
        _collegeStudentCardError.value = null
        _collegeAttestations.value = emptyMap()
        _collegeAttestationError.value = null
        // Не оставляем демо/прошлогодние «Учебные навыки» после входа:
        // иначе первый экран показывает 2025-2026 и не запрашивает новый год.
        _softSkillsState.value = SoftSkillsUiState()
    }



    /**
     * Лёгкое фоновое обновление только оценок (отдельный поток раз в 2 мин).
     */
    suspend fun refreshMarksOnly() = withContext(Dispatchers.IO) {
        if (isFetchingRemote.get() || !sessionManager.isLoggedIn) return@withContext
        if (RegionRegistry.currentRegion.isGosuslugiProvider) {
            fetchGosuslugiRemoteDataInternal()
            return@withContext
        }

        val dynamicStudentId = sessionManager.studentId
        val dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L
        var rawToken = sessionManager.authToken?.takeIf { it.isNotBlank() } ?: return@withContext
        var cleanRaw = ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(rawToken)
        if (ru.mesh.expressive.data.local.TokenUtils.isJwtExpired(cleanRaw)) {
            val outcome = refreshTokenWithOutcome(failedToken = cleanRaw)
            val refreshed = outcome.newToken?.let { ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(it) }
            if (!refreshed.isNullOrBlank()) {
                rawToken = refreshed
                cleanRaw = refreshed
            } else if (!outcome.networkError && outcome.shouldNotifyUnauthorized) {
                notifyUnauthorized()
                return@withContext
            }
        }
        val bearerToken = "Bearer $cleanRaw"
        if (dynamicStudentId <= 0L) return@withContext
        runCatching {
            val mobileResp = MeshNetworkClient.familyMobileApi.getSubjectMarksShort(
                bearerToken,
                dynamicProfileId,
                RegionRegistry.currentRegion.mesSubsystem,
                "diary-mobile",
                dynamicStudentId,
                "no-cache"
            )
            val marksResp = if (mobileResp.isSuccessful && mobileResp.body()?.payload != null) {
                mobileResp
            } else if (RegionRegistry.currentRegion.isCollege) {
                runCatching {
                    MeshNetworkClient.familyWebApi.getSubjectMarksShort(
                        token = rawToken.removePrefix("Bearer ").trim(),
                        profileId = dynamicProfileId,
                        studentId = dynamicStudentId,
                        bearerToken = bearerToken
                    )
                }.getOrNull()?.takeIf { it.isSuccessful && it.body()?.payload != null } ?: mobileResp
            } else {
                mobileResp
            }
            if (marksResp.isSuccessful && marksResp.body()?.payload != null) {
                val subjectsList = marksResp.body()!!.payload.orEmpty()
                val oldMap = _subjectSummaries.value.associateBy { it.subject }
                val summaries = subjectsList.map { subj ->
                    val sName = subj.subjectName ?: ""
                    val sId = subj.subjectId ?: 0L
                    val rawMarks = subj.marks.orEmpty().ifEmpty { subj.periods.orEmpty().flatMap { it.marks.orEmpty() } }
                    val mapped = rawMarks.map { m ->
                        val rawStr = m.value?.trim() ?: ""
                        val isPt = m.isPoint == true || !m.pointDate.isNullOrBlank() || rawStr.endsWith(".") || rawStr == "."
                        val cleanStr = rawStr.removeSuffix(".").removeSuffix("*").trim()
                        val cleanVal = cleanStr.toIntOrNull() ?: 0
                        val isPtCorrected = rawStr.contains("*") || rawStr.endsWith("*")
                        MarkItem(
                            id = m.id?.toString() ?: "",
                            subject = sName,
                            subjectId = sId,
                            value = cleanVal,
                            rawValue = rawStr,
                            isPoint = isPt,
                            pointDate = m.pointDate,
                            weight = m.weight ?: 1.0,
                            date = m.date ?: "",
                            topic = m.controlFormName ?: m.comment ?: "",
                            isExam = m.isExam == true,
                            controlFormName = m.controlFormName,
                            comment = m.comment,
                            createdAt = m.date,
                            isPointCorrected = isPtCorrected,
                            hasCorrection = isPtCorrected
                        )
                    }.distinctBy { it.id.ifBlank { "${it.date}_${it.rawValue}_${it.topic}" } }
                    val prev = oldMap[sName]
                    val prevMarks = prev?.marks.orEmpty()
                    val finalMarks = if (mapped.isNotEmpty()) {
                        val mappedIds = mapped.mapNotNull { it.id.takeIf(String::isNotBlank) }.toHashSet()
                        val minMappedDate = mapped
                            .mapNotNull { it.date.substringBefore("T").trim().takeIf(String::isNotBlank) }
                            .minOrNull()
                        val preservedOlder = prevMarks.filter { oldM ->
                            val notInMapped = oldM.id.isBlank() || oldM.id !in mappedIds
                            val oldDate = oldM.date.substringBefore("T").trim()
                            notInMapped && (minMappedDate == null || (oldDate.isNotBlank() && oldDate < minMappedDate))
                        }
                        (mapped + preservedOlder)
                            .distinctBy { it.id.ifBlank { "${it.date}_${it.rawValue}_${it.topic}" } }
                            .sortedWith(
                                compareByDescending<MarkItem> { it.createdAt ?: it.date }
                                    .thenByDescending { it.id.toLongOrNull() ?: 0L }
                            )
                    } else {
                        prevMarks
                    }
                    val validMarks = finalMarks.filter { (!it.isPoint || it.isPointExpired) && it.effectiveValue in 2..5 }
                    val totalWeight = validMarks.sumOf { it.weight }
                    val avg = if (totalWeight > 0.0) validMarks.sumOf { it.effectiveValue * it.weight } / totalWeight else (subj.average?.replace(",", ".")?.toDoubleOrNull() ?: 0.0)
                    SubjectSummary(
                        subject = sName,
                        subjectId = if (sId > 0L) sId else (prev?.subjectId ?: 0L),
                        averageMark = avg,
                        marks = finalMarks,
                        periods = prev?.periods.orEmpty(),
                        targetMark = prev?.targetMark ?: 4.60,
                        finalMark = prev?.finalMark
                    )
                }
                if (summaries.isNotEmpty()) {
                    val oldSummaries = _subjectSummaries.value
                    _subjectSummaries.value = summaries
                    sessionManager.cachedSubjectSummaries = summaries
                    ru.mesh.expressive.MeshApplication.appContext?.let { ctx ->
                        ru.mesh.expressive.util.MarksNotificationManager.processDiffAndNotify(
                            ctx, sessionManager, oldSummaries, summaries
                        )
                    }
                }
            }
        }
    }

    suspend fun fetchRemoteData(
        forceRefresh: Boolean = false,
        onCriticalDataReady: (() -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        if (!isFetchingRemote.compareAndSet(false, true)) {
            if (forceRefresh) {
                pendingForceRefresh.set(true)
            }
            return@withContext
        }
        try {
            fetchRemoteDataInternal(
                forceRefresh = forceRefresh,
                onCriticalDataReady = onCriticalDataReady
            )
            while (pendingForceRefresh.getAndSet(false)) {
                fetchRemoteDataInternal(forceRefresh = true)
            }
            _isOffline.value = false
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Без сети часть вложенных запросов может выбросить исключение
            // наружу. Кэш уже загружен, поэтому не роняем приложение, а
            // показываем офлайн-состояние только при реальном отсутствии сети.
            _isOffline.value = shouldMarkOffline(failure)
            runCatching {
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "REMOTE_REFRESH",
                    failure.javaClass.simpleName
                )
            }
        } finally {
            isFetchingRemote.set(false)
        }
    }

    private fun shouldMarkOffline(failure: Throwable): Boolean {
        val networkState = runCatching {
            val cm = sessionManager.appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager ?: return@runCatching null
            val active = cm.activeNetwork ?: return@runCatching false to false
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false to false
            val hasInternet = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val hasValidated = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            hasInternet to hasValidated
        }.getOrNull()

        if (networkState != null) {
            val (hasInternet, hasValidated) = networkState
            if (!hasInternet) return true
            if (hasValidated) return false
        }

        var cur: Throwable? = failure
        var depth = 0
        while (cur != null && depth < 8) {
            when (cur) {
                is java.net.UnknownHostException,
                is java.net.ConnectException,
                is java.net.NoRouteToHostException,
                is java.net.SocketTimeoutException,
                is java.net.SocketException,
                is java.io.InterruptedIOException -> return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    internal val gosuslugiApi by lazy {
        ru.mesh.expressive.data.remote.GosuslugiApiClient.create(sessionManager)
    }

    private val esiaProfileApi by lazy {
        ru.mesh.expressive.data.remote.GosuslugiApiClient.createEsiaProfileApi(sessionManager)
    }

    private val gosuslugiAuth by lazy {
        ru.mesh.expressive.data.remote.GosuslugiAuthManager(sessionManager)
    }

    internal suspend fun <T> executeGosuslugiWithRefresh(
        call: suspend () -> retrofit2.Response<T>
    ): retrofit2.Response<T> {
        val first = call()
        if (first.code() == 401) {
            val refreshRes = gosuslugiAuth.refreshSession()
            if (refreshRes.isSuccess) {
                val second = call()
                if (second.code() != 401) return second
            }
            val esiaRes = gosuslugiAuth.refreshSession(forceEsiaRefresh = true)
            if (esiaRes.isSuccess) {
                val third = call()
                if (third.code() != 401) return third
            }
            notifyUnauthorized()
        }
        return first
    }

    private suspend fun fetchRemoteDataInternal(
        forceRefresh: Boolean = false,
        onCriticalDataReady: (() -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        if (ru.mesh.expressive.data.remote.RegionRegistry.currentRegion.isGosuslugiProvider) {
            fetchGosuslugiRemoteDataInternal()
            return@withContext
        }
        val rawToken = sessionManager.authToken
        if (rawToken.isNullOrBlank()) {
            return@withContext
        }

        var cleanToken = ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(rawToken)
        if (ru.mesh.expressive.data.local.TokenUtils.isJwtExpired(cleanToken)) {
            val outcome = refreshTokenWithOutcome(failedToken = cleanToken)
            val refreshed = outcome.newToken
                ?.let { ru.mesh.expressive.data.local.TokenUtils.normalizeRawToken(it) }
                ?.takeIf { it.isNotBlank() }
            if (refreshed != null) {
                cleanToken = refreshed
            } else if (outcome.networkError) {
                _isOffline.value = true
                return@withContext
            } else {
                notifyUnauthorized()
                return@withContext
            }
        }
        fun currentRawAndBearer(): Pair<String, String> {
            val latest = sessionManager.authToken?.trim().orEmpty()
            val cleaned = if (latest.startsWith("Bearer ", ignoreCase = true)) {
                latest.substring(7).trim()
            } else {
                latest
            }.ifBlank { cleanToken }
            return cleaned to "Bearer $cleaned"
        }

        val bearerToken = "Bearer $cleanToken"

        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val todayDate = Date()
        val todayStr = sdf.format(todayDate)
        val yesterdayStr = sdf.format(Date(System.currentTimeMillis() - 86400000L))
        val tomorrowStr = sdf.format(Date(System.currentTimeMillis() + 86400000L))
        val weekAgoStr = sdf.format(Date(System.currentTimeMillis() - 7L * 86400000L))
        val twoWeeksAgoStr = sdf.format(Date(System.currentTimeMillis() - 14L * 86400000L))
        val twoWeeksAheadStr = sdf.format(Date(System.currentTimeMillis() + 14L * 86400000L))

        val cal = java.util.Calendar.getInstance()
        val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
        val daysSinceMonday = if (dow == java.util.Calendar.SUNDAY) 6 else dow - java.util.Calendar.MONDAY
        cal.add(java.util.Calendar.DAY_OF_MONTH, -daysSinceMonday)
        val mondayStr = sdf.format(cal.time)
        val calEnd = cal.clone() as java.util.Calendar
        calEnd.add(java.util.Calendar.DAY_OF_MONTH, 20) // Загрузка на 3 недели (текущая + 2 недели вперед)
        val twoWeeksSundayStr = sdf.format(calEnd.time)

        var dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L
        var dynamicStudentId = sessionManager.studentId
        var dynamicPersonId = sessionManager.personId

        // 1. Получение профиля (Mobile API / Profile Info)
        try {
            fun orderCandidates(items: List<ProfileInfoItemDTO>?): List<ProfileInfoItemDTO> {
                if (items.isNullOrEmpty()) return emptyList()
                return items.filter { it.id != 0L }
                    .sortedBy { item ->
                        when {
                            item.type.equals("StudentProfile", ignoreCase = true) -> 0
                            item.type.equals("ParentProfile", ignoreCase = true) -> 1
                            else -> 2
                        }
                    }
                    .distinctBy { "${it.id}_${it.type.orEmpty()}" }
            }

            fun roleIdFor(profile: ProfileInfoItemDTO?, isCollege: Boolean): String {
                return if (profile?.type.equals("ParentProfile", ignoreCase = true)) {
                    "2"
                } else if (isCollege) {
                    "32"
                } else {
                    "1"
                }
            }

            fun candidateRolesFor(profile: ProfileInfoItemDTO?, rawToken: String, isCollege: Boolean): List<String> {
                val jwtRoles = ru.mesh.expressive.data.local.TokenUtils.extractRoleIds(rawToken)
                val primary = roleIdFor(profile, isCollege)
                val defaults = if (isCollege) listOf("32", "2", "1") else listOf("1", "2")
                return (listOf(primary) + jwtRoles + defaults)
                    .filter { it == "1" || it == "2" || it == "32" }
                    .distinct()
            }

            fun applyRoleId(roleId: String): Boolean {
                val normalized = if (roleId == "2" || roleId == "1") roleId else "32"
                val changed = normalized != sessionManager.collegeRoleId
                if (changed) {
                    sessionManager.collegeRoleId = normalized
                } else {
                    RegionRegistry.setCollegeRoleId(normalized)
                }
                return changed
            }

            fun hasUsableProfileBody(resp: retrofit2.Response<WebProfileResponse>): Boolean {
                val body = resp.body() ?: return false
                return !body.children.isNullOrEmpty() || body.profile != null
            }

            suspend fun probeProfileCandidates(
                candidates: List<ProfileInfoItemDTO>,
                fallbackProfileId: Long,
                isCollege: Boolean
            ): Pair<retrofit2.Response<WebProfileResponse>, Long>? {
                val (latestRaw, latestBearer) = currentRawAndBearer()
                val idsToTry = candidates.ifEmpty {
                    listOfNotNull(fallbackProfileId.takeIf { it > 0L }?.let { ProfileInfoItemDTO(id = it, type = null) })
                }
                val preferredRoleId = idsToTry.firstOrNull()
                    ?.let { candidateRolesFor(it, latestRaw, isCollege).firstOrNull() }
                    ?: sessionManager.collegeRoleId
                var lastNonEmptyFailure: Pair<retrofit2.Response<WebProfileResponse>, Long>? = null
                for (cand in idsToTry) {
                    for (roleId in candidateRolesFor(cand, latestRaw, isCollege)) {
                        applyRoleId(roleId)
                        val resp = MeshNetworkClient.familyMobileApi.getMobileProfile(
                            token = latestBearer,
                            profileId = cand.id,
                            skipUnauthNotify = "1"
                        )
                        if (resp.isSuccessful && hasUsableProfileBody(resp)) {
                            return resp to cand.id
                        }
                        lastNonEmptyFailure = resp to cand.id
                        if (resp.code() != 401 && resp.code() != 403) break
                    }
                }
                applyRoleId(preferredRoleId)
                return lastNonEmptyFailure
            }

            val (initRaw, initBearer) = currentRawAndBearer()
            var cachedCandidates: List<ProfileInfoItemDTO> = emptyList()
            if (dynamicProfileId == 0L) {
                try {
                    val infoResp = if (RegionRegistry.currentRegion.isCollege) {
                        MeshNetworkClient.profileInfoApi.getCollegeProfileInfo(initBearer, initRaw)
                    } else {
                        MeshNetworkClient.profileInfoApi.getProfileInfo(initBearer, initRaw)
                    }
                    if (infoResp.isSuccessful && !infoResp.body().isNullOrEmpty()) {
                        cachedCandidates = orderCandidates(infoResp.body())
                        val firstProfile = cachedCandidates.firstOrNull()
                        if (firstProfile != null) {
                            dynamicProfileId = firstProfile.id
                            sessionManager.profileId = dynamicProfileId.toString()
                            applyRoleId(roleIdFor(firstProfile, RegionRegistry.currentRegion.isCollege))
                        }
                    }
                } catch (_: Exception) {}
                if (dynamicProfileId == 0L && !RegionRegistry.currentRegion.isCollege) {
                    try {
                        val fallbackInfoResp = MeshNetworkClient.profileInfoApi.getCollegeProfileInfo(initBearer, initRaw)
                        if (fallbackInfoResp.isSuccessful && !fallbackInfoResp.body().isNullOrEmpty()) {
                            val collegeCandidates = orderCandidates(fallbackInfoResp.body())
                            val firstProfile = collegeCandidates.firstOrNull()
                            if (firstProfile != null) {
                                cachedCandidates = collegeCandidates
                                dynamicProfileId = firstProfile.id
                                sessionManager.profileId = dynamicProfileId.toString()
                                sessionManager.selectedRegionId = RegionRegistry.REGION_MOSCOW_COLLEGE
                                RegionRegistry.setActiveRegion(RegionRegistry.REGION_MOSCOW_COLLEGE)
                                applyRoleId(roleIdFor(firstProfile, isCollege = true))
                            }
                        }
                    } catch (_: Exception) {}
                }
            }

            var mobileProfileResp = MeshNetworkClient.familyMobileApi.getMobileProfile(
                token = currentRawAndBearer().second,
                profileId = dynamicProfileId,
                skipUnauthNotify = "1"
            )
            if (!mobileProfileResp.isSuccessful || !hasUsableProfileBody(mobileProfileResp)) {
                try {
                    val (curRaw, curBearer) = currentRawAndBearer()
                    val infoResp = if (RegionRegistry.currentRegion.isCollege) {
                        MeshNetworkClient.profileInfoApi.getCollegeProfileInfo(curBearer, curRaw)
                    } else {
                        MeshNetworkClient.profileInfoApi.getProfileInfo(curBearer, curRaw)
                    }
                    if (infoResp.isSuccessful && !infoResp.body().isNullOrEmpty()) {
                        val candidates = orderCandidates(infoResp.body())
                        val probed = probeProfileCandidates(candidates, dynamicProfileId, RegionRegistry.currentRegion.isCollege)
                        if (probed != null && probed.first.isSuccessful && hasUsableProfileBody(probed.first)) {
                            mobileProfileResp = probed.first
                            if (probed.second != dynamicProfileId) {
                                dynamicProfileId = probed.second
                                sessionManager.profileId = probed.second.toString()
                                dynamicStudentId = 0L
                                dynamicPersonId = 0L
                            }
                        } else if (probed != null) {
                            mobileProfileResp = probed.first
                        }
                    }
                } catch (_: Exception) {}
            }

            // Автодетект Колледжа МЭШ (СПО), если пользователь вошёл с дефолтным регионом Москва (77),
            // но школьный профиль не найден или пуст
            if (RegionRegistry.currentRegion.rgn == RegionRegistry.REGION_MOSCOW &&
                (!mobileProfileResp.isSuccessful || mobileProfileResp.body()?.children.isNullOrEmpty())
            ) {
                val prevRoleId = sessionManager.collegeRoleId
                val prevProfileId = dynamicProfileId
                try {
                    RegionRegistry.setActiveRegion(RegionRegistry.REGION_MOSCOW_COLLEGE)
                    val (curRaw, curBearer) = currentRawAndBearer()
                    val collegeInfoResp = MeshNetworkClient.profileInfoApi.getCollegeProfileInfo(curBearer, curRaw)
                    val collegeCandidates = if (collegeInfoResp.isSuccessful) {
                        orderCandidates(collegeInfoResp.body())
                    } else {
                        emptyList()
                    }
                    val probedCollege = probeProfileCandidates(collegeCandidates, dynamicProfileId, isCollege = true)
                    val collegeMobileResp = probedCollege?.first
                    val hasCollegeMobileSuccess = collegeMobileResp != null && collegeMobileResp.isSuccessful && hasUsableProfileBody(collegeMobileResp)
                    val resolvedCollegeId = if (hasCollegeMobileSuccess) {
                        probedCollege!!.second
                    } else {
                        collegeCandidates.firstOrNull()?.id ?: dynamicProfileId
                    }
                    if (hasCollegeMobileSuccess || collegeCandidates.isNotEmpty()) {
                        val matchedRoleId = RegionRegistry.collegeRoleId
                        if (resolvedCollegeId != prevProfileId && resolvedCollegeId > 0L) {
                            dynamicStudentId = 0L
                            dynamicPersonId = 0L
                            sessionManager.clearSessionIdentity(clearProfileId = false)
                            _studentProfile.value = StudentProfile()
                        }
                        sessionManager.collegeRoleId = matchedRoleId
                        if (resolvedCollegeId > 0L) {
                            dynamicProfileId = resolvedCollegeId
                            sessionManager.profileId = resolvedCollegeId.toString()
                        }
                        sessionManager.selectedRegionId = RegionRegistry.REGION_MOSCOW_COLLEGE
                        if (collegeMobileResp != null) {
                            mobileProfileResp = collegeMobileResp
                        }
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "COLLEGE_AUTO",
                            "Auto-switched region to MOSCOW_COLLEGE (profileId=$resolvedCollegeId, role=${RegionRegistry.collegeRoleId}, mobileOk=$hasCollegeMobileSuccess, ${ru.mesh.expressive.data.local.TokenUtils.describeJwtForDiagnostics(curRaw)})"
                        )
                    } else {
                        sessionManager.collegeRoleId = prevRoleId
                        RegionRegistry.setActiveRegion(RegionRegistry.REGION_MOSCOW)
                    }
                } catch (_: Exception) {
                    sessionManager.collegeRoleId = prevRoleId
                    RegionRegistry.setActiveRegion(RegionRegistry.REGION_MOSCOW)
                }
            }

            var collegeProfEduHealthy = false
            if (RegionRegistry.currentRegion.isCollege && mobileProfileResp.code() == 401) {
                val (curRaw, curBearer) = currentRawAndBearer()
                try {
                    val infoResp = MeshNetworkClient.profileInfoApi.getCollegeProfileInfo(curBearer, curRaw)
                    if (infoResp.isSuccessful && !infoResp.body().isNullOrEmpty()) {
                        collegeProfEduHealthy = true
                    }
                    val infoSummary = infoResp.body()?.joinToString(",") { "${it.id}:${it.type}" } ?: "null"
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "AUTH_PROBE",
                        "College profile_info -> HTTP ${infoResp.code()} [$infoSummary]"
                    )
                } catch (e: Exception) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log("AUTH_PROBE", "College profile_info err: ${e.javaClass.simpleName}")
                }

                try {
                    val ayResp = ru.mesh.expressive.data.remote.MeshExtendedNetworkClient.ejCoreExtendedApi.getAcademicYears(
                        token = curBearer,
                        profileId = dynamicProfileId
                    )
                    if (ayResp.isSuccessful) collegeProfEduHealthy = true
                    val aySnippet = ayResp.body()?.toString()?.take(80) ?: ayResp.errorBody()?.string()?.take(80) ?: ""
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "AUTH_PROBE",
                        "College profeducation/academic_years -> HTTP ${ayResp.code()} $aySnippet"
                    )
                } catch (e: Exception) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log("AUTH_PROBE", "College profeducation/academic_years err: ${e.javaClass.simpleName}")
                }

                try {
                    val psResp = ru.mesh.expressive.data.remote.MeshExtendedNetworkClient.ejCoreExtendedApi.getCorePeriodsSchedules(
                        token = curBearer,
                        profileId = dynamicProfileId,
                        studentProfileId = dynamicProfileId
                    )
                    if (psResp.isSuccessful) collegeProfEduHealthy = true
                    val psCount = psResp.body()?.size ?: -1
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "AUTH_PROBE",
                        "College profeducation/periods_schedules -> HTTP ${psResp.code()} size=$psCount"
                    )
                } catch (e: Exception) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log("AUTH_PROBE", "College profeducation/periods_schedules err: ${e.javaClass.simpleName}")
                }

                val workarounds = listOf(
                    Triple("1", null, null),
                    Triple(null, "familymp", null),
                    Triple("1", "familymp", null),
                    Triple(null, null, "1"),
                    Triple(null, "familymp", "1"),
                    Triple("1", "familymp", "1")
                )
                for ((tryAuthToken, trySubsystem, trySkipRewrite) in workarounds) {
                    try {
                        val probeResp = MeshNetworkClient.familyMobileApi.getMobileProfile(
                            token = curBearer,
                            profileId = dynamicProfileId,
                            skipUnauthNotify = "1",
                            forceAuthToken = tryAuthToken,
                            forceSubsystem = trySubsystem,
                            skipProfeducationRewrite = trySkipRewrite
                        )
                        val body = probeResp.body()
                        val childrenCnt = body?.children?.size ?: 0
                        val profId = body?.profile?.id
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "AUTH_PROBE",
                            "College mobile probe (authToken=${tryAuthToken == "1"}, sub=${trySubsystem ?: "familypom"}, direct=${trySkipRewrite == "1"}, pid=$dynamicProfileId, role=${RegionRegistry.collegeRoleId}) -> HTTP ${probeResp.code()} children=$childrenCnt profId=$profId"
                        )
                        if (probeResp.isSuccessful && childrenCnt > 0) {
                            RegionRegistry.collegeForceAuthToken = (tryAuthToken == "1")
                            RegionRegistry.collegeMobileSubsystemOverride = trySubsystem
                            RegionRegistry.collegeUseDirectFamilyMobile = (trySkipRewrite == "1")
                            mobileProfileResp = probeResp
                            break
                        }
                    } catch (_: Exception) {}
                }

                if (collegeProfEduHealthy && dynamicProfileId > 0L && (!mobileProfileResp.isSuccessful || mobileProfileResp.body()?.children.isNullOrEmpty())) {
                    if (dynamicStudentId == 0L) {
                        dynamicStudentId = dynamicProfileId
                        sessionManager.studentId = dynamicProfileId
                    }
                    if (dynamicPersonId == 0L) {
                        dynamicPersonId = dynamicProfileId
                        sessionManager.personId = dynamicProfileId
                    }
                    val jwtGuid = ru.mesh.expressive.data.local.TokenUtils.extractPersonGuid(curRaw)
                    val curProf = _studentProfile.value
                    val nextProf = curProf.copy(
                        id = curProf.id.ifBlank { dynamicProfileId.toString() },
                        personId = if (curProf.personId == 0L) dynamicProfileId else curProf.personId,
                        contingentGuid = curProf.contingentGuid.ifBlank { jwtGuid ?: "" }
                    )
                    _studentProfile.value = nextProf
                    sessionManager.cachedProfile = nextProf
                }
            }

            if (!mobileProfileResp.isSuccessful || mobileProfileResp.body() == null) {
                val (curRaw, curBearer) = currentRawAndBearer()
                try {
                    val webProfileResp = MeshNetworkClient.familyWebApi.getProfile(
                        token = curRaw,
                        profileId = dynamicProfileId,
                        bearerToken = curBearer,
                        skipUnauthNotify = "1"
                    )
                    val webChildren = webProfileResp.body()?.children?.size ?: 0
                    val webProfId = webProfileResp.body()?.profile?.id
                    if (webProfileResp.isSuccessful && webProfileResp.body() != null && (!RegionRegistry.currentRegion.isCollege || webChildren > 0)) {
                        if (mobileProfileResp.code() == 401) {
                            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                                "AUTH_PROBE",
                                "mobile 401 while web 200 (rgn=${RegionRegistry.currentRegion.rgn}, college=${RegionRegistry.currentRegion.isCollege}, pid=$dynamicProfileId, webChildren=$webChildren, webProfId=$webProfId, role=${RegionRegistry.collegeRoleId}, ${ru.mesh.expressive.data.local.TokenUtils.describeJwtForDiagnostics(curRaw)})"
                            )
                        }
                        mobileProfileResp = webProfileResp
                    } else if ((mobileProfileResp.code() == 401 || webProfileResp.code() == 401) && !collegeProfEduHealthy) {
                        val prefix = if (RegionRegistry.currentRegion.isCollege) "College profile 401" else "Profile 401"
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "AUTH_PROBE",
                            "$prefix (rgn=${RegionRegistry.currentRegion.rgn}, pid=$dynamicProfileId, webHttp=${webProfileResp.code()}, webChildren=$webChildren, webProfId=$webProfId, role=${RegionRegistry.collegeRoleId}, ${ru.mesh.expressive.data.local.TokenUtils.describeJwtForDiagnostics(curRaw)})"
                        )
                        notifyUnauthorized()
                    }
                } catch (_: Exception) {
                    if (mobileProfileResp.code() == 401 && !collegeProfEduHealthy) {
                        val prefix = if (RegionRegistry.currentRegion.isCollege) "College profile 401" else "Profile 401"
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "AUTH_PROBE",
                            "$prefix (rgn=${RegionRegistry.currentRegion.rgn}, pid=$dynamicProfileId, role=${RegionRegistry.collegeRoleId}, ${ru.mesh.expressive.data.local.TokenUtils.describeJwtForDiagnostics(curRaw)})"
                        )
                        notifyUnauthorized()
                    }
                }
            }

            val profileResp = mobileProfileResp

            if (profileResp.isSuccessful && profileResp.body() != null) {
                val body = profileResp.body()!!
                val prof = body.profile
                val childrenSummaries = body.children.mapNotNull { c ->
                    val cid = c.id?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    ChildProfileSummary(
                        id = cid,
                        firstName = c.firstName.orEmpty(),
                        lastName = c.lastName.orEmpty(),
                        middleName = c.middleName.orEmpty(),
                        className = c.className.orEmpty(),
                        schoolName = c.school?.shortName ?: c.school?.name.orEmpty()
                    )
                }
                if (childrenSummaries.isNotEmpty()) {
                    _childrenList.value = childrenSummaries
                    sessionManager.cachedChildrenList = childrenSummaries
                }
                val isParent = RegionRegistry.collegeRoleId == "2" ||
                    body.children.size > 1 ||
                    (prof?.id != null && body.children.isNotEmpty() && prof.id != body.children.first().id)
                _isParentAccount.value = isParent
                sessionManager.isParentAccount = isParent

                val savedChildId = sessionManager.selectedChildId?.toLongOrNull()
                val child = body.children.firstOrNull { it.id == savedChildId }
                    ?: body.children.firstOrNull()
                if (child?.id != null) {
                    sessionManager.selectedChildId = child.id.toString()
                }

                if (prof?.id != null && (!RegionRegistry.currentRegion.isCollege || dynamicProfileId == 0L)) {
                    dynamicProfileId = prof.id
                    sessionManager.profileId = prof.id.toString()
                }

                if (child != null) {
                    val cUid = child.classUid ?: ""
                    val cUnitId = child.classUnitId ?: 0L
                    val sId = child.id ?: dynamicStudentId
                    val pId = child.id ?: dynamicProfileId

                    sessionManager.classUid = cUid
                    sessionManager.classUnitId = cUnitId
                    sessionManager.studentId = sId
                    sessionManager.personId = pId
                    if (dynamicProfileId == 0L) dynamicProfileId = pId
                    dynamicStudentId = sId
                    dynamicPersonId = pId

                    val profileObj = StudentProfile(
                        id = child.id?.toString() ?: "",
                        personId = child.id ?: 0L,
                        contingentGuid = child.contingentGuid ?: _studentProfile.value.contingentGuid,
                        classUid = cUid,
                        classUnitId = cUnitId,
                        classLevelId = child.classLevelId ?: 0,
                        schoolId = child.school?.id ?: child.school?.globalSchoolId ?: _studentProfile.value.schoolId,
                        globalSchoolId = child.school?.globalSchoolId ?: child.school?.id ?: _studentProfile.value.globalSchoolId,
                        firstName = child.firstName ?: "",
                        lastName = child.lastName ?: "",
                        middleName = child.middleName ?: "",
                        className = child.className ?: "",
                        schoolName = child.school?.shortName ?: child.school?.name ?: "",
                        gpa = _studentProfile.value.gpa,
                        gradeBookNumber = child.gradeBookNumber ?: _studentProfile.value.gradeBookNumber,
                        gradeBookDate = child.gradeBookDate ?: _studentProfile.value.gradeBookDate,
                        professionSpecialtyName = child.professionSpecialtyName ?: _studentProfile.value.professionSpecialtyName,
                        professionSpecialtyCode = child.professionSpecialtyCode ?: _studentProfile.value.professionSpecialtyCode
                    )
                    _studentProfile.value = profileObj
                    sessionManager.cachedProfile = profileObj
                } else if (prof != null) {
                    val fallbackId = prof.id ?: dynamicProfileId
                    val shouldUpdateCollegeStudent = RegionRegistry.currentRegion.isCollege &&
                        fallbackId != 0L &&
                        dynamicProfileId == fallbackId &&
                        dynamicStudentId != fallbackId
                    if ((dynamicStudentId == 0L && fallbackId != 0L) || shouldUpdateCollegeStudent) {
                        dynamicStudentId = fallbackId
                        sessionManager.studentId = fallbackId
                        sessionManager.personId = fallbackId
                    }
                    val profileObj = _studentProfile.value.copy(
                        id = prof.id?.toString() ?: "",
                        personId = fallbackId,
                        firstName = prof.firstName ?: "",
                        lastName = prof.lastName ?: "",
                        middleName = prof.middleName ?: ""
                    )
                    _studentProfile.value = profileObj
                    sessionManager.cachedProfile = profileObj
                }
            }
        } catch (_: Exception) {}

        val activeGuid = _studentProfile.value.contingentGuid
        val activeClassUid = _studentProfile.value.classUid

        val extraHwList = mutableListOf<HomeworkItem>()

        suspend fun <T> fetchMobileOrWeb(
            mobileCall: suspend (bearer: String) -> retrofit2.Response<T>,
            webCall: suspend (raw: String, bearer: String) -> retrofit2.Response<T>
        ): retrofit2.Response<T> {
            val (raw, bearer) = currentRawAndBearer()
            val mobileResp = try {
                mobileCall(bearer)
            } catch (_: Exception) {
                null
            }
            if (mobileResp != null && mobileResp.isSuccessful && mobileResp.body() != null) {
                return mobileResp
            }
            if (RegionRegistry.currentRegion.isCollege) {
                val webResp = try {
                    webCall(raw, bearer)
                } catch (_: Exception) {
                    null
                }
                if (webResp != null && webResp.isSuccessful && webResp.body() != null) {
                    return webResp
                }
                return mobileResp ?: webResp ?: try {
                    mobileCall(bearer)
                } catch (e: Exception) {
                    throw e
                }
            }
            val webResp = try {
                webCall(raw, bearer)
            } catch (_: Exception) {
                null
            }
            if (webResp != null && webResp.isSuccessful && webResp.body() != null) {
                return webResp
            }
            return mobileResp ?: webResp ?: webCall(raw, bearer)
        }

        coroutineScope {
            val scheduleHomeworkJob = launch {
        // 2. Расписание уроков на неделю (для СПО — /api/profeducation/family/mobile/v1/schedule/short, иначе EventCalendar API)
        try {
            if (RegionRegistry.currentRegion.isCollege && dynamicStudentId > 0L) {
                val startD = java.time.LocalDate.parse(mondayStr)
                val dateList = (0 until 14).map { startD.plusDays(it.toLong()).toString() }
                val datesCsv = dateList.joinToString(",")
                var schResp = MeshNetworkClient.familyMobileApi.getScheduleShort(
                    token = currentRawAndBearer().second,
                    profileId = dynamicProfileId,
                    subsystem = RegionRegistry.currentRegion.mesSubsystem,
                    studentId = dynamicStudentId,
                    dates = datesCsv,
                    skipUnauthNotify = "1"
                )
                if (!schResp.isSuccessful && !RegionRegistry.collegeUseDirectFamilyMobile) {
                    val directTry = runCatching {
                        MeshNetworkClient.familyMobileApi.getScheduleShort(
                            token = currentRawAndBearer().second,
                            profileId = dynamicProfileId,
                            subsystem = RegionRegistry.currentRegion.mesSubsystem,
                            studentId = dynamicStudentId,
                            dates = datesCsv,
                            skipUnauthNotify = "1",
                            forceSubsystem = "familymp",
                            skipProfeducationRewrite = "1"
                        )
                    }.getOrNull()
                    if (directTry != null && directTry.isSuccessful && directTry.body()?.isJsonObject == true) {
                        schResp = directTry
                    }
                }
                val eventMap = if (schResp.isSuccessful && schResp.body()?.isJsonObject == true) {
                    parseScheduleShortIntoMap(schResp.body(), todayStr, tomorrowStr, extraHwList)
                } else {
                    mutableMapOf()
                }

                // Всегда запрашиваем EventCalendar для колледжа: если schedule/short дал 401 — как основной источник, иначе для кабинетов и ДЗ
                if (activeGuid.isNotBlank()) {
                    try {
                        val evResp = MeshNetworkClient.eventCalendarApi.getEvents(
                            token = currentRawAndBearer().second,
                            profileId = dynamicProfileId,
                            personIds = activeGuid,
                            beginDate = mondayStr,
                            endDate = twoWeeksSundayStr
                        )
                        if (evResp.isSuccessful && evResp.body()?.response != null) {
                            val hadShortLessons = eventMap.isNotEmpty()
                            evResp.body()!!.response.orEmpty().sortedBy { it.startAt }.forEach { ev ->
                                val evStart = ev.startAt ?: ""
                                val evDate = if (evStart.length >= 10) evStart.substring(0, 10) else todayStr
                                val evStartTime = if (evStart.length >= 16) evStart.substring(11, 16) else ""
                                val evFinish = ev.finishAt ?: ""
                                val evEndTime = if (evFinish.length >= 16) evFinish.substring(11, 16) else ""
                                val evRoom = ev.roomNumber?.takeIf { it.isNotBlank() }?.let { "Каб. $it" }
                                    ?: ev.roomName?.takeIf { it.isNotBlank() && !it.equals("Колледж", ignoreCase = true) }
                                    ?: ""
                                val evHwDesc = ev.homework?.descriptions?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.joinToString("; ")?.ifBlank { null }
                                val eventMatCount = (ev.homework?.materials?.let { (it.countHomework ?: 0) + (it.countLearn ?: 0) + (it.countExecute ?: 0) } ?: 0) +
                                    (ev.materials?.let { (it.countHomework ?: 0) + (it.countLearn ?: 0) + (it.countExecute ?: 0) } ?: 0)
                                if (!evHwDesc.isNullOrBlank()) {
                                    val formattedDate = formatApiDateToReadable(evDate, todayStr, tomorrowStr)
                                    val executeMatCount = (ev.homework?.materials?.countExecute ?: 0) +
                                        (ev.materials?.countExecute ?: 0)
                                    extraHwList.add(
                                        HomeworkItem(
                                            id = "ev_hw_${ev.id ?: 0}_${evDate}_${evHwDesc.hashCode()}",
                                            lessonId = ev.id,
                                            subject = ev.subjectName ?: "Предмет",
                                            subjectId = ev.subjectId ?: 0L,
                                            description = evHwDesc,
                                            date = evDate,
                                            dueDate = formattedDate,
                                            isDone = (ev.homework?.executeCount ?: 0) >= (ev.homework?.totalCount ?: 1),
                                            hasDigitalTest = executeMatCount > 0,
                                            rawDueDate = evDate,
                                            rawTargetDate = evDate,
                                            targetDate = formattedDate,
                                            assignedDate = evDate,
                                            materialsCount = eventMatCount,
                                            type = when {
                                                ev.source.equals("EC", ignoreCase = true) -> "EC"
                                                ev.source.equals("AE", ignoreCase = true) -> "AE"
                                                else -> "OO"
                                            }
                                        )
                                    )
                                }
                                if (hadShortLessons) {
                                    val dayList = eventMap[evDate]
                                    if (dayList != null) {
                                        val exactMatches = dayList.indices.filter { idx ->
                                            val item = dayList[idx]
                                            (ev.id != null && item.id == ev.id.toString()) ||
                                                (evStartTime.isNotBlank() && item.startTime == evStartTime && item.subject.equals(ev.subjectName, ignoreCase = true))
                                        }
                                        val targetIndices = exactMatches.ifEmpty {
                                            dayList.indices.filter { idx ->
                                                dayList[idx].subject.equals(ev.subjectName, ignoreCase = true)
                                            }
                                        }
                                        targetIndices.forEach { matchIdx ->
                                            val cur = dayList[matchIdx]
                                            val cleanedCurRoom = if (cur.room.equals("Колледж", ignoreCase = true)) "" else cur.room
                                            dayList[matchIdx] = cur.copy(
                                                room = if (cleanedCurRoom.isBlank()) evRoom else cleanedCurRoom,
                                                homework = if (cur.homework.isNullOrBlank() && !evHwDesc.isNullOrBlank()) evHwDesc else cur.homework,
                                                materialsCount = maxOf(cur.materialsCount, eventMatCount)
                                            )
                                        }
                                    }
                                } else {
                                    val dayList = eventMap.getOrPut(evDate) { mutableListOf() }
                                    val firstMark = ev.marks?.firstOrNull()
                                    val rawMarkStr = firstMark?.value?.trim()
                                    val isPt = firstMark?.isPoint == true || rawMarkStr?.endsWith(".") == true || rawMarkStr == "."
                                    dayList.add(
                                        LessonScheduleItem(
                                            id = ev.id?.toString() ?: "ev_${dayList.size + 1}_$evDate",
                                            subject = ev.subjectName ?: "Урок",
                                            subjectId = ev.subjectId ?: 0L,
                                            date = evDate,
                                            lessonNumber = dayList.size + 1,
                                            startTime = evStartTime,
                                            endTime = evEndTime,
                                            room = evRoom,
                                            teacherName = formatTeacherFio(ev.teacher ?: ev.author),
                                            isOngoing = false,
                                            isCanceled = ev.cancelled == true,
                                            isReplaced = ev.replaced == true || ev.isReplacedField == true || !ev.replacementGroupsIds.isNullOrEmpty(),
                                            attendanceStatus = if (ev.isMissedLesson == true) AttendanceType.ABSENT_UNEXCUSED else AttendanceType.PRESENT,
                                            mark = rawMarkStr?.removeSuffix(".")?.removeSuffix("*")?.trim()?.toIntOrNull(),
                                            rawMark = rawMarkStr,
                                            isPoint = isPt,
                                            pointDate = firstMark?.pointDate,
                                            markId = firstMark?.id,
                                            markWeight = firstMark?.weight ?: 1.0,
                                            markComment = firstMark?.comment,
                                            marks = mapEventMarks(ev, evDate),
                                            homework = evHwDesc,
                                            topic = ev.lessonTheme ?: ev.title,
                                            lessonFormName = ev.lessonForm?.name,
                                            materialsCount = eventMatCount,
                                            source = ev.source,
                                            lessonType = ev.lessonType
                                        )
                                    )
                                }
                            }
                        } else {
                            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                                "HOMEWORK",
                                "College eventcalendar HTTP ${evResp.code()}"
                            )
                        }
                    } catch (e: Exception) {
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "HOMEWORK",
                            "College eventcalendar err: ${e.javaClass.simpleName}"
                        )
                    }
                }

                // Финальный fallback для колледжа: /api/family/web/v1/schedule по дням (работает даже при 401 mobile и пустом activeGuid)
                if (eventMap.isEmpty()) {
                    val (curRaw, curBearer) = currentRawAndBearer()
                    val webMap = fetchWebScheduleAsEventMap(
                        dates = dateList,
                        rawToken = curRaw,
                        bearerToken = curBearer,
                        profileId = dynamicProfileId,
                        studentId = dynamicStudentId
                    )
                    if (webMap.isNotEmpty()) {
                        eventMap.putAll(webMap)
                    }
                }

                if (eventMap.isNotEmpty()) {
                    mergeScheduleWeekAndCache(eventMap, todayStr, tomorrowStr)
                }
            } else if (activeGuid.isNotBlank()) {
                val evResp = MeshNetworkClient.eventCalendarApi.getEvents(
                    token = currentRawAndBearer().second,
                    profileId = dynamicProfileId,
                    personIds = activeGuid,
                    beginDate = mondayStr,
                    endDate = twoWeeksSundayStr
                )
                if (evResp.isSuccessful && evResp.body()?.response != null) {
                    val eventsList = evResp.body()!!.response.orEmpty()
                    val eventMap = mutableMapOf<String, MutableList<LessonScheduleItem>>()

                    eventsList.sortedBy { it.startAt }.forEach { ev ->
                        val startIso = ev.startAt ?: ""
                        val dateKey = if (startIso.length >= 10) startIso.substring(0, 10) else todayStr
                        val startTime = if (startIso.length >= 16) startIso.substring(11, 16) else ""
                        val finishIso = ev.finishAt ?: ""
                        val endTime = if (finishIso.length >= 16) finishIso.substring(11, 16) else ""

                        val roomFormatted = when {
                            !ev.roomNumber.isNullOrBlank() -> "Каб. ${ev.roomNumber}"
                            !ev.roomName.isNullOrBlank() -> "Каб. ${ev.roomName}"
                            ev.lessonType.equals("ELECTRONIC", ignoreCase = true) -> ""
                            else -> "Кабинет"
                        }

                        val teacherObj = ev.teacher ?: ev.author
                        val teacherFormatted = formatTeacherFio(teacherObj).ifBlank { "Учитель" }

                        val hwDesc = ev.homework?.descriptions?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.joinToString("; ")?.ifBlank { null }
                        val mappedMarks = mapEventMarks(ev, dateKey)
                        val firstMark = ev.marks?.firstOrNull()
                        val rawMarkStr = firstMark?.value?.trim()
                        val isPt = firstMark?.isPoint == true || rawMarkStr?.endsWith(".") == true || rawMarkStr == "."
                        val markVal = rawMarkStr?.removeSuffix(".")?.removeSuffix("*")?.trim()?.toIntOrNull()
                        val markW = firstMark?.weight ?: 1.0

                        val currentDayLessons = eventMap.getOrPut(dateKey) { mutableListOf() }
                        val lessonNum = currentDayLessons.size + 1

                        val eventMatCount = (ev.homework?.materials?.let { (it.countHomework ?: 0) + (it.countLearn ?: 0) + (it.countExecute ?: 0) } ?: 0) +
                            (ev.materials?.let { (it.countHomework ?: 0) + (it.countLearn ?: 0) + (it.countExecute ?: 0) } ?: 0)

                        val lessonItem = LessonScheduleItem(
                            id = ev.id?.toString() ?: "ev_${lessonNum}_$dateKey",
                            subject = ev.subjectName ?: "Урок",
                            subjectId = ev.subjectId ?: 0L,
                            date = dateKey,
                            lessonNumber = lessonNum,
                            startTime = startTime,
                            endTime = endTime,
                            room = roomFormatted,
                            teacherName = if (teacherFormatted.isNotBlank()) teacherFormatted else "Учитель",
                            isOngoing = false,
                            isCanceled = ev.cancelled == true,
                            isReplaced = ev.replaced == true || ev.isReplacedField == true || !ev.replacementGroupsIds.isNullOrEmpty(),
                            attendanceStatus = if (ev.isMissedLesson == true) AttendanceType.ABSENT_UNEXCUSED else AttendanceType.PRESENT,
                            mark = markVal,
                            rawMark = rawMarkStr,
                            isPoint = isPt,
                            pointDate = firstMark?.pointDate,
                            markId = firstMark?.id,
                            markWeight = markW,
                            markComment = firstMark?.comment,
                            marks = mappedMarks,
                            homework = hwDesc,
                            topic = ev.lessonTheme ?: ev.title,
                            isControlWork = ev.courseLessonType == "THEMATIC_TEST" ||
                                ev.courseLessonType == "MODULE_TEST" ||
                                ev.lessonForm?.name?.contains("контрольн", ignoreCase = true) == true,
                            lessonFormName = ev.lessonForm?.name,
                            materialsCount = eventMatCount,
                            source = ev.source,
                            lessonType = ev.lessonType
                        )
                        currentDayLessons.add(lessonItem)

                        if (!hwDesc.isNullOrBlank()) {
                            val formattedDate = formatApiDateToReadable(dateKey, todayStr, tomorrowStr)
                            val executeMatCount = (ev.homework?.materials?.countExecute ?: 0) +
                                (ev.materials?.countExecute ?: 0)
                            extraHwList.add(
                                HomeworkItem(
                                    id = "ev_hw_${ev.id ?: 0}_${dateKey}_${lessonNum}_${hwDesc.hashCode()}",
                                    lessonId = ev.id,
                                    subject = ev.subjectName ?: "Предмет",
                                    description = hwDesc,
                                    date = dateKey,
                                    dueDate = formattedDate,
                                    isDone = (ev.homework.executeCount ?: 0) >= (ev.homework.totalCount ?: 1),
                                    hasDigitalTest = executeMatCount > 0,
                                    rawDueDate = dateKey,
                                    rawTargetDate = dateKey,
                                    targetDate = formattedDate,
                                    assignedDate = dateKey,
                                    materialsCount = eventMatCount,
                                    type = when {
                                        ev.source.equals("EC", ignoreCase = true) -> "EC"
                                        ev.source.equals("AE", ignoreCase = true) -> "AE"
                                        else -> "OO"
                                    }
                                )
                            )
                        }
                    }

                    if (eventMap.isNotEmpty()) {
                        val (rawToken, bearerToken) = currentRawAndBearer()
                        val enriched = enrichSchoolScheduleFromWeb(
                            eventMap = eventMap,
                            studentId = dynamicStudentId,
                            profileId = dynamicProfileId,
                            rawToken = rawToken,
                            bearerToken = bearerToken
                        )
                        mergeScheduleWeekAndCache(enriched, todayStr, tomorrowStr)
                    }
                }
            }
        } catch (_: Exception) {}

        // 3. Домашние задания (Mobile API + Web fallback + EventCalendar)
        try {
            val primaryHwList = if (dynamicStudentId > 0) {
                val webHwDeferred = if (!RegionRegistry.currentRegion.isGosuslugiProvider && !RegionRegistry.currentRegion.isCollege) {
                    async {
                        runCatching {
                            val (rawTok, bearerTok) = currentRawAndBearer()
                            MeshNetworkClient.familyWebApi.getHomeworks(
                                token = rawTok,
                                profileId = dynamicProfileId,
                                studentId = dynamicStudentId,
                                from = twoWeeksAgoStr,
                                to = twoWeeksAheadStr,
                                bearerToken = bearerTok
                            )
                        }.getOrNull()
                    }
                } else null
                val hwResp = runCatching {
                    fetchMobileOrWeb(
                        mobileCall = { bearer ->
                            MeshNetworkClient.familyMobileApi.getHomeworksShort(
                                bearer,
                                dynamicProfileId,
                                RegionRegistry.currentRegion.mesSubsystem,
                                "diary-mobile",
                                dynamicStudentId,
                                twoWeeksAgoStr,
                                twoWeeksAheadStr
                            )
                        },
                        webCall = { raw, bearer ->
                            MeshNetworkClient.familyWebApi.getHomeworksShort(
                                token = raw,
                                profileId = dynamicProfileId,
                                studentId = dynamicStudentId,
                                from = twoWeeksAgoStr,
                                to = twoWeeksAheadStr,
                                bearerToken = bearer
                            )
                        }
                    )
                }.onFailure { err ->
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "HOMEWORK",
                        "homeworks/short error (${err.javaClass.simpleName}: ${err.message?.take(120)}) college=${RegionRegistry.currentRegion.isCollege} sid=$dynamicStudentId pid=$dynamicProfileId"
                    )
                }.getOrNull()

                if (hwResp != null && !hwResp.isSuccessful) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "HOMEWORK",
                        "homeworks/short HTTP ${hwResp.code()} college=${RegionRegistry.currentRegion.isCollege} sid=$dynamicStudentId pid=$dynamicProfileId"
                    )
                }
                val webHwByEntryStudentId = mutableMapOf<Long, WebHomeworkItemDTO>()
                val webHwResp = runCatching { webHwDeferred?.await() }.getOrNull()
                if (webHwResp != null && webHwResp.isSuccessful) {
                    webHwResp.body()?.payload.orEmpty().forEach { wHw ->
                        val entryId = wHw.homeworkEntryId?.takeIf { it > 0L }
                        val esId = wHw.homeworkEntryStudentId?.takeIf { it > 0L }
                        if (entryId != null) {
                            if (esId != null) {
                                entryStudentToHomeworkEntryCache[esId] = entryId
                                webHwByEntryStudentId[esId] = wHw
                            }
                            (wHw.materials.orEmpty() + wHw.additionalMaterials.orEmpty()).forEach { mat ->
                                mat.uuid?.trim()?.takeIf { it.isNotBlank() }?.let { uuid ->
                                    materialToHomeworkEntryCache[uuid.lowercase()] = entryId
                                }
                            }
                        }
                    }
                }
                if (hwResp != null && hwResp.isSuccessful && hwResp.body() != null) {
                    val payload = hwResp.body()!!.payload.orEmpty()
                    payload.mapIndexed { idx, item ->
                        val dateAssigned = item.dateAssignedOn ?: ""
                        val dueDate = (item.date ?: "").substringBefore("T").trim()
                        val lessonDateTime = item.lessonDateTime ?: ""
                        val rawTargetDate = if (lessonDateTime.length >= 10) {
                            lessonDateTime.take(10)
                        } else {
                            dueDate
                        }
                        val formattedDueDate = formatApiDateToReadable(dueDate, todayStr, tomorrowStr)
                        val formattedTargetDate = formatApiDateToReadable(rawTargetDate, todayStr, tomorrowStr)
                        val (parsedHasDigitalTest, parsedMaterialRefs, parsedMatUuidsCount) =
                            parseHomeworkMaterialsAmount(item.materialsAmount, item.homeworkEntryStudentId)
                        val webHwMatch = item.homeworkEntryStudentId?.let { webHwByEntryStudentId[it] }
                        val resolvedHwEntryId = webHwMatch?.homeworkEntryId?.takeIf { it > 0L }
                            ?: item.homeworkEntryStudentId?.let { entryStudentToHomeworkEntryCache[it] }
                            ?: parsedMaterialRefs.firstNotNullOfOrNull { materialToHomeworkEntryCache[it.uuid.lowercase()] }
                        val effectiveMaterialRefs = if (parsedMaterialRefs.isNotEmpty()) {
                            parsedMaterialRefs
                        } else {
                            (webHwMatch?.materials.orEmpty() + webHwMatch?.additionalMaterials.orEmpty())
                                .mapNotNull { mat ->
                                    val uuid = mat.uuid?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                                    HomeworkMaterialRef(
                                        uuid = uuid,
                                        selectedMode = mat.selectedMode?.takeIf { it.isNotBlank() } ?: "execute",
                                        homeworkEntryStudentId = item.homeworkEntryStudentId
                                    )
                                }.distinctBy { "${it.uuid}_${it.selectedMode}" }
                        }
                        HomeworkItem(
                            id = item.homeworkEntryStudentId?.toString()
                                ?: "hw_${item.lessonId ?: 0}_${item.subjectId ?: 0}_${dueDate}_${idx}",
                            homeworkEntryStudentId = item.homeworkEntryStudentId,
                            homeworkEntryId = resolvedHwEntryId,
                            lessonId = item.lessonId ?: webHwMatch?.lessonId,
                            subject = item.subjectName ?: "Предмет",
                            subjectId = item.subjectId ?: 0L,
                            description = deduplicateHomeworkText(item.description) ?: "Задание",
                            date = dateAssigned,
                            dueDate = formattedDueDate,
                            isDone = item.isDone == true,
                            hasDigitalTest = parsedHasDigitalTest ||
                                item.description?.contains("ЦДЗ", ignoreCase = true) == true ||
                                item.description?.contains("uchebnik.mos.ru", ignoreCase = true) == true,
                            createdAt = dateAssigned,
                            attachments = item.attachments.orEmpty().map { a ->
                                val baseSchoolUrl = RegionRegistry.currentRegion.apiSchoolUrl.trimEnd('/')
                                val downloadUrl = when {
                                    !a.url.isNullOrBlank() -> RegionRegistry.rewriteUrl(a.url)
                                    !a.link.isNullOrBlank() -> RegionRegistry.rewriteUrl(a.link)
                                    a.fileId != null && item.homeworkEntryStudentId != null ->
                                        "$baseSchoolUrl/api/family/mobile/v1/homeworks/${item.homeworkEntryStudentId}/attachment/${a.fileId}"
                                    a.id != null && item.homeworkEntryStudentId != null ->
                                        "$baseSchoolUrl/api/family/mobile/v1/homeworks/${item.homeworkEntryStudentId}/attachment/${a.id}"
                                    else -> ""
                                }
                                HomeworkAttachmentItem(
                                    id = a.id,
                                    fileId = a.fileId ?: a.id,
                                    name = a.name ?: a.fileName ?: "Файл",
                                    url = downloadUrl
                                )
                            },
                            materialRefs = effectiveMaterialRefs,
                            rawDueDate = dueDate,
                            rawTargetDate = rawTargetDate,
                            targetDate = formattedTargetDate,
                            assignedDate = dateAssigned,
                            materialsCount = maxOf(parsedMatUuidsCount, effectiveMaterialRefs.size) + (item.attachments?.size ?: 0),
                            type = item.type
                        )
                    }
                } else emptyList()
            } else {
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "HOMEWORK",
                    "skip homeworks/short: sid=$dynamicStudentId pid=$dynamicProfileId extra=${extraHwList.size}"
                )
                emptyList()
            }

            val combinedHw = mergeHomeworkLists(primaryHwList, extraHwList)
                .sortedWith(
                    compareBy<HomeworkItem> { it.isDone }
                        .thenBy { if (it.rawTargetDate.isNotBlank()) it.rawTargetDate else if (it.rawDueDate.isNotBlank()) it.rawDueDate else "9999-99-99" }
                        .thenBy { if (it.rawDueDate.isNotBlank()) it.rawDueDate else "9999-99-99" }
                        .thenBy { it.subject }
                )
            if (combinedHw.isNotEmpty()) {
                _homeworkList.value = combinedHw
                sessionManager.cachedHomeworkList = combinedHw
            }
        } catch (e: Exception) {
            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                "HOMEWORK",
                "step3 exception: ${e.javaClass.simpleName}: ${e.message?.take(120)}"
            )
        }
            }

            val periodsJob = launch {
        // 3.1. Каникулы и учебные периоды (Mobile API + Core API параллельно)
        try {
            if (dynamicStudentId > 0) {
                val acCal = java.util.Calendar.getInstance()
                val curYear = acCal.get(java.util.Calendar.YEAR)
                val curMonth = acCal.get(java.util.Calendar.MONTH) // 0-based (8 = September)
                val academicStartYear = if (curMonth >= java.util.Calendar.AUGUST) curYear else curYear - 1
                val activeRegion = RegionRegistry.currentRegion
                val periodsDeferred = async {
                    runCatching {
                        fetchMobileOrWeb(
                            mobileCall = { bearer ->
                                MeshNetworkClient.familyMobileApi.getPeriodsSchedules(
                                    token = bearer,
                                    profileId = dynamicProfileId,
                                    subsystem = activeRegion.mesSubsystem,
                                    studentId = dynamicStudentId,
                                    from = "$academicStartYear-09-01",
                                    to = "${academicStartYear + 1}-05-31"
                                )
                            },
                            webCall = { raw, bearer ->
                                MeshNetworkClient.familyWebApi.getPeriodsSchedules(
                                    token = raw,
                                    profileId = dynamicProfileId,
                                    studentId = dynamicStudentId,
                                    from = "$academicStartYear-09-01",
                                    to = "${academicStartYear + 1}-05-31",
                                    bearerToken = bearer
                                )
                            }
                        )
                    }.getOrNull()
                }
                val corePeriodsDeferred = async {
                    runCatching {
                        MeshExtendedNetworkClient.ejCoreExtendedApi.getCorePeriodsSchedules(
                            ejPrefix = activeRegion.ejApiPrefix,
                            token = currentRawAndBearer().second,
                            profileId = dynamicProfileId,
                            subsystem = activeRegion.mesSubsystem,
                            studentProfileId = dynamicStudentId
                        )
                    }.getOrNull()
                }

                val periodsResp = periodsDeferred.await()
                if (periodsResp != null && periodsResp.isSuccessful && periodsResp.body() != null) {
                    val periods = sanitizePeriodSchedule(periodsResp.body()!!)
                    _periodsSchedules.value = periods
                    sessionManager.cachedPeriodsSchedules = periods
                    val vacs = calculateVacationPeriods(periods)
                    _vacationPeriods.value = vacs
                    _upcomingVacation.value = vacs.find { v -> v.isCurrent || v.isUpcoming }
                }

                val corePeriodsResp = corePeriodsDeferred.await()
                if (corePeriodsResp != null && corePeriodsResp.isSuccessful) {
                    val extractedCorePeriods = corePeriodsResp.body()
                        ?.firstOrNull()
                        ?.periods
                        .orEmpty()
                        .filter { it.isVacation != true && !it.name.isNullOrBlank() }
                    if (extractedCorePeriods.isNotEmpty()) {
                        _corePeriods.value = extractedCorePeriods
                        sessionManager.cachedCorePeriods = extractedCorePeriods
                    }
                }
            }
        } catch (_: Exception) {}
            }

            val portfolioExamsJob = launch {
        // 3.2. Портфолио, олимпиады, награды и диагностики (Portfolio Gateway API)
        try {
            fetchPortfolioInternal(bearerToken, dynamicProfileId, _studentProfile.value.contingentGuid)
        } catch (_: Exception) {}

        // 3.3. Экзамены ГИА / Пробные и Подготовка ЕГЭ/ОГЭ
        try {
            fetchExamsInternal(bearerToken, dynamicProfileId, _studentProfile.value.contingentGuid)
        } catch (_: Exception) {}
            }

            val marksJob = launch {
        // 4. Оценки и сводки по предметам (Mobile API)
        try {
            if (dynamicStudentId > 0) {
                // Fetch detailed marks to get accurate created_at with seconds
                val cacheControlHeader = if (forceRefresh) "no-cache" else null
                val rawMarksMap = mutableMapOf<String, MarkByDateItemDTO>()
                val marksFrom = ru.mesh.expressive.util.DateUtils.getAcademicYearStart()
                val marksTo = "${ru.mesh.expressive.util.DateUtils.getAcademicStartYear() + 1}-08-31"
                val rawMarksDeferred = async {
                    runCatching {
                        fetchMobileOrWeb(
                            mobileCall = { bearer ->
                                MeshNetworkClient.familyMobileApi.getMarks(
                                    bearer, dynamicProfileId, RegionRegistry.currentRegion.mesSubsystem, "diary-mobile", dynamicStudentId,
                                    marksFrom, marksTo, cacheControlHeader
                                )
                            },
                            webCall = { raw, bearer ->
                                MeshNetworkClient.familyWebApi.getMarks(
                                    token = raw,
                                    profileId = dynamicProfileId,
                                    studentId = dynamicStudentId,
                                    from = marksFrom,
                                    to = marksTo,
                                    cacheControl = cacheControlHeader,
                                    bearerToken = bearer
                                )
                            }
                        )
                    }.getOrNull()
                }
                val marksRespDeferred = async {
                    fetchMobileOrWeb(
                        mobileCall = { bearer ->
                            MeshNetworkClient.familyMobileApi.getSubjectMarksShort(
                                bearer, dynamicProfileId, RegionRegistry.currentRegion.mesSubsystem, "diary-mobile", dynamicStudentId, cacheControlHeader
                            )
                        },
                        webCall = { raw, bearer ->
                            MeshNetworkClient.familyWebApi.getSubjectMarksShort(
                                token = raw,
                                profileId = dynamicProfileId,
                                studentId = dynamicStudentId,
                                cacheControl = cacheControlHeader,
                                bearerToken = bearer
                            )
                        }
                    )
                }

                val rawMarksResp = rawMarksDeferred.await()
                if (rawMarksResp != null && rawMarksResp.isSuccessful && rawMarksResp.body()?.payload != null) {
                    rawMarksResp.body()!!.payload.orEmpty().forEach { rm ->
                        rm.id?.let { rawMarksMap[it.toString()] = rm }
                    }
                }
                val marksResp = marksRespDeferred.await()
                if (marksResp.isSuccessful && marksResp.body()?.payload != null) {
                    val subjectsList = marksResp.body()!!.payload.orEmpty()

                    // Для предметов, где /subject_marks/short вернул не все оценки (например, в колледжах или при >5 оценок),
                    // дозагружаем полный список оценок и периодов через /subject_marks/for_subject
                    val subjectIdsToFetch = subjectsList.mapNotNull { subj ->
                        val sId = subj.subjectId ?: 0L
                        if (sId <= 0L) return@mapNotNull null
                        val sName = subj.subjectName ?: ""
                        val rawCount = rawMarksMap.values.count { rm ->
                            rm.subjectId == sId || (sName.isNotBlank() && rm.subjectName.equals(sName, ignoreCase = true))
                        }
                        val shortCount = subj.marks?.size ?: 0
                        val declaredCount = subj.count ?: 0
                        val needsFull = declaredCount > maxOf(rawCount, shortCount) ||
                            (RegionRegistry.currentRegion.isCollege && (shortCount >= 5 || subj.periods.isNullOrEmpty())) ||
                            (subj.periods.isNullOrEmpty() && declaredCount > 0) ||
                            (rawCount == 0 && (subj.periods?.size ?: 0) <= 1)
                        if (needsFull) sId else null
                    }.distinct()

                    val forSubjectMap = mutableMapOf<Long, SubjectMarksForSubjectResponseDTO>()
                    subjectIdsToFetch.chunked(5).forEach { batch ->
                        val batchResults = batch.map { sId ->
                            async {
                                runCatching {
                                    val resp = fetchMobileOrWeb(
                                        mobileCall = { bearer ->
                                            MeshNetworkClient.familyMobileApi.getSubjectMarksForSubject(
                                                bearer, dynamicProfileId, RegionRegistry.currentRegion.mesSubsystem, "diary-mobile", dynamicStudentId, sId, cacheControlHeader
                                            )
                                        },
                                        webCall = { raw, bearer ->
                                            MeshNetworkClient.familyWebApi.getSubjectMarksForSubject(
                                                token = raw,
                                                profileId = dynamicProfileId,
                                                studentId = dynamicStudentId,
                                                subjectId = sId,
                                                cacheControl = cacheControlHeader,
                                                bearerToken = bearer
                                            )
                                        }
                                    )
                                    if (resp.isSuccessful) resp.body()?.let { sId to it } else null
                                }.getOrNull()
                            }
                        }.awaitAll().filterNotNull()
                        batchResults.forEach { (sId, body) -> forSubjectMap[sId] = body }
                    }

                    fun mapWithDateMark(m: MarkWithDateDTO, subjectName: String, subjectId: Long): MarkItem {
                        val mid = m.id?.toString() ?: ""
                        val detailed = rawMarksMap[mid]
                        val rawStr = m.value?.trim() ?: detailed?.value?.trim() ?: ""
                        val isPt = m.isPoint == true || detailed?.isPoint == true || !m.pointDate.isNullOrBlank() || !detailed?.pointDate.isNullOrBlank() || rawStr.endsWith(".") || rawStr == "."
                        val cleanStr = rawStr.removeSuffix(".").removeSuffix("*").trim()
                        val cleanVal = cleanStr.toIntOrNull() ?: 0
                        val ptDate = detailed?.pointDate ?: m.pointDate
                        val isPtCorrected = rawStr.contains("*") || rawStr.endsWith("*")
                        return MarkItem(
                            id = mid,
                            subject = subjectName,
                            subjectId = detailed?.subjectId ?: subjectId,
                            value = cleanVal,
                            rawValue = rawStr,
                            isPoint = isPt,
                            pointDate = ptDate,
                            weight = detailed?.weight ?: m.weight ?: 1.0,
                            date = detailed?.date ?: m.date ?: "",
                            topic = detailed?.controlFormName ?: m.controlFormName ?: detailed?.comment ?: m.comment ?: "",
                            isExam = detailed?.isExam ?: (m.isExam == true),
                            controlFormName = detailed?.controlFormName ?: m.controlFormName,
                            comment = detailed?.comment ?: m.comment,
                            createdAt = detailed?.createdAt,
                            isPointCorrected = isPtCorrected,
                            hasCorrection = isPtCorrected
                        )
                    }

                    val summaries = subjectsList.map { subj ->
                        val sName = subj.subjectName ?: ""
                        val sId = subj.subjectId ?: 0L
                        val forSubj = forSubjectMap[sId]
                        val avg = (forSubj?.average ?: forSubj?.averageByAll ?: subj.average)
                            ?.replace(",", ".")?.toDoubleOrNull()
                            ?: subj.average?.replace(",", ".")?.toDoubleOrNull()
                            ?: 0.0

                        // 1. Сначала берём полные детальные оценки из /marks для данного предмета (если есть)
                        val marksForSubjFromAll = rawMarksMap.values.filter { rm ->
                            (sId > 0 && rm.subjectId == sId) ||
                            (sName.isNotBlank() && rm.subjectName.equals(sName, ignoreCase = true))
                        }

                        val mappedFromRaw = marksForSubjFromAll.map { rm ->
                            val mid = rm.id?.toString() ?: ""
                            val rawStr = rm.value?.trim() ?: ""
                            val isPt = rm.isPoint == true || !rm.pointDate.isNullOrBlank() || rawStr.endsWith(".") || rawStr == "."
                            val cleanStr = rawStr.removeSuffix(".").removeSuffix("*").trim()
                            val cleanVal = cleanStr.toIntOrNull() ?: 0
                            val isPtCorrected = rawStr.contains("*") || rawStr.endsWith("*")
                            MarkItem(
                                id = mid,
                                subject = sName.ifBlank { rm.subjectName ?: "" },
                                subjectId = if (sId > 0) sId else (rm.subjectId ?: 0L),
                                value = cleanVal,
                                rawValue = rawStr,
                                isPoint = isPt,
                                pointDate = rm.pointDate,
                                weight = rm.weight ?: 1.0,
                                date = rm.date ?: "",
                                topic = rm.controlFormName ?: rm.comment ?: "",
                                isExam = rm.isExam == true,
                                controlFormName = rm.controlFormName,
                                comment = rm.comment,
                                createdAt = rm.createdAt,
                                isPointCorrected = isPtCorrected,
                                hasCorrection = isPtCorrected
                            )
                        }
                        val sourcePeriods = forSubj?.periods?.takeIf { it.isNotEmpty() } ?: subj.periods.orEmpty()
                        val mappedFromForSubj = sourcePeriods.flatMap { it.marks.orEmpty() }.map { m ->
                            mapWithDateMark(m, sName, sId)
                        }
                        val mappedFromShort = subj.marks.orEmpty().map { m ->
                            mapWithDateMark(m, sName, sId)
                        }
                        val mergedMarks = LinkedHashMap<String, MarkItem>()
                        val unnamedMarks = mutableListOf<MarkItem>()
                        (mappedFromRaw + mappedFromForSubj + mappedFromShort).forEach { item ->
                            if (item.id.isBlank()) {
                                unnamedMarks.add(item)
                            } else if (!mergedMarks.containsKey(item.id)) {
                                mergedMarks[item.id] = item
                            }
                        }
                        val marksList = (mergedMarks.values + unnamedMarks)
                            .sortedWith(
                                compareByDescending<MarkItem> { it.createdAt ?: it.date }
                                    .thenByDescending { it.id.toLongOrNull() ?: 0L }
                            )

                        val fixedVal = subj.fixedValue?.trim()?.ifBlank { null }
                        val periodStartYear = ru.mesh.expressive.util.DateUtils.getAcademicStartYear()
                        val rawPeriodsInfo = sourcePeriods.map { p ->
                            val pAvg = p.value?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
                            val pFixed = p.fixedValue?.trim()?.ifBlank { null }
                            val pMarks = p.marks.orEmpty().map { pm -> mapWithDateMark(pm, sName, sId) }
                            val pStart = ru.mesh.expressive.util.DateUtils.normalizePeriodDate(p.startIso ?: p.start, periodStartYear)
                            val pEnd = ru.mesh.expressive.util.DateUtils.normalizePeriodDate(p.endIso ?: p.end, periodStartYear)
                            val pMarkIds = pMarks.mapNotNull { it.id.takeIf(String::isNotBlank) }.toHashSet()
                            val extraPeriodMarks = if (pStart.isNotBlank() && pEnd.isNotBlank()) {
                                mappedFromRaw.filter { m ->
                                    val mDate = m.date.substringBefore("T").trim()
                                    mDate.isNotBlank() && mDate in pStart..pEnd && (m.id.isBlank() || m.id !in pMarkIds)
                                }
                            } else emptyList()
                            val mergedPeriodMarks = (extraPeriodMarks + pMarks).sortedWith(
                                compareByDescending<MarkItem> { it.createdAt ?: it.date }
                                    .thenByDescending { it.id.toLongOrNull() ?: 0L }
                            )
                            SubjectPeriodInfo(
                                title = p.title.orEmpty(),
                                average = pAvg,
                                fixedValue = pFixed,
                                startDate = pStart,
                                endDate = pEnd,
                                count = maxOf(p.count ?: 0, mergedPeriodMarks.size),
                                marks = mergedPeriodMarks
                            )
                        }
                        val periodsInfo = if (rawPeriodsInfo.isNotEmpty()) {
                            rawPeriodsInfo
                        } else if (!subj.period.isNullOrBlank()) {
                            val titleTrimmed = subj.period.trim()
                            val coreMatch = _corePeriods.value.firstOrNull {
                                it.isVacation != true &&
                                    (it.name.equals(titleTrimmed, ignoreCase = true) ||
                                        it.name?.contains(titleTrimmed, ignoreCase = true) == true ||
                                        titleTrimmed.contains(it.name.orEmpty(), ignoreCase = true))
                            }
                            val pStart = ru.mesh.expressive.util.DateUtils.normalizePeriodDate(
                                subj.start?.takeIf { it.isNotBlank() } ?: coreMatch?.beginDate,
                                periodStartYear
                            )
                            val pEnd = ru.mesh.expressive.util.DateUtils.normalizePeriodDate(
                                subj.end?.takeIf { it.isNotBlank() } ?: coreMatch?.endDate,
                                periodStartYear
                            )
                            val periodScopedMarks = if (pStart.isNotBlank() && pEnd.isNotBlank()) {
                                marksList.filter { m ->
                                    val mDate = m.date.substringBefore("T").trim()
                                    mDate.isNotBlank() && mDate in pStart..pEnd
                                }
                            } else {
                                mappedFromShort
                            }
                            listOf(
                                SubjectPeriodInfo(
                                    title = titleTrimmed,
                                    average = avg,
                                    fixedValue = fixedVal,
                                    startDate = pStart,
                                    endDate = pEnd,
                                    count = subj.count ?: periodScopedMarks.size,
                                    marks = periodScopedMarks
                                )
                            )
                        } else {
                            emptyList()
                        }

                        SubjectSummary(
                            subject = sName.ifBlank { "Предмет" },
                            subjectId = sId,
                            averageMark = avg,
                            finalMark = fixedVal,
                            marks = marksList,
                            periods = periodsInfo,
                            targetMark = 4.60
                        )
                    }
                    if (summaries.isNotEmpty()) {
                        val oldSummaries = _subjectSummaries.value
                        _subjectSummaries.value = summaries
                        sessionManager.cachedSubjectSummaries = summaries
                        ru.mesh.expressive.MeshApplication.appContext?.let { ctx ->
                            ru.mesh.expressive.util.MarksNotificationManager.processDiffAndNotify(
                                ctx, sessionManager, oldSummaries, summaries
                            )
                        }
                        syncMarksIntoSchedule(summaries, todayStr, tomorrowStr)
                    }
                } else if (rawMarksMap.isNotEmpty()) {
                    val rawMarks = rawMarksMap.values.toList()
                    val grouped = rawMarks.groupBy { it.subjectName ?: "Предмет" }
                    val summaries = grouped.map { (subjName, markItems) ->
                        val marksList = markItems.map { m ->
                            val rawStr = m.value?.trim() ?: ""
                            val isPt = m.isPoint == true || rawStr.endsWith(".") || rawStr == "."
                            val cleanStr = rawStr.removeSuffix(".").removeSuffix("*").trim()
                            val cleanVal = cleanStr.toIntOrNull() ?: 0
                            val isPtCorrected = rawStr.contains("*") || rawStr.endsWith("*")
                            MarkItem(
                                id = m.id?.toString() ?: "",
                                subject = subjName,
                                subjectId = m.subjectId ?: 0L,
                                value = cleanVal,
                                rawValue = rawStr,
                                isPoint = isPt,
                                pointDate = m.pointDate,
                                weight = m.weight ?: 1.0,
                                date = m.date ?: "",
                                topic = m.controlFormName ?: m.comment ?: "",
                                isExam = m.isExam == true,
                                controlFormName = m.controlFormName,
                                comment = m.comment,
                                createdAt = m.createdAt,
                                isPointCorrected = isPtCorrected,
                                hasCorrection = isPtCorrected
                            )
                        }
                        val validMarks = marksList.filter { (!it.isPoint || it.isPointExpired) && it.effectiveValue in 2..5 }
                        val totalWeight = validMarks.sumOf { it.weight }
                        val weightedSum = validMarks.sumOf { it.effectiveValue * it.weight }
                        val avg = if (totalWeight > 0.0) weightedSum / totalWeight else 0.0
                        SubjectSummary(
                            subject = subjName,
                            subjectId = markItems.firstOrNull()?.subjectId ?: 0L,
                            averageMark = avg,
                            marks = marksList,
                            targetMark = 4.60
                        )
                    }
                    if (summaries.isNotEmpty()) {
                        val oldSummaries = _subjectSummaries.value
                        _subjectSummaries.value = summaries
                        sessionManager.cachedSubjectSummaries = summaries
                        ru.mesh.expressive.MeshApplication.appContext?.let { ctx ->
                            ru.mesh.expressive.util.MarksNotificationManager.processDiffAndNotify(
                                ctx, sessionManager, oldSummaries, summaries
                            )
                        }
                        syncMarksIntoSchedule(summaries, todayStr, tomorrowStr)
                    }
                }
            }
        } catch (_: Exception) {}
            }

            val socialJob = launch {
        if (!RegionRegistry.currentRegion.isCollege) {
            try {
                // 5. Геймификация и Звезды
                var isGamificationProfileMissing = false
                if (activeGuid.isNotBlank()) {
                    val gamifResp = MeshNetworkClient.gamificationApi.getGamificationProfile(
                        bearerToken, dynamicProfileId, "familymp", "diary-mobile", activeGuid
                    )
                    if (gamifResp.isSuccessful && gamifResp.body() != null) {
                        val g = gamifResp.body()!!
                        realCoinsCount = g.coinsCount
                        val updated = g.copy(
                            infiniteStarsOverride = sessionManager.infiniteStarsOverride,
                            coinsCount = g.coinsCount,
                            dailyGiftAvailable = false
                        )
                        _gamificationProfile.value = updated
                        sessionManager.cachedGamificationProfile = updated
                    } else if (gamifResp.code() == 400) {
                        val errStr = try { gamifResp.errorBody()?.string().orEmpty() } catch (_: Exception) { "" }
                        if (errStr.contains("D001", ignoreCase = true)) {
                            isGamificationProfileMissing = true
                        }
                    }
                }

                // 5.1 Реальный рейтинг щедрости (POST /persons/rating) и одноклассники
                if (!isGamificationProfileMissing && activeClassUid.isNotBlank()) {
                _isClassmatesLoading.value = true
                try {
                    val cal = java.util.Calendar.getInstance()
                    cal.set(java.util.Calendar.DAY_OF_MONTH, 1)
                    val startOfMonthStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(cal.time)
                    cal.set(java.util.Calendar.DAY_OF_MONTH, cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH))
                    val endOfMonthStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(cal.time)

                    val ratingResp = runCatching {
                        MeshNetworkClient.gamificationApi.getPersonsRating(
                            bearerToken, dynamicProfileId, "familymp", "diary-mobile",
                            PersonsRatingRequestBody(
                                filters = ClassUidFilter(
                                    classUid = activeClassUid,
                                    startedAt = startOfMonthStr,
                                    endedAt = endOfMonthStr
                                )
                            )
                        )
                    }.getOrNull()

                    // 5.2 Поиск одноклассников (POST /persons/search)
                    val searchResp = runCatching {
                        MeshNetworkClient.gamificationApi.getPersonsSearch(
                            bearerToken, dynamicProfileId, "familymp", "diary-mobile",
                            PersonsSearchFilterBody(filters = ClassUidFilter(classUid = activeClassUid))
                        )
                    }.getOrNull()

                    val searchItems = if (searchResp != null && searchResp.isSuccessful) {
                        searchResp.body().orEmpty()
                    } else {
                        emptyList()
                    }
                    val birthdayMap = searchItems.associate { it.gamificationId to it.isBirthdayToday }
                    val myGamifId = _gamificationProfile.value.gamificationId.orEmpty()
                    val myProfileId = _studentProfile.value.profileId.takeIf { it > 0L } ?: dynamicProfileId
                    val myFirstName = _studentProfile.value.firstName
                    val myLastName = _studentProfile.value.lastName

                    if (ratingResp != null && ratingResp.isSuccessful && ratingResp.body() != null && ratingResp.body()!!.content.isNotEmpty()) {
                        val items = ratingResp.body()!!.content

                        val leadersList = items.map { item ->
                            val isMe = isCurrentUserRatingItem(item, myGamifId, myProfileId, myFirstName, myLastName)
                            StarLeaderItem(
                                rank = item.rating,
                                name = if (isMe) "${item.firstName} ${item.lastName} (Вы)" else "${item.firstName} ${item.lastName}.",
                                className = _studentProfile.value.className,
                                spentStars = item.spentPoints,
                                gamificationId = item.gamificationId,
                                isCurrentUser = isMe
                            )
                        }
                        _starLeaders.value = leadersList
                        sessionManager.cachedStarLeaders = leadersList

                        // Геймификация не отдаёт GUID, но он уже есть в рейтинге
                        // (academicClassRanks) и в предыдущем списке — не теряем его.
                        val prevByPid = _classmates.value
                            .filter { it.profileId != 0L }
                            .associateBy { it.profileId }
                        val prevByGamif = _classmates.value
                            .filter { it.gamificationId.isNotBlank() }
                            .associateBy { it.gamificationId }
                        val rankByPid = _academicClassRanks.value
                            .filter { it.profileId != 0L }
                            .associateBy { it.profileId }
                        val rankByGamif = _academicClassRanks.value
                            .filter { it.gamificationId.isNotBlank() }
                            .associateBy { it.gamificationId }
                        val classmatesList = items.map { item ->
                            val isMe = isCurrentUserRatingItem(item, myGamifId, myProfileId, myFirstName, myLastName)
                            val guid = prevByPid[item.profileId]?.contingentGuid
                                ?: prevByGamif[item.gamificationId]?.contingentGuid
                                ?: rankByPid[item.profileId]?.personId
                                ?: rankByGamif[item.gamificationId]?.personId
                                ?: ""
                            ClassmateItem(
                                profileId = item.profileId,
                                gamificationId = item.gamificationId,
                                contingentGuid = guid,
                                firstName = item.firstName,
                                lastName = item.lastName,
                                rank = item.rating,
                                spentStars = item.spentPoints,
                                isBirthdayToday = birthdayMap[item.gamificationId] == true,
                                isCurrentUser = isMe
                            )
                        }
                        _classmates.value = classmatesList
                        sessionManager.cachedClassmates = classmatesList
                    } else if (searchItems.isNotEmpty()) {
                        val fallbackClassmates = searchItems.mapIndexed { idx, s ->
                            val pseudo = PersonRatingItem(
                                profileId = s.id,
                                gamificationId = s.gamificationId,
                                firstName = s.firstName,
                                lastName = s.lastName,
                                rating = idx + 1,
                                spentPoints = 0
                            )
                            val isMe = isCurrentUserRatingItem(pseudo, myGamifId, myProfileId, myFirstName, myLastName)
                            ClassmateItem(
                                profileId = s.id,
                                gamificationId = s.gamificationId,
                                firstName = s.firstName,
                                lastName = s.lastName,
                                rank = idx + 1,
                                spentStars = 0,
                                isBirthdayToday = s.isBirthdayToday,
                                isCurrentUser = isMe
                            )
                        }
                        _classmates.value = fallbackClassmates
                        sessionManager.cachedClassmates = fallbackClassmates
                    }

                    val birthdayNames = _classmates.value
                        .filter { it.isBirthdayToday && !it.isCurrentUser }
                        .map { "${it.firstName} ${it.lastName}".trim() }
                        .filter { it.isNotBlank() }
                    if (birthdayNames.isNotEmpty()) {
                        ru.mesh.expressive.MeshApplication.appContext?.let { ctx ->
                            ru.mesh.expressive.util.MarksNotificationManager.notifyClassmateBirthdaysIfNeeded(
                                ctx, sessionManager, birthdayNames
                            )
                        }
                    }
                } finally {
                    _isClassmatesLoading.value = false
                }
            } else {
                _isClassmatesLoading.value = false
            }

            val actualGamifId = (_gamificationProfile.value.id ?: dynamicProfileId).toString()
            if (!isGamificationProfileMissing && dynamicProfileId > 0L && actualGamifId != "0") {
                fetchGamificationWorksList(bearerToken, dynamicProfileId, actualGamifId)

                val rewardsResp = MeshNetworkClient.gamificationApi.searchRewards(
                    bearerToken, dynamicProfileId, "familymp", "diary-mobile", ru.mesh.expressive.data.remote.RewardsSearchRequestBody()
                )
                if (rewardsResp.isSuccessful && rewardsResp.body() != null && rewardsResp.body()!!.items.isNotEmpty()) {
                    _rewards.value = rewardsResp.body()!!.items
                    sessionManager.cachedRewards = rewardsResp.body()!!.items
                }

                val feedResp = MeshNetworkClient.gamificationApi.getProfileRewards(
                    token = bearerToken,
                    profileId = dynamicProfileId,
                    subsystem = "familymp",
                    clientType = "diary-mobile",
                    profileIdPath = actualGamifId,
                    request = ProfileRewardsRequestBody()
                )
                if (feedResp.isSuccessful && feedResp.body() != null) {
                    val feedItems = feedResp.body()!!.items
                    if (feedItems.isNotEmpty()) {
                        _profileRewards.value = feedItems
                        sessionManager.cachedProfileRewards = feedItems
                    }
                }
            }
            } catch (_: Exception) {}
        } else {
            _isClassmatesLoading.value = false
        }

        try {
            // 6. Москвёнок (Питание)
            val mealsGuid = activeGuid.ifBlank { sessionManager.cachedProfile?.contingentGuid.orEmpty() }
            if (mealsGuid.isNotBlank()) {
                val clientIdsArrayJson = "[{\"personId\":\"$mealsGuid\"}]"
                val clientIdObjectJson = "{\"personId\":\"$mealsGuid\"}"
                val mealsResp = MeshNetworkClient.mealsApi.getBalance(
                    bearerToken, "familymp", "diary-mobile", clientIdsArrayJson
                )
                if (mealsResp.isSuccessful && !mealsResp.body().isNullOrEmpty()) {
                    val b = mealsResp.body()!!.first()
                    if (b.balance != null) {
                        val rawBalance = b.balance
                        val balanceRub = rawBalance.toDouble() / 100.0
                        val updated = _mealsBalance.value.copy(
                            clientBalanceRub = balanceRub,
                            dailyLimitRub = b.expenseConstraints?.expenseDayLimit,
                            cardId = b.contractId?.toString() ?: _mealsBalance.value.cardId
                        )
                        _mealsBalance.value = updated
                        sessionManager.cachedMealsBalance = updated
                    }
                } else if (!mealsResp.isSuccessful) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "MEALS",
                        "getBalance failed: HTTP ${mealsResp.code()}"
                    )
                }

                val ordersResp = MeshNetworkClient.mealsApi.getOrders(
                    bearerToken, "familymp", "diary-mobile", clientIdObjectJson, "2026-01-01", todayStr, limit = 30
                )
                val txList = if (ordersResp.isSuccessful && ordersResp.body() != null) {
                    ordersResp.body()!!.orders.mapNotNull { order ->
                        val (title, receiptItems) = buildMealTransactionDetails(order)
                        val priceRub = (order.price ?: order.totalPrice ?: 0).toDouble() / 100.0
                        val isPreferentialOrder = order.orderType == 0 || priceRub <= 0.0
                        val rawDate = order.deliveredAt ?: order.createdAt ?: ""
                        val dateFormatted = if (rawDate.length >= 10) rawDate.substring(5, 10).replace("-", ".") else rawDate
                        MealTransaction(
                            id = order.orderId?.toString() ?: "",
                            title = title,
                            amountRub = if (isPreferentialOrder) 0.0 else priceRub.coerceAtLeast(0.0),
                            timestamp = dateFormatted,
                            isDebit = true,
                            isPreferential = isPreferentialOrder,
                            items = receiptItems
                        )
                    }
                } else {
                    _mealsBalance.value.transactions
                }

                val toPreorderStr = java.time.LocalDate.now().plusDays(14).toString()
                val preordersResp = runCatching {
                    MeshNetworkClient.mealsApi.getOrders(
                        token = bearerToken,
                        clientId = clientIdObjectJson,
                        from = todayStr,
                        to = toPreorderStr,
                        limit = 50,
                        orderType = listOf(3),
                        status = listOf(0, 1, 2, 3)
                    )
                }.getOrNull()
                val preordersList = if (preordersResp != null && preordersResp.isSuccessful && preordersResp.body() != null) {
                    preordersResp.body()!!.orders
                        .filter { (it.status ?: 0) != 4 }
                        .map { order ->
                            val complexNames = order.items.mapNotNull { it.complex?.name?.takeIf { n -> n.isNotBlank() } }
                            val dishNames = order.items.flatMap { sub ->
                                val fromComplex = sub.complex?.complexItems.orEmpty().mapNotNull { ci ->
                                    ci.name?.takeIf { it.isNotBlank() }?.let { n ->
                                        val amt = ci.amount ?: 1
                                        if (amt > 1) "$n x$amt" else n
                                    }
                                }
                                val directDish = listOfNotNull(sub.dish?.name?.takeIf { it.isNotBlank() })
                                fromComplex + directDish
                            }
                            val title = complexNames.joinToString(", ").ifBlank {
                                dishNames.firstOrNull() ?: "Заказанный обед"
                            }
                            val rawDate = (order.onDate ?: order.deliveredAt ?: order.createdAt ?: "").take(10)
                            val priceRub = (order.price ?: order.totalPrice ?: 0).toDouble() / 100.0
                            MealPreorderItem(
                                id = order.orderId?.toString() ?: "",
                                date = rawDate,
                                title = title,
                                dishes = dishNames.distinct(),
                                priceRub = priceRub.coerceAtLeast(0.0),
                                status = order.status ?: 0
                            )
                        }
                        .sortedBy { it.date }
                } else {
                    _mealsBalance.value.preorders.orEmpty()
                }

                val updated = _mealsBalance.value.copy(
                    transactions = txList,
                    preorders = preordersList,
                    hotMealSubscribed = _mealsBalance.value.hotMealSubscribed || preordersList.isNotEmpty()
                )
                _mealsBalance.value = updated
                sessionManager.cachedMealsBalance = updated

                // Меню столовой на сегодня (комплексы + буфет)
                refreshMealsMenu()
            }
        } catch (_: Exception) {}

        try {
            // 7. Рейтинг успеваемости (GET /api/ej/rating/v1/rank/class — Москва и региональные ФГИС)
            val effectiveGuid = if (activeGuid.isNotBlank()) activeGuid else sessionManager.cachedProfile?.contingentGuid.orEmpty()
            val effectiveClassUnitId = if (_studentProfile.value.classUnitId > 0) _studentProfile.value.classUnitId else sessionManager.classUnitId
            if (!RegionRegistry.currentRegion.isGosuslugiProvider && !RegionRegistry.currentRegion.isCollege && effectiveGuid.isNotBlank() && effectiveClassUnitId > 0) {
                val ratingResp = MeshNetworkClient.ratingApi.getClassRank(
                    token = bearerToken,
                    subsystem = RegionRegistry.currentRegion.mesSubsystem,
                    clientType = "diary-mobile",
                    personId = effectiveGuid,
                    classUnitId = effectiveClassUnitId,
                    date = todayStr
                )
                if (ratingResp.isSuccessful && ratingResp.body() != null) {
                    val rankList = ratingResp.body()!!
                    val myItem = rankList.find { it.personId.equals(effectiveGuid, ignoreCase = true) }
                    val classRank = myItem?.rank?.rankPlace ?: 0
                    val avgMark = myItem?.rank?.averageMarkFive ?: 0.0
                    val rankDelta = if (myItem?.rank?.rankStatus.equals("UP", ignoreCase = true)) 1 else if (myItem?.rank?.rankStatus.equals("DOWN", ignoreCase = true)) -1 else 0

                    val classmatesMap = _classmates.value.associateBy { it.profileId }
                    val classmatesGamifMap = _classmates.value.associateBy { it.gamificationId }

                    val academicItems = coroutineScope {
                        rankList.map { item ->
                            async(Dispatchers.IO) {
                                val isMe = item.personId.equals(effectiveGuid, ignoreCase = true)
                                val place = item.rank?.rankPlace ?: 0
                                val guid = item.personId.orEmpty()

                                var name = if (isMe) "${_studentProfile.value.lastName} ${_studentProfile.value.firstName} (Вы)" else ""
                                var gamifId = if (isMe) _gamificationProfile.value.gamificationId.orEmpty() else ""
                                var pid = if (isMe) dynamicProfileId else 0L

                                if (!isMe && guid.isNotBlank()) {
                                    val resolved = resolveClassmateIdentity(
                                        bearerToken = bearerToken,
                                        dynamicProfileId = dynamicProfileId,
                                        guid = guid,
                                        classmatesByPid = classmatesMap,
                                        classmatesByGamif = classmatesGamifMap
                                    )
                                    name = resolved.displayName
                                    gamifId = resolved.gamificationId
                                    pid = resolved.profileId
                                }

                                AcademicClassRankItem(
                                    rankPlace = place,
                                    averageMark = item.rank?.averageMarkFive ?: 0.0,
                                    rankStatus = item.rank?.rankStatus ?: "stable",
                                    rankPlace30 = item.rank?.rankPlace30 ?: 0,
                                    averageMark30 = item.rank?.averageMarkFive30 ?: 0.0,
                                    rankStatus30 = item.rank?.rankStatus30 ?: "stable",
                                    isCurrentUser = isMe,
                                    personId = guid,
                                    imageId = item.imageId,
                                    displayName = name,
                                    gamificationId = gamifId,
                                    profileId = pid
                                )
                            }
                        }.awaitAll()
                    }.mapIndexed { idx, it ->
                        if (it.displayName.isBlank()) {
                            it.copy(displayName = "Ученик ${idx + 1}")
                        } else it
                    }

                    val reconciledAcademicItems = sortServerRankItems(academicItems, effectiveGuid)

                    _academicClassRanks.value = reconciledAcademicItems
                    sessionManager.cachedAcademicClassRanks = reconciledAcademicItems
                    android.util.Log.d("MeshRating", "Successfully loaded and resolved ${reconciledAcademicItems.size} academic ranks!")

                    val myItemInReconciled = reconciledAcademicItems.find { it.isCurrentUser }
                    val finalClassRank = myItemInReconciled?.rankPlace?.takeIf { it > 0 } ?: classRank
                    val finalAvgMark = myItemInReconciled?.averageMark?.takeIf { it > 0.0 } ?: avgMark
                    val finalRankDelta = if (myItemInReconciled?.rankStatus.equals("up", ignoreCase = true)) 1 else if (myItemInReconciled?.rankStatus.equals("down", ignoreCase = true)) -1 else rankDelta

                    val rInfo = RatingInfo(
                        classRank = finalClassRank,
                        totalInClass = reconciledAcademicItems.size,
                        score = (finalAvgMark * 20).toInt(),
                        rankChange = finalRankDelta
                    )
                    _ratingInfo.value = rInfo
                    sessionManager.cachedRatingInfo = rInfo

                    if (finalAvgMark > 0.0) {
                        _studentProfile.update { it.copy(gpa = finalAvgMark) }
                        sessionManager.cachedProfile = _studentProfile.value
                    }

                    // Также обновляем рейтинг и средний балл в списке одноклассников
                    if (reconciledAcademicItems.isNotEmpty()) {
                        if (_classmates.value.isEmpty()) {
                            val fallbackFromRanks = reconciledAcademicItems.mapIndexed { idx, item ->
                                val isMe = item.isCurrentUser || item.personId.equals(effectiveGuid, ignoreCase = true)
                                val firstName: String
                                val lastName: String
                                if (isMe) {
                                    firstName = _studentProfile.value.firstName
                                    lastName = _studentProfile.value.lastName
                                } else {
                                    val cleanName = item.displayName.removeSuffix(" (Вы)").trim()
                                    val parts = cleanName.split(" ", limit = 2)
                                    firstName = parts.getOrNull(0).orEmpty()
                                    lastName = parts.getOrNull(1).orEmpty()
                                }
                                val safeProfileId = if (item.profileId != 0L) {
                                    item.profileId
                                } else {
                                    (item.personId.ifBlank { "rank_$idx" }.hashCode().toLong() and 0x7FFFFFFFL).coerceAtLeast(1L) + idx
                                }
                                ClassmateItem(
                                    profileId = safeProfileId,
                                    gamificationId = item.gamificationId,
                                    contingentGuid = item.personId,
                                    firstName = firstName,
                                    lastName = lastName,
                                    rank = item.rankPlace,
                                    spentStars = 0,
                                    averageMark = item.averageMark,
                                    isBirthdayToday = false,
                                    isCurrentUser = isMe
                                )
                            }
                            _classmates.value = fallbackFromRanks
                            sessionManager.cachedClassmates = fallbackFromRanks
                        } else {
                            val rankByPid = reconciledAcademicItems
                                .filter { it.profileId != 0L }
                                .associateBy { it.profileId }
                            val rankByGamif = reconciledAcademicItems
                                .filter { it.gamificationId.isNotBlank() }
                                .associateBy { it.gamificationId }
                            // Запасной матч по ФИО: рейтинг получил ФИО для каждого GUID,
                            // а список «Класс» пришёл из геймификации без GUID.
                            val rankByName = reconciledAcademicItems
                                .filter { !it.isCurrentUser && it.displayName.isNotBlank() }
                                .associateBy { it.displayName.removeSuffix(" (Вы)").trim().lowercase() }
                            val myRank = reconciledAcademicItems.firstOrNull { it.isCurrentUser }
                            val updated = _classmates.value.map { mate ->
                                val foundRank = rankByPid[mate.profileId]
                                    ?: rankByGamif[mate.gamificationId]
                                    ?: (if (mate.isCurrentUser) {
                                        myRank
                                    } else {
                                        rankByName["${mate.firstName} ${mate.lastName}".trim().lowercase()]
                                    })
                                if (foundRank != null) {
                                    mate.copy(
                                        rank = foundRank.rankPlace,
                                        averageMark = foundRank.averageMark,
                                        contingentGuid = mate.contingentGuid.ifBlank { foundRank.personId },
                                        profileId = mate.profileId.takeIf { it != 0L } ?: foundRank.profileId,
                                        gamificationId = mate.gamificationId.ifBlank { foundRank.gamificationId }
                                    )
                                } else mate
                            }
                            _classmates.value = updated
                            sessionManager.cachedClassmates = updated
                        }
                    }
                }
            }
        } catch (_: Exception) {}
            }

            val attendanceJob = launch {
        scheduleHomeworkJob.join()
        // 8. Посещаемость (Mobile API: GET /api/family/mobile/v1/attendance)
        try {
            if (dynamicStudentId > 0) {
                val attFrom = ru.mesh.expressive.util.DateUtils.getAcademicYearStart()
                val attTo = ru.mesh.expressive.util.DateUtils.getAcademicYearEnd()
                val attResp = fetchMobileOrWeb(
                    mobileCall = { bearer ->
                        MeshNetworkClient.familyMobileApi.getAttendance(
                            token = bearer,
                            profileId = dynamicProfileId,
                            subsystem = RegionRegistry.currentRegion.mesSubsystem,
                            clientType = "diary-mobile",
                            studentId = dynamicStudentId,
                            from = attFrom,
                            to = attTo
                        )
                    },
                    webCall = { raw, bearer ->
                        MeshNetworkClient.familyWebApi.getAttendance(
                            token = raw,
                            profileId = dynamicProfileId,
                            studentId = dynamicStudentId,
                            from = attFrom,
                            to = attTo,
                            bearerToken = bearer
                        )
                    }
                )
                if (attResp.isSuccessful && attResp.body() != null) {
                    val attDto = attResp.body()!!
                    rawAttendanceDto = attDto
                    updateMergedAttendance(attDto = rawAttendanceDto)
                }
            }
        } catch (_: Exception) {}

        // 9. ЕМИАС (Медицинские рекомендации и справки: GET /api/ej/core/family/v1/emias_medical_recommendations)
        try {
            val emiasPersonId = if (activeGuid.isNotEmpty()) activeGuid else dynamicProfileId.toString()
            val emiasResp = MeshNetworkClient.emiasApi.getEmiasMedicalRecommendations(
                token = bearerToken,
                subsystem = "familymp",
                clientType = "diary-mobile",
                profileId = dynamicProfileId,
                personIds = emiasPersonId,
                classUnitId = if (_studentProfile.value.classUnitId > 0) _studentProfile.value.classUnitId else null,
                studentProfileId = if (dynamicProfileId > 0) dynamicProfileId else null,
                startDate = "2025-09-01",
                endDate = todayStr,
                page = 1,
                perPage = 100
            )
            if (emiasResp.isSuccessful && emiasResp.body() != null) {
                val recommendations = emiasResp.body()!!
                val sickDates = recommendations.filter { it.type == "SICK" }.mapNotNull { it.date.takeIf { d -> d.isNotBlank() } }.sorted()
                val exemptDates = recommendations.filter { it.type == "EXEMPT" }.mapNotNull { it.date.takeIf { d -> d.isNotBlank() } }.sorted()

                // Group illness dates with <= 3 day gap (handling weekends)
                val sickIntervals = mutableListOf<Pair<String, String>>()
                if (sickDates.isNotEmpty()) {
                    var start = sickDates[0]
                    var prev = sickDates[0]
                    for (i in 1 until sickDates.size) {
                        val curr = sickDates[i]
                        val diffDays = try {
                            val d1 = sdf.parse(prev)
                            val d2 = sdf.parse(curr)
                            if (d1 != null && d2 != null) (d2.time - d1.time) / (1000 * 60 * 60 * 24) else 10L
                        } catch (_: Exception) { 10L }

                        if (diffDays <= 3) {
                            prev = curr
                        } else {
                            sickIntervals.add(start to prev)
                            start = curr
                            prev = curr
                        }
                    }
                    sickIntervals.add(start to prev)
                }

                val records = sickIntervals.mapIndexed { idx, (startD, endD) ->
                    val linkedExempt = exemptDates.filter { ed -> ed >= startD }
                    val exemptEnd = linkedExempt.maxOrNull()
                    val isRecentOrActive = try {
                        val endParsed = sdf.parse(endD)
                        val nowParsed = sdf.parse(todayStr)
                        if (endParsed != null && nowParsed != null) endParsed.time >= nowParsed.time else false
                    } catch (_: Exception) { false }

                    val peExemptionText = if (exemptEnd != null) "до $exemptEnd" else "Не требуется"

                    EmiasRecord(
                        id = "emias_${startD}_$idx",
                        certificateNumber = "Справка 095/у (ЕМИАС)",
                        clinicName = "Детская городская поликлиника ДЗМ",
                        startDate = startD,
                        endDate = endD,
                        diagnosis = "Освобождение по болезни (ОРВИ)",
                        physicalCultureExemptionUntil = peExemptionText,
                        status = if (isRecentOrActive) "Действительна" else "Закрыта"
                    )
                }

                if (records.isNotEmpty()) {
                    val currentYearRecords = records.filter { it.startDate >= ru.mesh.expressive.util.DateUtils.getAcademicYearStart() }
                    updateMergedAttendance(emias = currentYearRecords)
                }
            }
        } catch (_: Exception) {}

        // 10. Проходы и турникеты (GET /api/pass/entrances/v1/visit_durations)
        // Note: Server enforces max 7 days per request
        try {
            if (activeGuid.isNotBlank()) {
                val allVisits = mutableListOf<SchoolVisitRecord>()
                val visitCal = java.util.Calendar.getInstance()

                for (chunk in 0 until 4) {
                    val toCal = visitCal.clone() as java.util.Calendar
                    toCal.add(java.util.Calendar.DAY_OF_YEAR, -chunk * 7)
                    val fromCal = toCal.clone() as java.util.Calendar
                    fromCal.add(java.util.Calendar.DAY_OF_YEAR, -6)

                    val chunkToStr = sdf.format(toCal.time)
                    val chunkFromStr = sdf.format(fromCal.time)

                    try {
                        val visitResp = MeshNetworkClient.entrancesApi.getVisitDurations(
                            token = bearerToken,
                            subsystem = "familymp",
                            clientType = "diary-mobile",
                            profileId = dynamicProfileId,
                            personId = activeGuid,
                            from = chunkFromStr,
                            to = chunkToStr
                        )
                        if (visitResp.isSuccessful && visitResp.body()?.payload != null) {
                            val payload = visitResp.body()!!.payload
                            payload.forEach { dateVisit ->
                                val dateStr = dateVisit.date
                                dateVisit.visits.forEach { v ->
                                    val inTime = v.timeIn?.takeIf { it != "-" } ?: "--:--"
                                    val isToday = (dateStr == todayStr)
                                    val isCurInSchool = isToday && (v.isIncomplete == true || v.timeOut == "-")
                                    val outTime = if (isCurInSchool) "В школе" else (v.timeOut?.takeIf { it != "-" } ?: "—")
                                    val dur = if (v.duration == "-") "" else (v.duration ?: "")

                                    val prettyDate = when (dateStr) {
                                        todayStr -> "Сегодня"
                                        yesterdayStr -> "Вчера"
                                        else -> try {
                                            val d = sdf.parse(dateStr)
                                            if (d != null) {
                                                SimpleDateFormat("d MMMM", Locale("ru")).format(d)
                                            } else dateStr
                                        } catch (_: Exception) { dateStr }
                                    }

                                    allVisits.add(
                                        SchoolVisitRecord(
                                            date = prettyDate,
                                            timeIn = inTime,
                                            timeOut = outTime,
                                            duration = dur,
                                            isCurrentlyInSchool = isCurInSchool,
                                            rawDate = dateStr
                                        )
                                    )
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                if (allVisits.isNotEmpty()) {
                    updateMergedAttendance(visits = allVisits)
                }
            }
        } catch (_: Exception) {}
            }

            val avatarJob = launch {
        // 11. Аватарка профиля (GET /api/avatarmanagement/v1/{userUuid})
        try {
            if (activeGuid.isNotBlank()) {
                val avatarResp = MeshNetworkClient.avatarApi.getAvatars(
                    token = bearerToken,
                    authToken = cleanToken,
                    subsystem = "familymp",
                    clientType = "diary-mobile",
                    userUuid = activeGuid
                )
                if (avatarResp.isSuccessful && avatarResp.body() != null) {
                    val avatars = avatarResp.body()!!
                    val defaultAvatar = avatars.find { it.isDefault } ?: avatars.firstOrNull()
                    if (defaultAvatar != null) {
                        _studentProfile.update {
                            it.copy(
                                avatarUrl = defaultAvatar.url,
                                avatarId = defaultAvatar.id
                            )
                        }
                        sessionManager.cachedProfile = _studentProfile.value
                    }
                }
            }
        } catch (_: Exception) {}
            }

            joinAll(scheduleHomeworkJob, marksJob, periodsJob)
            syncMarksIntoSchedule(_subjectSummaries.value, todayStr, tomorrowStr)
            onCriticalDataReady?.invoke()
        }
    }

    private fun mapLessonDtoList(dtoList: List<LessonScheduleItemResponseDTO>): List<LessonScheduleItem> {
        return dtoList.mapIndexed { index, dto ->
            val teacherFormatted = if (dto.teacher != null) {
                val f = dto.teacher.firstName?.firstOrNull()?.let { "$it." } ?: ""
                val m = dto.teacher.middleName?.firstOrNull()?.let { "$it." } ?: ""
                "${dto.teacher.lastName ?: ""} $f$m".trim()
            } else ""

            val roomFormatted = when {
                !dto.roomNumber.isNullOrBlank() -> "Каб. ${dto.roomNumber}"
                !dto.roomName.isNullOrBlank() -> "Каб. ${dto.roomName}"
                else -> "Кабинет"
            }

            val hwText = combineLessonHomeworkTexts(dto.lessonHomeworks?.map { it.homework })
            val mappedMarks = dto.marks.orEmpty().map { m ->
                val rawStr = m.value?.trim().orEmpty()
                val isPt = m.isPoint == true || rawStr.endsWith(".") || rawStr == "."
                val cleanVal = rawStr.removeSuffix(".").removeSuffix("*").trim().toIntOrNull() ?: 0
                val isCorrected = rawStr.contains("*") || rawStr.endsWith("*")
                MarkItem(
                    id = m.id?.toString() ?: "",
                    subject = dto.subjectName ?: "Урок",
                    subjectId = dto.subjectId ?: 0L,
                    value = cleanVal,
                    rawValue = rawStr,
                    isPoint = isPt,
                    pointDate = m.pointDate,
                    weight = m.weight ?: 1.0,
                    date = dto.date ?: "",
                    topic = m.controlFormName ?: m.comment ?: "",
                    isExam = m.isExam == true,
                    controlFormName = m.controlFormName,
                    comment = m.comment,
                    createdAt = m.createdAt,
                    isPointCorrected = isCorrected,
                    hasCorrection = isCorrected
                )
            }
            val firstMark = dto.marks?.firstOrNull()
            val markVal = firstMark?.value?.toIntOrNull()
            val markW = firstMark?.weight ?: 1.0

            LessonScheduleItem(
                id = dto.id?.toString() ?: "lesson_$index",
                subject = dto.subjectName ?: "Урок",
                lessonNumber = index + 1,
                startTime = dto.beginTime ?: "",
                endTime = dto.endTime ?: "",
                room = roomFormatted,
                teacherName = if (teacherFormatted.isNotBlank()) teacherFormatted else "Учитель",
                isOngoing = false,
                isCanceled = false,
                attendanceStatus = if (dto.isMissedLesson == true) AttendanceType.ABSENT_UNEXCUSED else AttendanceType.PRESENT,
                mark = markVal,
                markWeight = markW,
                marks = mappedMarks,
                homework = hwText
            )
        }
    }

    private fun formatApiDateToReadable(apiDate: String, todayStr: String = "", tomorrowStr: String = ""): String {
        if (apiDate.isBlank()) return ""
        if (todayStr.isNotBlank() && apiDate.startsWith(todayStr)) return "Сегодня"
        if (tomorrowStr.isNotBlank() && apiDate.startsWith(tomorrowStr)) return "Завтра"
        return try {
            val cleanDate = if (apiDate.length >= 10) apiDate.substring(0, 10) else apiDate
            val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(cleanDate)
            if (parsed != null) {
                SimpleDateFormat("d MMMM", Locale("ru")).format(parsed)
            } else {
                apiDate
            }
        } catch (_: Exception) {
            apiDate
        }
    }

    private fun loadDemoData() {
        _studentProfile.value = DemoMockDataProvider.studentProfile
        _scheduleToday.value = DemoMockDataProvider.scheduleToday
        _scheduleTomorrow.value = emptyList()
        _homeworkList.value = DemoMockDataProvider.homeworkList
        _subjectSummaries.value = DemoMockDataProvider.subjectSummaries
        _gamificationProfile.value = DemoMockDataProvider.gamificationProfile
        _starLeaders.value = DemoMockDataProvider.starLeaders
        _classmates.value = DemoMockDataProvider.classmates
        _rewards.value = DemoMockDataProvider.rewards
        _works.value = DemoMockDataProvider.works
        _mealsBalance.value = DemoMockDataProvider.mealsBalance
        _ratingInfo.value = DemoMockDataProvider.ratingInfo
        _attendance.value = DemoMockDataProvider.attendance
        _softSkillsState.value = SoftSkillsDataMapper.buildDemoState()
    }

    fun toggleHomework(id: String) {
        val currentList = _homeworkList.value
        var targetHw: HomeworkItem? = null
        val updated = currentList.map {
            if (it.id == id) {
                val newState = !it.isDone
                val copy = it.copy(isDone = newState)
                targetHw = copy
                copy
            } else it
        }
        _homeworkList.value = updated
        sessionManager.cachedHomeworkList = updated

        if (RegionRegistry.currentRegion.isGosuslugiProvider) {
            val epguSid = sessionManager.epguStudentId
            val hwItem = targetHw
            if (hwItem != null && !epguSid.isNullOrBlank()) {
                val parsedDate = runCatching {
                    java.time.LocalDate.parse(hwItem.dueDate.ifBlank { hwItem.date }.take(10))
                }.getOrNull() ?: java.time.LocalDate.now()
                val intervalId = ru.mesh.expressive.data.remote.GosuslugiIntervalHelper.intervalIdForDate(parsedDate)
                val nowIso = java.time.OffsetDateTime.now().toString()
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching {
                        executeGosuslugiWithRefresh {
                            gosuslugiApi.completeHomework(
                                ru.mesh.expressive.data.remote.EpguHomeworkCompleteRequest(
                                    studentId = epguSid,
                                    homeworks = listOf(
                                        ru.mesh.expressive.data.remote.EpguHomeworkCompleteItem(
                                            homeworkId = hwItem.homeworkEntryStudentId?.toString() ?: id,
                                            intervalId = intervalId,
                                            completed = hwItem.isDone,
                                            completeDatetime = if (hwItem.isDone) nowIso else null
                                        )
                                    )
                                )
                            )
                        }
                    }.onFailure {
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log("HOMEWORK", "epgu completeHomework failed: ${it.message}")
                    }
                }
            }
            return
        }

        val hwItem = targetHw
        val token = sessionManager.authToken
        if (hwItem != null && !token.isNullOrBlank()) {
            val cleanToken = if (token.startsWith("Bearer ")) token else "Bearer $token"
            val profileId = sessionManager.profileId.toLongOrNull()?.takeIf { it > 0L }
                ?: _studentProfile.value.id.toLongOrNull()?.takeIf { it > 0L }
                ?: 0L
            val studentId = _studentProfile.value.id.toLongOrNull()?.takeIf { it > 0L } ?: profileId
            val lessonSource = hwItem.lessonId?.let { lid ->
                _weekSchedule.value.values.asSequence().flatten()
                    .firstOrNull { it.id == lid.toString() }?.source
            }
            var hwType = when {
                hwItem.type.equals("EC", ignoreCase = true) || lessonSource.equals("EC", ignoreCase = true) -> "EC"
                hwItem.type.equals("AE", ignoreCase = true) || lessonSource.equals("AE", ignoreCase = true) -> "AE"
                else -> "OO"
            }

            fun revertOptimisticToggle(desiredDone: Boolean) {
                val reverted = _homeworkList.value.map {
                    if (it.id == id) it.copy(isDone = !desiredDone) else it
                }
                _homeworkList.value = reverted
                sessionManager.cachedHomeworkList = reverted
            }

            CoroutineScope(Dispatchers.IO).launch {
                val desiredDone = hwItem.isDone
                try {
                    suspend fun sendMark(entryId: Long, eduType: String) = if (desiredDone) {
                        MeshNetworkClient.familyMobileApi.markHomeworkDone(
                            cleanToken, profileId, RegionRegistry.currentRegion.mesSubsystem, "diary-mobile", entryId, eduType
                        )
                    } else {
                        MeshNetworkClient.familyMobileApi.markHomeworkUndone(
                            cleanToken, profileId, RegionRegistry.currentRegion.mesSubsystem, "diary-mobile", entryId, eduType
                        )
                    }

                    suspend fun resolveFromHomeworksShort(): Pair<Long, String?>? {
                        val targetDate = hwItem.rawTargetDate.substringBefore("T").trim().takeIf { it.length == 10 }
                        val dueDate = hwItem.rawDueDate.substringBefore("T").trim().takeIf { it.length == 10 }
                        val dates = listOfNotNull(targetDate, dueDate).sorted()
                        if (dates.isEmpty() || studentId <= 0L) return null
                        val fromDate = dates.first()
                        val toDate = dates.last()
                        val freshResp = runCatching {
                            MeshNetworkClient.familyMobileApi.getHomeworksShort(
                                token = cleanToken,
                                profileId = profileId,
                                studentId = studentId,
                                from = fromDate,
                                to = toDate
                            )
                        }.getOrNull()
                        val targetDescNorm = hwItem.description.trim().lowercase().replace(Regex("\\s+"), " ")
                        val matchedDto = freshResp?.body()?.payload.orEmpty().firstOrNull { dto ->
                            val sameLesson = hwItem.lessonId != null && dto.lessonId == hwItem.lessonId
                            val sameSubject = dto.subjectName.equals(hwItem.subject, ignoreCase = true)
                            val dtoDescNorm = dto.description.orEmpty().trim().lowercase().replace(Regex("\\s+"), " ")
                            val sameDesc = dtoDescNorm == targetDescNorm
                            (sameLesson && sameSubject) || (sameSubject && sameDesc)
                        }
                        val resolvedId = matchedDto?.homeworkEntryStudentId?.takeIf { it > 0L } ?: return null
                        return resolvedId to matchedDto.type
                    }

                    suspend fun resolveFromLessonDetails(): Long? {
                        val lid = hwItem.lessonId?.takeIf { it > 0L } ?: return null
                        val effectiveGuid = sessionManager.cachedProfile?.contingentGuid?.takeIf { it.isNotBlank() }
                            ?: _studentProfile.value.contingentGuid
                        val detailType = when (hwType) {
                            "EC" -> "EC"
                            "AE" -> "AE"
                            else -> "PLAN"
                        }
                        val resp = runCatching {
                            MeshNetworkClient.familyMobileApi.getLessonScheduleItemDetails(
                                token = cleanToken,
                                profileId = profileId,
                                subsystem = RegionRegistry.currentRegion.mesSubsystem,
                                clientType = "diary-mobile",
                                lessonId = lid,
                                studentId = studentId,
                                personId = effectiveGuid,
                                type = detailType
                            )
                        }.getOrNull() ?: return null
                        if (!resp.isSuccessful) return null
                        val hwEntries = resp.body()?.lessonHomeworks.orEmpty()
                        val targetDescNorm = hwItem.description.trim().lowercase().replace(Regex("\\s+"), " ")
                        val matchedHw = hwEntries.firstOrNull { entry ->
                            val entryNorm = entry.homework.orEmpty().trim().lowercase().replace(Regex("\\s+"), " ")
                            entryNorm.isNotEmpty() && entryNorm == targetDescNorm
                        } ?: hwEntries.firstOrNull()
                        return matchedHw?.homeworkEntryStudentId?.takeIf { it > 0L }
                    }

                    var hId = hwItem.homeworkEntryStudentId ?: id.toLongOrNull()
                    if (hId == null) {
                        val fromShort = resolveFromHomeworksShort()
                        if (fromShort != null) {
                            hId = fromShort.first
                            fromShort.second?.takeIf { it.isNotBlank() }?.let { hwType = it }
                        } else {
                            hId = resolveFromLessonDetails()
                        }
                        if (hId != null) {
                            val patchedList = _homeworkList.value.map {
                                if (it.id == id) it.copy(homeworkEntryStudentId = hId, type = hwType) else it
                            }
                            _homeworkList.value = patchedList
                            sessionManager.cachedHomeworkList = patchedList
                        } else {
                            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                                "HOMEWORK",
                                "markHomework skipped: cannot resolve homeworkEntryStudentId for id=$id type=$hwType"
                            )
                            revertOptimisticToggle(desiredDone)
                            return@launch
                        }
                    }

                    var resp = sendMark(hId, hwType)
                    if (!resp.isSuccessful && (resp.code() == 400 || resp.code() == 404 || resp.code() == 500)) {
                        // Если ID или type в кэше устарели, пробуем получить актуальные из homeworks/short
                        val fromShort = resolveFromHomeworksShort()
                        if (fromShort != null) {
                            val freshId = fromShort.first
                            val freshType = fromShort.second?.takeIf { it.isNotBlank() } ?: hwType
                            if (freshId != hId || freshType != hwType) {
                                val patchedList = _homeworkList.value.map {
                                    if (it.id == id) it.copy(homeworkEntryStudentId = freshId, type = freshType) else it
                                }
                                _homeworkList.value = patchedList
                                sessionManager.cachedHomeworkList = patchedList
                                resp = sendMark(freshId, freshType)
                            }
                        }
                    }

                    if (!resp.isSuccessful) {
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "HOMEWORK",
                            "markHomework(done=$desiredDone, id=$hId, type=$hwType, pid=$profileId) -> HTTP ${resp.code()}"
                        )
                        // Откатываем оптимистичное переключение, чтобы UI соответствовал серверу
                        revertOptimisticToggle(desiredDone)
                    }
                } catch (e: Exception) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log("HOMEWORK", "markHomework error: ${e.message}")
                    revertOptimisticToggle(desiredDone)
                }
            }
        }
    }

    suspend fun fetchSubjectClassRank(
        subjectId: Long? = null,
        subjectName: String? = null,
        targetDate: String? = null
    ): List<AcademicClassRankItem> = withContext(Dispatchers.IO) {
        if (RegionRegistry.currentRegion.isGosuslugiProvider || RegionRegistry.currentRegion.isCollege) {
            return@withContext emptyList()
        }
        val token = sessionManager.authToken ?: return@withContext emptyList()
        val bearerToken = if (token.startsWith("Bearer ")) token else "Bearer $token"
        val effectiveGuid = (sessionManager.cachedProfile?.contingentGuid
            ?: _studentProfile.value.contingentGuid).trim()
        if (effectiveGuid.isBlank()) {
            return@withContext emptyList()
        }
        val effectiveClassUnitId = if (_studentProfile.value.classUnitId > 0) _studentProfile.value.classUnitId else sessionManager.classUnitId
        val requestDate = targetDate?.takeIf { it.isNotBlank() }
            ?: SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        val dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L

        try {
            var resolvedSubjectId = subjectId
            var subjectsRankJson: com.google.gson.JsonElement? = null

            suspend fun fetchSubjectsRankJson(): com.google.gson.JsonElement? {
                if (subjectsRankJson != null) return subjectsRankJson
                val subjRankResp = runCatching {
                    MeshNetworkClient.ratingApi.getSubjectsRank(
                        token = bearerToken,
                        subsystem = RegionRegistry.currentRegion.mesSubsystem,
                        clientType = "diary-mobile",
                        personId = effectiveGuid,
                        date = requestDate
                    )
                }.getOrNull()
                if (subjRankResp != null && subjRankResp.isSuccessful) {
                    subjectsRankJson = subjRankResp.body()
                }
                return subjectsRankJson
            }

            if (resolvedSubjectId != null && resolvedSubjectId <= 0L && !subjectName.isNullOrBlank()) {
                val arr = fetchSubjectsRankJson()?.takeIf { it.isJsonArray }?.asJsonArray
                if (arr != null) {
                    for (el in arr) {
                        val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                        val sName = obj.get("subjectName")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        val sId = obj.get("subjectId")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                        if (sId > 0L && sName.equals(subjectName.trim(), ignoreCase = true)) {
                            resolvedSubjectId = sId
                            break
                        }
                    }
                }
            }

            var ratingResp = if (resolvedSubjectId == null || resolvedSubjectId > 0L) {
                MeshNetworkClient.ratingApi.getClassRank(
                    token = bearerToken,
                    subsystem = RegionRegistry.currentRegion.mesSubsystem,
                    clientType = "diary-mobile",
                    personId = effectiveGuid,
                    classUnitId = effectiveClassUnitId,
                    date = requestDate,
                    subjectId = resolvedSubjectId
                )
            } else null

            if (resolvedSubjectId != null && resolvedSubjectId > 0L &&
                (ratingResp == null || !ratingResp.isSuccessful || ratingResp.body().isNullOrEmpty())
            ) {
                val noClassResp = runCatching {
                    MeshNetworkClient.ratingApi.getClassRank(
                        token = bearerToken,
                        subsystem = RegionRegistry.currentRegion.mesSubsystem,
                        clientType = "diary-mobile",
                        personId = effectiveGuid,
                        classUnitId = null,
                        date = requestDate,
                        subjectId = resolvedSubjectId
                    )
                }.getOrNull()
                if (noClassResp != null && noClassResp.isSuccessful && !noClassResp.body().isNullOrEmpty()) {
                    ratingResp = noClassResp
                }
            }

            if (ratingResp != null && ratingResp.isSuccessful && !ratingResp.body().isNullOrEmpty()) {
                val rankList = ratingResp.body()!!
                val classmatesMap = _classmates.value.associateBy { it.profileId }
                val classmatesGamifMap = _classmates.value.associateBy { it.gamificationId }
                val cachedRanksMap = _academicClassRanks.value.associateBy { it.personId }

                val items = coroutineScope {
                    rankList.map { item ->
                        async(Dispatchers.IO) {
                            val isMe = item.personId.equals(effectiveGuid, ignoreCase = true)
                            val place = item.rank?.rankPlace ?: 0
                            val guid = item.personId.orEmpty()

                            val existing = cachedRanksMap[guid]
                            val rawExistingName = existing?.displayName.orEmpty()
                            var name = if (rawExistingName.startsWith("Ученик ") || rawExistingName == "Одноклассник") "" else rawExistingName
                            var gamifId = existing?.gamificationId ?: ""
                            var pid = existing?.profileId ?: 0L

                            if (isMe) {
                                name = "${_studentProfile.value.lastName} ${_studentProfile.value.firstName} (Вы)"
                                gamifId = _gamificationProfile.value.gamificationId.orEmpty()
                                pid = dynamicProfileId
                            } else if (name.isBlank() && guid.isNotBlank()) {
                                val resolved = resolveClassmateIdentity(
                                    bearerToken = bearerToken,
                                    dynamicProfileId = dynamicProfileId,
                                    guid = guid,
                                    classmatesByPid = classmatesMap,
                                    classmatesByGamif = classmatesGamifMap
                                )
                                name = resolved.displayName
                                if (resolved.gamificationId.isNotBlank()) gamifId = resolved.gamificationId
                                if (resolved.profileId > 0L) pid = resolved.profileId
                            }

                            AcademicClassRankItem(
                                rankPlace = place,
                                averageMark = item.rank?.averageMarkFive ?: 0.0,
                                rankStatus = item.rank?.rankStatus ?: "stable",
                                rankPlace30 = item.rank?.rankPlace30 ?: 0,
                                averageMark30 = item.rank?.averageMarkFive30 ?: 0.0,
                                rankStatus30 = item.rank?.rankStatus30 ?: "stable",
                                isCurrentUser = isMe,
                                personId = guid,
                                imageId = item.imageId,
                                displayName = name,
                                gamificationId = gamifId,
                                profileId = pid
                            )
                        }
                    }.awaitAll()
                }.mapIndexed { idx, it ->
                    if (it.displayName.isBlank()) {
                        it.copy(displayName = "Ученик ${idx + 1}")
                    } else it
                }

                val reconciledItems = sortServerRankItems(items, effectiveGuid)
                if (subjectId != null) {
                    _cachedSubjectRanksMap[subjectId] = reconciledItems
                }
                return@withContext reconciledItems
            }

            // Fallback на /rank/subjects для профильных / подгрупповых предметов, по которым /rank/class не возвращает класс
            if (subjectId != null) {
                val arr = fetchSubjectsRankJson()?.takeIf { it.isJsonArray }?.asJsonArray
                if (arr != null) {
                    val matchedObj = arr.asSequence()
                        .mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject }
                        .firstOrNull { obj ->
                            val sId = obj.get("subjectId")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                            val sName = obj.get("subjectName")?.takeIf { !it.isJsonNull }?.asString?.trim()
                            (resolvedSubjectId != null && resolvedSubjectId > 0L && sId == resolvedSubjectId) ||
                                (!subjectName.isNullOrBlank() && sName.equals(subjectName.trim(), ignoreCase = true))
                        }
                    val rankObj = matchedObj?.get("rank")?.takeIf { it.isJsonObject }?.asJsonObject
                    if (rankObj != null) {
                        val place = rankObj.get("rankPlace")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                        val avgFive = rankObj.get("averageMarkFive")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
                        val status = rankObj.get("rankStatus")?.takeIf { !it.isJsonNull }?.asString ?: "stable"
                        val place30 = rankObj.get("rankPlace30")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                        val avgFive30 = rankObj.get("averageMarkFive30")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
                        val status30 = rankObj.get("rankStatus30")?.takeIf { !it.isJsonNull }?.asString ?: "stable"
                        if (place > 0 || avgFive > 0.0 || place30 > 0 || avgFive30 > 0.0) {
                            val selfItem = AcademicClassRankItem(
                                rankPlace = place,
                                averageMark = avgFive,
                                rankStatus = status,
                                rankPlace30 = place30,
                                averageMark30 = avgFive30,
                                rankStatus30 = status30,
                                isCurrentUser = true,
                                personId = effectiveGuid,
                                imageId = null,
                                displayName = "${_studentProfile.value.lastName} ${_studentProfile.value.firstName} (Вы)".trim(),
                                gamificationId = _gamificationProfile.value.gamificationId.orEmpty(),
                                profileId = dynamicProfileId
                            )
                            val singleList = listOf(selfItem)
                            _cachedSubjectRanksMap[subjectId] = singleList
                            return@withContext singleList
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        val cached = if (subjectId != null) _cachedSubjectRanksMap[subjectId] else null
        if (!cached.isNullOrEmpty()) {
            return@withContext sortServerRankItems(cached, effectiveGuid)
        }
        emptyList()
    }

    suspend fun fetchMarkDetails(markId: Long): DetailedMarkResponseDTO? = withContext(Dispatchers.IO) {
        if (RegionRegistry.currentRegion.isGosuslugiProvider) {
            val idStr = markId.toString()
            val found = _subjectSummaries.value.flatMap { it.marks }.firstOrNull { it.id == idStr }
            return@withContext found?.let { m ->
                DetailedMarkResponseDTO(
                    id = markId,
                    value = m.rawValue,
                    weight = m.weight,
                    controlFormName = m.controlFormName,
                    comment = m.comment,
                    createdAt = m.createdAt ?: m.date
                )
            }
        }
        val token = sessionManager.authToken
        if (!token.isNullOrBlank()) {
            val bearerToken = if (token.startsWith("Bearer ")) token else "Bearer $token"
            val dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L
            val effectiveGuid = sessionManager.cachedProfile?.contingentGuid
                ?: _studentProfile.value.contingentGuid
            if (effectiveGuid.isBlank()) return@withContext null
            return@withContext try {
                val resp = MeshNetworkClient.familyMobileApi.getMarkDetails(
                    token = bearerToken,
                    profileId = dynamicProfileId,
                    subsystem = "familymp",
                    clientType = "diary-mobile",
                    markId = markId,
                    personId = effectiveGuid
                )
                if (resp.isSuccessful) resp.body() else null
            } catch (_: Exception) {
                null
            }
        }
        // Fallback for demo mode and mock data with correction history
        DetailedMarkResponseDTO(
            id = markId,
            value = "5",
            weight = 1.5,
            controlFormName = "Контрольная работа",
            comment = "Работа пересдана, точка исправлена на отлично",
            createdAt = "2026-11-02T10:15:00Z",
            history = listOf(
                MarkHistoryItemDTO(
                    date = "2026-10-25T08:30:00Z",
                    before = SimpleMarkDTO(id = markId, value = ".", isPoint = true, weight = 1.5, createdAt = "2026-10-25T08:30:00Z"),
                    after = SimpleMarkDTO(id = markId, value = "5", isPoint = false, weight = 1.5, createdAt = "2026-11-02T10:15:00Z")
                )
            )
        )
    }

    suspend fun fetchLessonClassRank(lesson: LessonScheduleItem): List<AcademicClassRankItem> = withContext(Dispatchers.IO) {
        if (RegionRegistry.currentRegion.isGosuslugiProvider || RegionRegistry.currentRegion.isCollege) {
            return@withContext emptyList()
        }
        val token = sessionManager.authToken ?: return@withContext emptyList()
        val bearerToken = if (token.startsWith("Bearer ")) token else "Bearer $token"
        val effectiveGuid = (sessionManager.cachedProfile?.contingentGuid
            ?: _studentProfile.value.contingentGuid).trim()
        if (effectiveGuid.isBlank()) {
            return@withContext emptyList()
        }
        val effectiveClassUnitId = if (_studentProfile.value.classUnitId > 0) _studentProfile.value.classUnitId else sessionManager.classUnitId
        val lessonDate = lesson.date.ifBlank {
            lesson.markCreatedAt?.take(10) ?: SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        }
        val cacheKey = "${lessonDate}_${lesson.subjectId}_${lesson.subject}_${lesson.id}"
        val dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L
        val userLessonMark = lesson.mark ?: 0

        _cachedLessonRanksMap[cacheKey]?.let { return@withContext it }

        try {
            var rankList: List<ClassRankPersonItem>? = null
            if (lesson.subjectId > 0) {
                val subjResp = MeshNetworkClient.ratingApi.getClassRank(
                    token = bearerToken,
                    subsystem = "familymp",
                    clientType = "diary-mobile",
                    personId = effectiveGuid,
                    classUnitId = effectiveClassUnitId,
                    date = lessonDate,
                    subjectId = lesson.subjectId
                )
                if (subjResp.isSuccessful && !subjResp.body().isNullOrEmpty()) {
                    rankList = subjResp.body()
                }
            }

            if (rankList.isNullOrEmpty()) {
                val dateResp = MeshNetworkClient.ratingApi.getClassRank(
                    token = bearerToken,
                    subsystem = "familymp",
                    clientType = "diary-mobile",
                    personId = effectiveGuid,
                    classUnitId = effectiveClassUnitId,
                    date = lessonDate,
                    subjectId = null
                )
                if (dateResp.isSuccessful && dateResp.body() != null) {
                    rankList = dateResp.body()
                }
            }

            if (!rankList.isNullOrEmpty()) {
                val classmatesByGuid = _classmates.value.associateBy { it.contingentGuid.lowercase() }
                val classmatesByPid = _classmates.value.associateBy { it.profileId }
                val classmatesByGamif = _classmates.value.associateBy { it.gamificationId }
                val cachedRanksMap = _academicClassRanks.value.associateBy { it.personId.lowercase() }

                val items = coroutineScope {
                    rankList.map { item ->
                        async(Dispatchers.IO) {
                            val isMe = item.personId.equals(effectiveGuid, ignoreCase = true)
                            val guid = item.personId.orEmpty()
                            val lowerGuid = guid.lowercase()

                            val existing = cachedRanksMap[lowerGuid]
                            val cm = classmatesByGuid[lowerGuid] ?: (existing?.profileId?.let { classmatesByPid[it] })
                            val rawExistingName = existing?.displayName.orEmpty()
                            var name = if (rawExistingName.startsWith("Ученик ") || rawExistingName == "Одноклассник") "" else rawExistingName
                            var gamifId = existing?.gamificationId ?: cm?.gamificationId.orEmpty()
                            var pid = existing?.profileId ?: cm?.profileId ?: 0L

                            if (isMe) {
                                name = "${_studentProfile.value.lastName} ${_studentProfile.value.firstName} (Вы)"
                                gamifId = _gamificationProfile.value.gamificationId.orEmpty()
                                pid = dynamicProfileId
                            } else if (name.isBlank() && cm != null) {
                                name = "${cm.lastName} ${cm.firstName}".trim()
                            } else if (name.isBlank() && guid.isNotBlank()) {
                                val resolved = resolveClassmateIdentity(
                                    bearerToken = bearerToken,
                                    dynamicProfileId = dynamicProfileId,
                                    guid = guid,
                                    classmatesByPid = classmatesByPid,
                                    classmatesByGamif = classmatesByGamif
                                )
                                name = resolved.displayName
                                if (resolved.gamificationId.isNotBlank()) gamifId = resolved.gamificationId
                                if (resolved.profileId > 0L) pid = resolved.profileId
                            }

                            val serverAvg = item.rank?.averageMarkFive ?: 0.0
                            val assignedMark: Int? = if (isMe && userLessonMark > 0) userLessonMark else null
                            val finalScore = if (isMe && userLessonMark > 0) userLessonMark.toDouble() else serverAvg

                            AcademicClassRankItem(
                                rankPlace = item.rank?.rankPlace ?: 1,
                                averageMark = finalScore,
                                rankStatus = item.rank?.rankStatus ?: "stable",
                                isCurrentUser = isMe,
                                personId = guid,
                                imageId = item.imageId,
                                displayName = if (name.isNotBlank()) name else "Одноклассник",
                                gamificationId = gamifId,
                                profileId = pid,
                                lessonMark = assignedMark
                            )
                        }
                    }.awaitAll()
                }

                val rankedItems = items.sortedWith(
                    compareBy<AcademicClassRankItem> { it.rankPlace }
                        .thenByDescending { it.averageMark }
                )

                _cachedLessonRanksMap[cacheKey] = rankedItems
                return@withContext rankedItems
            }
        } catch (_: Exception) {}

        emptyList()
    }

    suspend fun fetchLessonDetails(lessonId: Long, lessonType: String? = null): LessonScheduleItem? = withContext(Dispatchers.IO) {
        val idStr = lessonId.toString()
        val cachedLesson = _weekSchedule.value.values.flatten().firstOrNull { it.id == idStr }
            ?: _scheduleToday.value.firstOrNull { it.id == idStr }
            ?: _scheduleTomorrow.value.firstOrNull { it.id == idStr }
        if (RegionRegistry.currentRegion.isGosuslugiProvider) {
            return@withContext cachedLesson
        }
        val token = sessionManager.authToken ?: return@withContext null
        val bearerToken = if (token.startsWith("Bearer ")) token else "Bearer $token"
        val effectiveGuid = sessionManager.cachedProfile?.contingentGuid?.takeIf { it.isNotBlank() }
            ?: _studentProfile.value.contingentGuid
        val dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L
        val studentId = sessionManager.studentId
        val effectiveType = lessonType?.takeIf { it.isNotBlank() }
            ?: cachedLesson?.source?.takeIf { it.isNotBlank() }
            ?: "PLAN"

        try {
            val resp = MeshNetworkClient.familyMobileApi.getLessonScheduleItemDetails(
                token = bearerToken,
                profileId = dynamicProfileId,
                subsystem = RegionRegistry.currentRegion.mesSubsystem,
                clientType = "diary-mobile",
                lessonId = lessonId,
                studentId = studentId,
                personId = effectiveGuid,
                type = effectiveType
            )
            if (resp.isSuccessful && resp.body() != null) {
                val b = resp.body()!!
                val t = b.teacher
                val teacherName = "${t?.lastName.orEmpty()} ${t?.firstName.orEmpty()} ${t?.middleName.orEmpty()}".trim()
                val roomStr = listOfNotNull(b.roomNumber?.takeIf { it.isNotBlank() }?.let { "Каб. $it" }, b.roomName).joinToString(" • ")
                // «Место проведения»: только адрес здания и только для региона колледжа
                val locationInfoStr = if (sessionManager.selectedRegionId == RegionRegistry.REGION_MOSCOW_COLLEGE) b.buildingName?.trim()?.takeIf { it.isNotEmpty() } else null
                val hw = combineLessonHomeworkTexts(b.lessonHomeworks?.map { it.homework })
                val mappedMarks = b.marks.orEmpty().map { m ->
                    val rawStr = m.value?.trim().orEmpty()
                    val isPt = m.isPoint == true || rawStr.endsWith(".") || rawStr == "."
                    val cleanVal = rawStr.removeSuffix(".").removeSuffix("*").trim().toIntOrNull() ?: 0
                    val isCorrected = rawStr.contains("*") || rawStr.endsWith("*")
                    MarkItem(
                        id = m.id?.toString() ?: "",
                        subject = b.subjectName.orEmpty(),
                        subjectId = b.subjectId ?: 0L,
                        value = cleanVal,
                        rawValue = rawStr,
                        isPoint = isPt,
                        pointDate = m.pointDate,
                        weight = m.weight ?: 1.0,
                        date = "",
                        topic = m.controlFormName ?: m.comment ?: "",
                        controlFormName = m.controlFormName,
                        comment = m.comment,
                        createdAt = m.createdAt,
                        isPointCorrected = isCorrected,
                        hasCorrection = isCorrected
                    )
                }
                val firstMark = b.marks?.firstOrNull()
                val rawMarkStr = firstMark?.value?.trim()
                val isPt = firstMark?.isPoint == true || rawMarkStr?.endsWith(".") == true || rawMarkStr == "."
                val markVal = rawMarkStr?.removeSuffix(".")?.toIntOrNull()
                val markW = firstMark?.weight ?: 1.0

                // Filter and enrich materials (including homework attachments and lesson materials)
                val lessonEntries = b.details?.additionalMaterials.orEmpty().map {
                    Triple(it, false, Pair<Long?, Long?>(null, null))
                }
                val hwEntries = b.lessonHomeworks.orEmpty().flatMap { hwItem ->
                    val realEntryId = hwItem.homeworkEntryId?.takeIf { it > 0L }
                        ?: hwItem.homeworkEntryStudentId?.let { entryStudentToHomeworkEntryCache[it] }
                    if (realEntryId != null && hwItem.homeworkEntryStudentId != null) {
                        entryStudentToHomeworkEntryCache[hwItem.homeworkEntryStudentId] = realEntryId
                    }
                    val hwIds = hwItem.homeworkEntryStudentId to realEntryId
                    hwItem.additionalMaterials.orEmpty().map { mat ->
                        val matUuid = mat.uuid?.trim()?.takeIf { it.isNotBlank() }
                        if (matUuid != null && realEntryId != null) {
                            materialToHomeworkEntryCache[matUuid.lowercase()] = realEntryId
                        }
                        Triple(mat, true, hwIds)
                    }
                }
                val rawMaterialEntries = (lessonEntries + hwEntries).distinctBy { (mat, isHw, hwIds) ->
                    "${isHw}_${hwIds.first ?: 0L}_${hwIds.second ?: 0L}_${mat.id ?: 0L}_${mat.uuid.orEmpty()}_${mat.urls?.firstOrNull()?.url.orEmpty()}_${mat.title.orEmpty()}"
                }
                val testMaterials = mutableListOf<LessonMaterialItem>()
                val fileMaterials = mutableListOf<LessonMaterialItem>()

                // Try to resolve exact launcher URLs via materialsApi
                val reqItems = rawMaterialEntries.mapNotNull { (mat, isHw, hwIds) ->
                    val uuid = mat.uuid?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    MaterialRequestItem(
                        uuid = uuid,
                        selectedMode = mat.selectedMode?.takeIf { it.isNotBlank() } ?: if (isHw) "execute" else "learn",
                        purpose = if (isHw) "for_home" else "for_lesson",
                        homeworkEntryStudentId = if (isHw) hwIds.first else null
                    )
                }.distinctBy { "${it.uuid}_${it.purpose}_${it.selectedMode}_${it.homeworkEntryStudentId ?: 0L}" }

                val region = RegionRegistry.currentRegion
                val baseSchoolUrl = region.apiSchoolUrl.trimEnd('/')
                val launcherPath = if (region.isMoscowRegion || region.isGosuslugiProvider) {
                    "/api/launcher/v1/launch"
                } else {
                    "/api/materials/launcher/v1/launch"
                }

                val hwDetailedMap = mutableMapOf<String, DetailedMaterialItem>()
                val lessonDetailedMap = mutableMapOf<String, DetailedMaterialItem>()
                if (reqItems.isNotEmpty() && !bearerToken.isNullOrBlank()) {
                    try {
                        val matReq = AdditionalMaterialsRequest(materials = reqItems)
                        val matResp = MeshNetworkClient.materialsApi.getAdditionalMaterials(
                            token = bearerToken,
                            profileId = dynamicProfileId,
                            subsystem = region.mesSubsystem,
                            globalRoleId = resolveMaterialsGlobalRoleId(region),
                            body = matReq
                        )
                        if (matResp.isSuccessful) {
                            matResp.body()?.additionalMaterials.orEmpty().forEach { wrapper ->
                                val isHwGroup = wrapper.purpose == "for_home"
                                val targetMap = if (isHwGroup) hwDetailedMap else lessonDetailedMap
                                wrapper.materialGroups.orEmpty().forEach { group ->
                                    group.materials.orEmpty().forEach { dMat ->
                                        dMat.uuid?.let { targetMap[it] = dMat }
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                val lrsWorkIds = rawMaterialEntries.mapNotNull { (_, isHw, hwIds) ->
                    if (isHw) hwIds.second ?: hwIds.first else null
                }
                val lrsResultsMap = if (lrsWorkIds.isNotEmpty() && !bearerToken.isNullOrBlank() && effectiveGuid.isNotBlank()) {
                    fetchLrsMaterialResults(
                        workIds = lrsWorkIds,
                        bearerToken = bearerToken,
                        personGuid = effectiveGuid
                    )
                } else {
                    emptyMap()
                }

                rawMaterialEntries.forEach { (mat, isHw, hwIds) ->
                    val detailed = mat.uuid?.let {
                        if (isHw) hwDetailedMap[it] ?: lessonDetailedMap[it]
                        else lessonDetailedMap[it] ?: hwDetailedMap[it]
                    }

                    val type = (detailed?.type?.takeIf { it.isNotBlank() } ?: mat.type).orEmpty().lowercase()
                    val typeName = (detailed?.typeName?.takeIf { it.isNotBlank() } ?: mat.typeName).orEmpty().lowercase()
                    val actionName = (detailed?.actionName?.takeIf { it.isNotBlank() } ?: mat.actionName).orEmpty().lowercase()
                    val actionId = detailed?.actionId ?: mat.actionId
                    val title = (detailed?.title?.takeIf { it.isNotBlank() } ?: mat.title).orEmpty().lowercase()

                    val hasFileExtension = Regex("\\.(pdf|doc|docx|odt|xls|xlsx|ppt|pptx|png|jpg|jpeg|zip|rar|7z|txt)$", RegexOption.IGNORE_CASE)
                        .containsMatchIn(detailed?.title ?: mat.title.orEmpty())
                    val hasFileLink = mat.urls?.any { it.type == "file_link" || it.url?.contains("/attachments/files/") == true } == true ||
                        detailed?.urls?.any { it.type == "file_link" || it.url?.contains("/attachments/files/") == true } == true
                    val isExplicitTest = isExplicitDigitalTest(type, typeName, actionId)
                    val isExplicitFile = !isExplicitTest && (type == "attachments" || type == "attachment" || type == "file" || hasFileLink || hasFileExtension)

                    if (isExplicitFile) {
                        val directFileUrl = mat.urls?.find { it.type == "file_link" }?.url
                            ?: mat.urls?.firstOrNull { it.url?.contains("/attachments/files/") == true }?.url
                            ?: mat.urls?.firstOrNull { !it.url.isNullOrBlank() }?.url

                        val cleanTitle = mat.title?.takeIf { it.isNotBlank() } ?: "Файл к уроку"
                        val ext = cleanTitle.substringAfterLast('.', "").lowercase()
                        val cleanTypeName = when (ext) {
                            "pdf" -> "PDF документ"
                            "odt" -> "Документ ODT"
                            "doc", "docx" -> "Документ Word"
                            "ppt", "pptx" -> "Презентация PowerPoint"
                            "xls", "xlsx" -> "Таблица Excel"
                            "zip", "rar", "7z" -> "Архив"
                            "png", "jpg", "jpeg" -> "Изображение"
                            else -> mat.typeName?.takeIf { it.isNotBlank() && it != "Прочее" } ?: "Материал к уроку"
                        }

                        if (!directFileUrl.isNullOrBlank()) {
                            fileMaterials.add(
                                LessonMaterialItem(
                                    title = cleanTitle,
                                    typeName = cleanTypeName,
                                    url = directFileUrl,
                                    isFile = true,
                                    isLessonMaterial = !isHw
                                )
                            )
                        }
                    } else {
                        val isTest = isDigitalTestMaterial(
                            isHomeworkMaterial = isHw,
                            selectedMode = mat.selectedMode,
                            type = type,
                            typeName = typeName,
                            actionName = actionName,
                            title = title,
                            actionId = actionId
                        )

                        if (isTest) {
                            val materialUuid = detailed?.uuid?.takeIf { it.isNotBlank() }
                                ?: mat.uuid?.takeIf { it.isNotBlank() }
                            val rawLink = detailed?.urls?.find { it.type == "launch" }?.url
                                ?: detailed?.urls?.find { it.type == "player" }?.url
                                ?: detailed?.urls?.find { it.type == "view" }?.url
                                ?: detailed?.urls?.firstOrNull { !it.url.isNullOrBlank() }?.url
                                ?: mat.urls?.find { it.type == "launch" }?.url
                                ?: mat.urls?.find { it.type == "player" }?.url
                                ?: mat.urls?.firstOrNull { !it.url.isNullOrBlank() }?.url

                            val isGosuslugiLink = rawLink?.contains("gosuslugi.ru") == true
                            val resolvedEntryIdForMat = hwIds.second
                                ?: materialUuid?.let { materialToHomeworkEntryCache[it.lowercase()] }
                            val launchHwEntryIds = listOfNotNull(resolvedEntryIdForMat).distinct()
                            val partnerLaunchUrl = if (isHw && !isGosuslugiLink && !materialUuid.isNullOrBlank() && !bearerToken.isNullOrBlank()) {
                                launchHwEntryIds.firstNotNullOfOrNull { entryId ->
                                    fetchHomeworkLaunchUrl(
                                        materialUuid = materialUuid,
                                        homeworkEntryId = entryId,
                                        bearerToken = bearerToken,
                                        profileId = dynamicProfileId
                                    )
                                }
                            } else null

                            val finalUrl = resolveMaterialLaunchUrl(
                                region = region,
                                baseSchoolUrl = baseSchoolUrl,
                                launcherPath = launcherPath,
                                partnerLaunchUrl = partnerLaunchUrl,
                                rawLink = rawLink,
                                materialUuid = materialUuid,
                                materialId = mat.id
                            )

                            val matTitle = detailed?.title?.takeIf { it.isNotBlank() }
                                ?: mat.title?.takeIf { it.isNotBlank() }
                                ?: detailed?.typeName?.takeIf { it.isNotBlank() }
                                ?: mat.typeName?.takeIf { it.isNotBlank() }
                                ?: "Тестовое задание"

                            val matTypeName = detailed?.typeName?.takeIf { it.isNotBlank() }
                                ?: mat.typeName?.takeIf { it.isNotBlank() }
                                ?: "Тест"

                            val lrsStatus = mat.uuid?.let { lrsResultsMap[it] }

                            if (!materialUuid.isNullOrBlank() && resolvedEntryIdForMat != null && resolvedEntryIdForMat > 0L) {
                                Regex("""/challenge/([0-9]+)""")
                                    .find(java.net.URLDecoder.decode(finalUrl.orEmpty(), "UTF-8"))
                                    ?.groupValues?.getOrNull(1)
                                    ?.let { cid -> challengeToMaterialEntryCache[cid] = materialUuid to resolvedEntryIdForMat }
                            }
                            val testItem = ru.mesh.expressive.data.local.CdzLocalResultCache.applyToMaterial(
                                context = ru.mesh.expressive.MeshApplication.appContext,
                                sessionManager = sessionManager,
                                item = LessonMaterialItem(
                                    title = matTitle,
                                    typeName = matTypeName,
                                    url = finalUrl,
                                    isFile = false,
                                    isDone = lrsStatus?.isDone == true,
                                    needsReview = lrsStatus?.needsReview == true,
                                    resultScoreText = lrsStatus?.scoreText,
                                    materialUuid = materialUuid,
                                    homeworkEntryId = resolvedEntryIdForMat
                                )
                            )
                            testMaterials.add(testItem)
                        } else {
                            val fileUrl = detailed?.urls?.find { it.type == "download" || it.type == "view" || it.type == "player" || it.type == "launch" }?.url
                                ?: detailed?.urls?.firstOrNull { !it.url.isNullOrBlank() }?.url
                                ?: mat.urls?.find { it.type == "download" || it.type == "view" || it.type == "player" || it.type == "launch" }?.url
                                ?: mat.urls?.firstOrNull { !it.url.isNullOrBlank() }?.url
                                ?: if (!mat.uuid.isNullOrBlank()) "https://uchebnik.mos.ru/cms/materials/${mat.uuid}/view" else null

                            val matTitle = detailed?.title?.takeIf { it.isNotBlank() }
                                ?: mat.title?.takeIf { it.isNotBlank() }
                                ?: "Материал к уроку"

                            val matTypeName = detailed?.typeName?.takeIf { it.isNotBlank() }
                                ?: mat.typeName?.takeIf { it.isNotBlank() }
                                ?: when {
                                    type.contains("pdf") -> "Документ PDF"
                                    type.contains("doc") -> "Документ"
                                    type.contains("presentation") || type.contains("ppt") -> "Презентация"
                                    type.contains("image") || type.contains("pic") -> "Изображение"
                                    else -> "Прикрепленный файл"
                                }

                            if (!fileUrl.isNullOrBlank()) {
                                val fileMatUuid = detailed?.uuid?.takeIf { it.isNotBlank() } ?: mat.uuid?.takeIf { it.isNotBlank() }
                                val fileEntryId = if (isHw) {
                                    hwIds.second ?: fileMatUuid?.let { materialToHomeworkEntryCache[it.lowercase()] }
                                } else null
                                fileMaterials.add(
                                    LessonMaterialItem(
                                        title = matTitle,
                                        typeName = matTypeName,
                                        url = fileUrl,
                                        isFile = true,
                                        materialUuid = fileMatUuid,
                                        homeworkEntryId = fileEntryId,
                                        isLessonMaterial = !isHw
                                    )
                                )
                            }
                        }
                    }
                }

                val mappedStudentWork = b.studentWork?.let { sw ->
                    val swId = sw.studentWorkId ?: sw.id ?: 0L
                    if (swId > 0L) lessonWorkIdCache[lessonId] = swId
                    val mappedFiles = sw.files.orEmpty().mapIndexed { fIdx, f ->
                        val ext = f.type?.trim()?.lowercase()?.ifBlank { "jpg" } ?: "jpg"
                        val ord = f.ordinal ?: (fIdx + 1)
                        StudentWorkAttachmentInfo(
                            id = f.fileUuid?.takeIf { it.isNotBlank() } ?: f.id.orEmpty(),
                            fileName = f.fileName?.takeIf { it.isNotBlank() } ?: "Файл $ord.$ext",
                            fileUrl = f.fileUrl.orEmpty(),
                            extension = ext,
                            ordinal = ord,
                            size = f.size ?: 0L,
                            uploadedBy = f.uploadedBy ?: "student"
                        )
                    }.sortedBy { it.ordinal }
                    StudentWorkInfo(
                        studentWorkId = swId,
                        variant = sw.variant,
                        files = mappedFiles
                    )
                }

                val (dedupFiles, dedupTests) = partitionTestAndFileMaterials(fileMaterials, testMaterials)
                return@withContext LessonScheduleItem(
                    id = b.id?.toString() ?: lessonId.toString(),
                    subject = b.subjectName.orEmpty(),
                    subjectId = b.subjectId ?: 0L,
                    date = cachedLesson?.date.orEmpty(),
                    lessonNumber = cachedLesson?.lessonNumber ?: 1,
                    startTime = cachedLesson?.startTime.orEmpty(),
                    endTime = cachedLesson?.endTime.orEmpty(),
                    room = roomStr,
                    locationInfo = locationInfoStr,
                    teacherName = teacherName.ifBlank { "Учитель" },
                    mark = markVal,
                    rawMark = rawMarkStr,
                    isPoint = isPt,
                    pointDate = firstMark?.pointDate,
                    markId = firstMark?.id,
                    markWeight = markW,
                    markComment = firstMark?.comment,
                    markControlForm = firstMark?.controlFormName,
                    markCreatedAt = firstMark?.createdAt,
                    marks = mappedMarks,
                    homework = hw,
                    topic = b.details?.lessonTopic,
                    isControlWork = b.courseLessonType == "THEMATIC_TEST" ||
                        b.courseLessonType == "MODULE_TEST" ||
                        b.lessonTypeNsi?.name?.contains("контрольн", ignoreCase = true) == true,
                    lessonFormName = b.lessonTypeNsi?.name,
                    testMaterials = dedupTests,
                    fileMaterials = dedupFiles,
                    materialsCount = dedupFiles.size + dedupTests.size,
                    beginUtcMs = b.beginUtc?.takeIf { it > 0L }?.let { it * 1000L },
                    endUtcMs = b.endUtc?.takeIf { it > 0L }?.let { it * 1000L },
                    studentWork = mappedStudentWork
                )
            }
        } catch (_: Exception) {}
        null
    }

    /**
     * Загружает материалы и тесты ЦДЗ для домашнего задания напрямую по UUID из materials_amount,
     * когда lesson_id отсутствует или не содержит материалов ДЗ.
     */
    private fun sanitizePeriodSchedule(items: List<PeriodScheduleItemDTO>): List<PeriodScheduleItemDTO> =
        items.map {
            PeriodScheduleItemDTO(
                date = (it.date as String?) ?: "",
                type = (it.type as String?) ?: "workday",
                title = (it.title as String?) ?: ""
            )
        }

    fun calculateVacationPeriods(items: List<PeriodScheduleItemDTO>): List<VacationPeriodInfo> {
        if (items.isEmpty()) return emptyList()
        val safeItems = sanitizePeriodSchedule(items)
        val vacations = mutableListOf<VacationPeriodInfo>()
        val vacationDays = safeItems.filter { it.type == "vacation" || it.title.contains("каникул", ignoreCase = true) }
        if (vacationDays.isEmpty()) return emptyList()

        val today = java.time.LocalDate.now()

        fun buildVacationInfo(group: List<PeriodScheduleItemDTO>): VacationPeriodInfo? {
            val start = group.first().date
            val end = group.last().date
            val title = group.first().title.ifBlank { "Каникулы" }
            return try {
                val dStart = java.time.LocalDate.parse(start.take(10))
                val dEnd = java.time.LocalDate.parse(end.take(10))
                val isCurrent = !today.isBefore(dStart) && !today.isAfter(dEnd)
                val isUpcoming = today.isBefore(dStart)
                val daysUntil = if (isUpcoming) java.time.temporal.ChronoUnit.DAYS.between(today, dStart).toInt() else null
                VacationPeriodInfo(title, start, end, group.size, isCurrent, isUpcoming, daysUntil)
            } catch (_: Exception) {
                null
            }
        }

        var currentGroup = mutableListOf<PeriodScheduleItemDTO>()
        for (day in vacationDays) {
            if (currentGroup.isEmpty()) {
                currentGroup.add(day)
            } else {
                val last = currentGroup.last()
                try {
                    val d1 = java.time.LocalDate.parse(last.date.take(10))
                    val d2 = java.time.LocalDate.parse(day.date.take(10))
                    val diffDays = java.time.temporal.ChronoUnit.DAYS.between(d1, d2).toInt()
                    if (diffDays <= 2 && (day.title == last.title || day.title.contains("каникул", ignoreCase = true))) {
                        currentGroup.add(day)
                    } else {
                        buildVacationInfo(currentGroup)?.let { vacations.add(it) }
                        currentGroup = mutableListOf(day)
                    }
                } catch (_: Exception) {
                    currentGroup.add(day)
                }
            }
        }
        if (currentGroup.isNotEmpty()) {
            buildVacationInfo(currentGroup)?.let { vacations.add(it) }
        }
        return vacations
    }

    private fun isUsableEpguStudent(s: ru.mesh.expressive.data.remote.EpguStudentInfoDto): Boolean =
        ru.mesh.expressive.data.remote.EpguStudentSelector.isUsableStudent(s)

    private fun pickBestEpguStudent(
        students: List<ru.mesh.expressive.data.remote.EpguStudentInfoDto>,
        savedStudentId: String?
    ): ru.mesh.expressive.data.remote.EpguStudentInfoDto? =
        ru.mesh.expressive.data.remote.EpguStudentSelector.pickBestStudent(students, savedStudentId)

    private fun parseEpguErrorDescription(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.startsWith("{")) {
            runCatching {
                val obj = org.json.JSONObject(text)
                sequenceOf("error_description", "description", "message", "detail", "error")
                    .mapNotNull { key ->
                        obj.optString(key).trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                    }
                    .firstOrNull()
            }.getOrNull()?.let { return it.take(200) }
            return null
        }
        return text.take(200)
    }

    private fun epguAuthErrorMessage(code: Int, description: String?): String {
        val detail = description?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return when (code) {
            403 -> "Недостаточный уровень учётной записи ЕПГУ (HTTP 403)$detail. " +
                "Подтвердите учётную запись и привяжите дневник на gosuslugi.ru, затем войдите через Госуслуги заново"
            404 -> "Дети не найдены в ЕПГУ (HTTP 404)$detail. " +
                "Проверьте, что дневник привязан к вашей учётной записи на gosuslugi.ru, и войдите через Госуслуги заново"
            else -> "Ошибка ЕПГУ v2/auth/student: HTTP $code$detail"
        }
    }

    private suspend fun fetchGosuslugiRemoteDataInternal(
        forceRoleOverride: String? = null
    ): Unit = withContext(Dispatchers.IO) {
        try {
            _epguSyncError.value = null
            val accessToken = sessionManager.epguAccessToken
            val accessExpired = !accessToken.isNullOrBlank() &&
                ru.mesh.expressive.data.local.TokenUtils.isJwtExpired(accessToken)
            if (sessionManager.epguSessionId.isNullOrBlank() || accessToken.isNullOrBlank() || accessExpired) {
                val refreshRes = gosuslugiAuth.refreshSession(forceEsiaRefresh = accessExpired)
                if (refreshRes.isFailure && (sessionManager.epguSessionId.isNullOrBlank() || accessToken.isNullOrBlank())) {
                    notifyUnauthorized()
                    return@withContext
                }
            }

            // В ru.gosuslugi.school параметр role передается строго в верхнем регистре ("STUDENT" / "PARENT")
            val hadSavedRole = forceRoleOverride ?: sessionManager.epguRole?.takeIf { it == "STUDENT" || it == "PARENT" }
            var detectedRole = hadSavedRole ?: "STUDENT"
            var studentsResp = executeGosuslugiWithRefresh { gosuslugiApi.getStudents(detectedRole) }
            if (studentsResp.code() == 401) {
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "EPGU_SYNC",
                    "getStudents($detectedRole) failed with HTTP 401 after refresh"
                )
                _epguSyncError.value = "Сессия ЕПГУ истекла (HTTP 401). Войдите через Госуслуги заново"
                notifyUnauthorized()
                return@withContext
            }
            val primaryList = studentsResp.body().orEmpty()
            var cachedAltStudents: List<ru.mesh.expressive.data.remote.EpguStudentInfoDto>? = null
            if (forceRoleOverride == null && ru.mesh.expressive.data.remote.EpguStudentSelector.shouldProbeAlternateRole(
                    primaryRole = detectedRole,
                    primarySuccess = studentsResp.isSuccessful,
                    primaryList = primaryList,
                    hadSavedRole = hadSavedRole
                )
            ) {
                if (!studentsResp.isSuccessful || primaryList.isEmpty()) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "getStudents($detectedRole) -> code=${studentsResp.code()}, count=${studentsResp.body()?.size ?: -1}"
                    )
                }
                val altRole = if (detectedRole == "STUDENT") "PARENT" else "STUDENT"
                val altResp = executeGosuslugiWithRefresh { gosuslugiApi.getStudents(altRole) }
                if (altResp.code() == 401 && !studentsResp.isSuccessful) {
                    _epguSyncError.value = "Сессия ЕПГУ истекла (HTTP 401). Войдите через Госуслуги заново"
                    notifyUnauthorized()
                    return@withContext
                }
                val altList = altResp.body().orEmpty()
                if (altResp.isSuccessful && altRole == "PARENT") {
                    cachedAltStudents = altList
                }
                if (ru.mesh.expressive.data.remote.EpguStudentSelector.shouldSwitchToAlternateRole(
                        primaryRole = detectedRole,
                        primarySuccess = studentsResp.isSuccessful,
                        primaryList = primaryList,
                        altSuccess = altResp.isSuccessful,
                        altList = altList
                    )
                ) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "Switched role $detectedRole -> $altRole (primary=${primaryList.size}, alt=${altList.size})"
                    )
                    detectedRole = altRole
                    studentsResp = altResp
                    // Сбрасываем старый studentId, если он принадлежал предыдущей роли (например, родителю в STUDENT)
                    sessionManager.selectedChildId = null
                    sessionManager.epguStudentId = null
                }
            }
            if (!studentsResp.isSuccessful) {
                val code = studentsResp.code()
                val rawError = runCatching { studentsResp.errorBody()?.string() }.getOrNull()
                studentsResp.errorBody()?.close()
                val description = parseEpguErrorDescription(rawError)
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "EPGU_SYNC",
                    "getStudents($detectedRole) failed: HTTP $code desc=${description.orEmpty().take(140)}"
                )
                if (code == 404 || code == 403) {
                    // Не оставляем закэшированный studentId от прошлой сессии/роли:
                    // на gosuslugi.ru привязка могла смениться.
                    sessionManager.selectedChildId = null
                    sessionManager.epguStudentId = null
                }
                _epguSyncError.value = epguAuthErrorMessage(code, description)
                if (code == 401) notifyUnauthorized()
                return@withContext
            }

            sessionManager.epguRole = detectedRole
            val students = studentsResp.body().orEmpty()
            val epguChildren = students.filter { it.disabled != true }.mapNotNull { s ->
                val sid = s.studentId.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ChildProfileSummary(
                    id = sid,
                    firstName = s.firstName.orEmpty(),
                    lastName = s.lastName.orEmpty(),
                    middleName = s.middleName.orEmpty(),
                    className = if (!s.region.isNullOrBlank()) "Регион ${s.region}" else "",
                    schoolName = "Госуслуги Моя школа"
                )
            }
            if (epguChildren.isNotEmpty()) {
                _childrenList.value = epguChildren
                sessionManager.cachedChildrenList = epguChildren
            }
            val isParent = (detectedRole == "PARENT") || (students.size > 1)
            _isParentAccount.value = isParent
            sessionManager.isParentAccount = isParent

            val savedStudentId = sessionManager.selectedChildId ?: sessionManager.epguStudentId
            val activeStudent = pickBestEpguStudent(students, savedStudentId)
                ?: run {
                    _epguSyncError.value = "Учётная запись обучающегося не найдена в ЕПГУ"
                    return@withContext
                }
            sessionManager.selectedChildId = activeStudent.studentId

            val studentId = activeStudent.studentId
            sessionManager.epguStudentId = studentId
            sessionManager.studentId = studentId.toLongOrNull() ?: 0L

            if (activeStudent.permissionMark == false) {
                runCatching {
                    executeGosuslugiWithRefresh {
                        gosuslugiApi.agreeParticipation(
                            ru.mesh.expressive.data.remote.EpguAgreeParticipationRequest(
                                studentId = studentId,
                                prnMark = true
                            )
                        )
                    }
                }
            }

            val schoolRegionActive = activeStudent.regionActive == true
            val collegeRegionActive = activeStudent.collegeRegionActive == true
            if (!schoolRegionActive && !collegeRegionActive) {
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "EPGU_SYNC",
                    "Region flag inactive for student=$studentId: region=${activeStudent.region}, regionActive=${activeStudent.regionActive}, collegeRegionActive=${activeStudent.collegeRegionActive}; continuing anyway"
                )
            }

            var isCollege = !schoolRegionActive && collegeRegionActive
            val rawStudentRegion = (if (isCollege) activeStudent.collegeRegion else activeStudent.region)
                ?.takeIf { it.isNotBlank() }
            var regionCode = rawStudentRegion
                ?: ru.mesh.expressive.data.remote.RegionRegistry.currentRegion.rgn.toString()

            var mdmId = if (isCollege) activeStudent.mdmUniversalId else activeStudent.mdmId
            var welcomeNotFound = false

            if (_epguRegions.value.isEmpty() || mdmId.isNullOrBlank()) {
                runCatching {
                    val rResp = executeGosuslugiWithRefresh { gosuslugiApi.getRegions() }
                    if (rResp.isSuccessful && !rResp.body().isNullOrEmpty()) {
                        _epguRegions.value = rResp.body().orEmpty()
                    }
                }
            }

            // Welcome вызывается только если mdm_id / mdm_universal_id ещё не привязан, с поллингом HTTP 202
            if (mdmId.isNullOrBlank()) {
                val currentRegionCfg = ru.mesh.expressive.data.remote.RegionRegistry.currentRegion
                val matchedRegion = findMatchingEpguRegion(
                    regions = _epguRegions.value,
                    rawRegion = rawStudentRegion,
                    rgn = currentRegionCfg.rgn,
                    regionName = currentRegionCfg.name
                )
                val detectedCode = if (matchedRegion == null && rawStudentRegion == null) {
                    runCatching {
                        executeGosuslugiWithRefresh { gosuslugiApi.detectRegion() }.body()?.code?.takeIf { it.isNotBlank() }
                    }.getOrNull()
                } else null

                val schoolCandidates = buildEpguWelcomeRegionCandidates(
                    rawRegion = rawStudentRegion,
                    matchedRegion = matchedRegion,
                    rgn = currentRegionCfg.rgn,
                    detectedCode = detectedCode
                )
                if (schoolCandidates.isNotEmpty()) {
                    regionCode = schoolCandidates.first()
                }

                var lastWelcomeHttpCode = 0
                for (candidateRegion in schoolCandidates) {
                    val welcomeResult = runEpguWelcomeWithPolling(
                        studentId = studentId,
                        regionCode = candidateRegion,
                        studentType = if (isCollege) "college" else "school"
                    )
                    lastWelcomeHttpCode = welcomeResult.httpCode
                    if (welcomeResult.mdmId != null || welcomeResult.httpCode == 200) {
                        mdmId = welcomeResult.mdmId
                        regionCode = candidateRegion
                        break
                    }
                    if (welcomeResult.httpCode != 404) {
                        regionCode = candidateRegion
                        break
                    }
                }

                if (mdmId.isNullOrBlank() && lastWelcomeHttpCode == 404 && !isCollege &&
                    (!activeStudent.collegeRegion.isNullOrBlank() || matchedRegion?.collegeEnabled == true)
                ) {
                    val collegeCandidates = buildEpguWelcomeRegionCandidates(
                        rawRegion = activeStudent.collegeRegion?.takeIf { it.isNotBlank() } ?: rawStudentRegion,
                        matchedRegion = matchedRegion,
                        rgn = currentRegionCfg.rgn,
                        detectedCode = detectedCode
                    )
                    for (collegeCandidate in collegeCandidates) {
                        val collegeWelcome = runEpguWelcomeWithPolling(
                            studentId = studentId,
                            regionCode = collegeCandidate,
                            studentType = "college"
                        )
                        if (collegeWelcome.httpCode == 200 || !collegeWelcome.mdmId.isNullOrBlank()) {
                            isCollege = true
                            mdmId = collegeWelcome.mdmId
                            regionCode = collegeCandidate
                            break
                        }
                        if (collegeWelcome.httpCode == 404) {
                            welcomeNotFound = true
                        } else {
                            welcomeNotFound = false
                            break
                        }
                    }
                    if (mdmId.isNullOrBlank()) {
                        ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                            "EPGU_SYNC",
                            "welcome fallback college failed for candidates=$collegeCandidates, trying datamart anyway"
                        )
                    }
                } else if (mdmId.isNullOrBlank() && lastWelcomeHttpCode != 200) {
                    if (lastWelcomeHttpCode == 404) welcomeNotFound = true
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "welcome returned HTTP $lastWelcomeHttpCode for candidates=$schoolCandidates, trying datamart anyway"
                    )
                }
            }

            sessionManager.epguIsCollege = isCollege
            if (!mdmId.isNullOrBlank()) {
                sessionManager.epguMdmId = mdmId
            }

            val avatarUrl = runCatching {
                val oid = sessionManager.epguUserId?.takeIf { it.isNotBlank() } ?: activeStudent.studentOid
                if (!oid.isNullOrBlank()) {
                    val avResp = esiaProfileApi.getAvatarUrl(oid)
                    val rel = avResp.body()?.url?.takeIf { it.isNotBlank() }
                    rel?.let { "https://esia.gosuslugi.ru/useravatar$it" }
                } else null
            }.getOrNull()

            val today = java.time.LocalDate.now()
            val tomorrow = today.plusDays(1)
            val isoFmt = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE
            val todayStr = today.format(isoFmt)
            val tomorrowStr = tomorrow.format(isoFmt)

            val academicYearStart = java.time.LocalDate.of(
                if (today.monthValue >= 9) today.year else today.year - 1,
                9,
                1
            )
            val currentYear = runCatching {
                executeGosuslugiWithRefresh { gosuslugiApi.getCurrentYear() }.body()?.currentYear
            }.getOrNull() ?: academicYearStart.year
            val yearIntervalId = currentYear.toString()

            val rangeStart = today.minusDays(14)
            val rangeEnd = today.plusDays(14)
            val weekIntervalIds = ru.mesh.expressive.data.remote.GosuslugiIntervalHelper
                .intervalIdsForRange(rangeStart, rangeEnd)
            val marksIntervalIds = ru.mesh.expressive.data.remote.GosuslugiIntervalHelper
                .intervalIdsForRange(academicYearStart, today)

            val classesObjType = if (isCollege) "student_classes_college" else "student_classes"
            val lessonsObjType = if (isCollege) "student_lessons_college" else "student_lessons"
            val hwObjType = if (isCollege) "student_homeworks_materials_college" else "student_homeworks_materials"
            val marksObjType = if (isCollege) "student_marks_college" else "student_marks"
            val eventsObjType = if (isCollege) "student_events_college" else "student_events"

            val coreRequests = buildList {
                add(ru.mesh.expressive.data.remote.EpguDatamartRequest(classesObjType, studentId, yearIntervalId))
                if (!isCollege) {
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest("student_pmarks", studentId, yearIntervalId))
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest("student_ymarks", studentId, yearIntervalId))
                }
                for (wId in weekIntervalIds) {
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(lessonsObjType, studentId, wId))
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(hwObjType, studentId, wId))
                }
                for (mId in marksIntervalIds) {
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(marksObjType, studentId, mId))
                }
            }
            val currentWeekIntervalId = ru.mesh.expressive.data.remote.GosuslugiIntervalHelper.intervalIdForDate(today)
            val optionalRequests = buildList {
                if (!isCollege) {
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest("student_statsubject", studentId, currentWeekIntervalId))
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest("school_teaching_staff", studentId, yearIntervalId))
                }
                add(ru.mesh.expressive.data.remote.EpguDatamartRequest("student_menu", studentId, currentWeekIntervalId))
                for (wId in weekIntervalIds) {
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(eventsObjType, studentId, wId))
                }
            }

            val dmList = mutableListOf<ru.mesh.expressive.data.remote.EpguDatamartResponse>()
            var lastCoreError: String? = null
            for (chunk in coreRequests.chunked(25)) {
                val dmResp = fetchDatamartChunkWithPolling(chunk)
                if (!dmResp.isSuccessful) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "fetchDatamart core failed: HTTP ${dmResp.code()}"
                    )
                    if (dmResp.code() == 401) {
                        notifyUnauthorized()
                        return@withContext
                    }
                    lastCoreError = "Ошибка витрины данных ЕПГУ: HTTP ${dmResp.code()}"
                } else if (dmResp.code() == 202) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "fetchDatamart core polling timed out on HTTP 202 for chunk(${chunk.size})"
                    )
                    lastCoreError = "Витрина данных ЕПГУ не ответила вовремя (202)"
                } else {
                    dmList.addAll(dmResp.body().orEmpty())
                }
            }
            if (dmList.isEmpty() && lastCoreError != null) {
                if (forceRoleOverride == null && detectedRole == "STUDENT" && welcomeNotFound &&
                    cachedAltStudents.orEmpty().any { it.disabled != true }
                ) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "STUDENT welcome 404 with non-empty PARENT list -> retrying as PARENT"
                    )
                    sessionManager.selectedChildId = null
                    sessionManager.epguStudentId = null
                    return@withContext fetchGosuslugiRemoteDataInternal(forceRoleOverride = "PARENT")
                }
                _epguSyncError.value = if (welcomeNotFound) {
                    "Ученик не найден в витрине Госуслуг (регион $regionCode). Проверьте привязку дневника на gosuslugi.ru"
                } else {
                    lastCoreError
                }
                return@withContext
            }

            for (chunk in optionalRequests.chunked(25)) {
                val dmResp = fetchDatamartChunkWithPolling(chunk)
                if (!dmResp.isSuccessful) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "fetchDatamart optional failed: HTTP ${dmResp.code()}"
                    )
                } else if (dmResp.code() == 202) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "fetchDatamart optional polling timed out on HTTP 202 for chunk(${chunk.size})"
                    )
                } else {
                    dmList.addAll(dmResp.body().orEmpty())
                }
            }

            if (dmList.isEmpty()) {
                _epguSyncError.value = if (welcomeNotFound) {
                    "Ученик не найден в витрине Госуслуг (регион $regionCode). Проверьте привязку дневника на gosuslugi.ru"
                } else {
                    "Витрина данных ЕПГУ вернула пустой ответ"
                }
                return@withContext
            }

            val validDmResponses = dmList.filter { !it.dataStatus.equals("error", ignoreCase = true) }
            if (validDmResponses.isEmpty()) {
                if (forceRoleOverride == null && detectedRole == "STUDENT" &&
                    cachedAltStudents.orEmpty().any { it.disabled != true }
                ) {
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "EPGU_SYNC",
                        "STUDENT returned ${dmList.size} datamart errors with non-empty PARENT list -> retrying as PARENT"
                    )
                    sessionManager.selectedChildId = null
                    sessionManager.epguStudentId = null
                    return@withContext fetchGosuslugiRemoteDataInternal(forceRoleOverride = "PARENT")
                }
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "EPGU_SYNC",
                    "All ${dmList.size} datamart responses returned error status (region=$regionCode, welcomeNotFound=$welcomeNotFound)"
                )
                _epguSyncError.value = if (welcomeNotFound) {
                    "Ученик не найден в витрине Госуслуг (регион $regionCode). Проверьте привязку дневника на gosuslugi.ru"
                } else {
                    "Витрина данных ЕПГУ вернула ошибку для всех запросов (регион $regionCode)"
                }
                return@withContext
            }

            val hasClasses = validDmResponses.any { it.objType == classesObjType }
            val hasLessons = validDmResponses.any { it.objType == lessonsObjType }
            val hasMarks = validDmResponses.any { it.objType == marksObjType }
            val hasHomeworks = validDmResponses.any { it.objType == hwObjType }

            val classes = GosuslugiMapper.extractItems(dmList, classesObjType, ru.mesh.expressive.data.remote.EpguClassDto::class.java)
            val lessons = if (isCollege) {
                GosuslugiMapper.convertCollegeLessons(
                    GosuslugiMapper.extractItems(dmList, lessonsObjType, ru.mesh.expressive.data.remote.EpguCollegeLessonDto::class.java)
                )
            } else {
                GosuslugiMapper.extractItems(dmList, lessonsObjType, ru.mesh.expressive.data.remote.EpguLessonDto::class.java)
            }
            val marks = if (isCollege) {
                GosuslugiMapper.convertCollegeMarks(
                    GosuslugiMapper.extractItems(dmList, marksObjType, ru.mesh.expressive.data.remote.EpguCollegeMarkDto::class.java)
                )
            } else {
                GosuslugiMapper.extractItems(dmList, marksObjType, ru.mesh.expressive.data.remote.EpguMarkDto::class.java)
            }
            val periodMarks = GosuslugiMapper.extractItems(dmList, "student_pmarks", ru.mesh.expressive.data.remote.EpguPeriodMarkDto::class.java)
            val yearMarks = GosuslugiMapper.extractItems(dmList, "student_ymarks", ru.mesh.expressive.data.remote.EpguYearMarkDto::class.java)
            val statSubjects = if (!isCollege) {
                GosuslugiMapper.extractItems(dmList, "student_statsubject", ru.mesh.expressive.data.remote.EpguStatSubjectDto::class.java)
            } else emptyList()
            val homeworks = if (isCollege) {
                GosuslugiMapper.convertCollegeHomeworks(
                    GosuslugiMapper.extractItems(dmList, hwObjType, ru.mesh.expressive.data.remote.EpguCollegeHomeworkDto::class.java)
                )
            } else {
                GosuslugiMapper.extractItems(dmList, hwObjType, ru.mesh.expressive.data.remote.EpguHomeworkDto::class.java)
            }
            val teachingStaff = GosuslugiMapper.extractItems(dmList, "school_teaching_staff", ru.mesh.expressive.data.remote.EpguTeachingStaffDto::class.java)
            val staffTeacherMap = GosuslugiMapper.buildTeacherMapFromStaff(teachingStaff)

            val summaries = if (hasMarks || periodMarks.isNotEmpty() || yearMarks.isNotEmpty() || statSubjects.isNotEmpty()) {
                GosuslugiMapper.mapSubjectSummaries(
                    marks = marks,
                    periodMarks = periodMarks,
                    yearMarks = yearMarks,
                    lessons = lessons,
                    staffTeachers = staffTeacherMap,
                    statSubjects = statSubjects,
                    targetStudentId = studentId
                )
            } else emptyList()

            val sampleMark = marks.firstOrNull()
            val dmMarksInfo = dmList.filter { it.objType == marksObjType }
                .joinToString(",") { "${it.intervalId}:${it.dataStatus}:${it.data?.size ?: 0}" }
            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                "EPGU_MARKS",
                "raw=${marks.size}, pMarks=${periodMarks.size}, sum=${summaries.size}, mapped=${summaries.sumOf { it.marks.size }}, dm=[$dmMarksInfo]" +
                    if (sampleMark != null) {
                        ", sample(subj=${sampleMark.subjectName}, date=${sampleMark.markDate}, pid=${sampleMark.periodId}, lid=${sampleMark.lessonId}, v1=${sampleMark.markValue1}, tests=${sampleMark.studentsTest?.size ?: 0}, sidOk=${sampleMark.studentId.isNullOrBlank() || sampleMark.studentId.equals(studentId, ignoreCase = true)})"
                    } else ""
            )

            val validAvgs = summaries.map { it.averageMark }.filter { it > 0.0 }
            val overallGpa = if (validAvgs.isNotEmpty()) validAvgs.average() else _studentProfile.value.gpa

            if (hasClasses || _studentProfile.value.id.isBlank()) {
                val profileObj = GosuslugiMapper.mapStudentProfile(
                    student = activeStudent,
                    classes = classes,
                    gpa = overallGpa,
                    avatarUrl = avatarUrl,
                    isCollege = isCollege
                )
                _studentProfile.value = profileObj
                sessionManager.cachedProfile = profileObj
            }

            if (hasLessons || lessons.isNotEmpty()) {
                val mappedLessons = GosuslugiMapper.mapLessons(lessons, marks, homeworks)
                val weekMap = mappedLessons.groupBy { it.date }.toMutableMap()
                var cursor = rangeStart
                while (!cursor.isAfter(rangeEnd)) {
                    val dStr = cursor.format(isoFmt)
                    if (!weekMap.containsKey(dStr)) {
                        weekMap[dStr] = emptyList()
                    }
                    cursor = cursor.plusDays(1)
                }
                _weekSchedule.value = weekMap
                sessionManager.cachedWeekSchedule = weekMap

                _scheduleToday.value = weekMap[todayStr].orEmpty()
                _scheduleTomorrow.value = weekMap[tomorrowStr].orEmpty()
                sessionManager.cachedScheduleToday = _scheduleToday.value
                sessionManager.cachedScheduleTomorrow = _scheduleTomorrow.value

                val attendanceSummary = GosuslugiMapper.mapAttendance(lessons)
                _attendance.value = attendanceSummary
                sessionManager.cachedAttendance = attendanceSummary
            }

            if (hasHomeworks || homeworks.isNotEmpty()) {
                val mappedHw = GosuslugiMapper.mapHomeworks(homeworks)
                _homeworkList.value = mappedHw
                sessionManager.cachedHomeworkList = mappedHw
            }

            if (hasMarks || summaries.isNotEmpty()) {
                _subjectSummaries.value = summaries
                sessionManager.cachedSubjectSummaries = summaries
            }

            // Загрузка достижений ДСП (ГТО, волонтёрство, олимпиады)
            runCatching {
                val dspReq = listOf(
                    ru.mesh.expressive.data.remote.EpguDatamartRequest("gto", studentId, null),
                    ru.mesh.expressive.data.remote.EpguDatamartRequest("volunteer_activity", studentId, null),
                    ru.mesh.expressive.data.remote.EpguDatamartRequest("olympiads_information", studentId, null)
                )
                val dspResp = executeGosuslugiWithRefresh { gosuslugiApi.fetchDspAchievements(dspReq) }
                if (dspResp.isSuccessful) {
                    val dspBody = dspResp.body().orEmpty()
                    val gto = GosuslugiMapper.extractItems(dspBody, "gto", ru.mesh.expressive.data.remote.EpguGtoDto::class.java)
                    val vol = GosuslugiMapper.extractItems(dspBody, "volunteer_activity", ru.mesh.expressive.data.remote.EpguVolunteerDto::class.java)
                    val oly = GosuslugiMapper.extractItems(dspBody, "olympiads_information", ru.mesh.expressive.data.remote.EpguOlympiadDto::class.java)
                    val achievements = GosuslugiMapper.mapDspAchievements(gto, vol, oly)
                    _portfolioAchievements.value = achievements
                    sessionManager.cachedPortfolioAchievements = achievements
                }
            }

            val mappedCorePeriods = GosuslugiMapper.mapCorePeriods(classes)
            if (mappedCorePeriods.isNotEmpty()) {
                _corePeriods.value = mappedCorePeriods
                sessionManager.cachedCorePeriods = mappedCorePeriods
            }

            val periodSchedule = GosuslugiMapper.mapPeriodSchedule(
                classes = classes,
                startDate = rangeStart.format(isoFmt),
                endDate = rangeEnd.format(isoFmt)
            )
            if (periodSchedule.isNotEmpty()) {
                _periodsSchedules.value = periodSchedule
                sessionManager.cachedPeriodsSchedules = periodSchedule
                val vacs = calculateVacationPeriods(periodSchedule)
                _vacationPeriods.value = vacs
                _upcomingVacation.value = vacs.find { it.isCurrent || it.isUpcoming }
            }

            _isOffline.value = false
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                "EPGU_SYNC",
                "Throwable: ${t.javaClass.simpleName}: ${t.message}"
            )
            val isNetError = t is java.net.ConnectException ||
                t is java.net.SocketTimeoutException ||
                t is java.net.UnknownHostException
            _epguSyncError.value = if (isNetError) {
                "Нет связи с gosuslugi.ru. При включённом VPN добавьте приложение в исключения"
            } else {
                "Ошибка загрузки ЕПГУ: ${t.message ?: t.javaClass.simpleName}"
            }
            _isOffline.value = shouldMarkOffline(t)
        }
    }

    private suspend fun fetchDatamartChunkWithPolling(
        chunk: List<ru.mesh.expressive.data.remote.EpguDatamartRequest>
    ): retrofit2.Response<List<ru.mesh.expressive.data.remote.EpguDatamartResponse>> {
        var lastResp = executeGosuslugiWithRefresh { gosuslugiApi.fetchDatamart(chunk) }
        var attempt = 0
        while (lastResp.code() == 202 && attempt < 19) {
            attempt++
            kotlinx.coroutines.delay(3000L)
            lastResp = executeGosuslugiWithRefresh { gosuslugiApi.fetchDatamart(chunk) }
        }
        return lastResp
    }

    internal data class EpguWelcomeResult(val httpCode: Int, val mdmId: String?)

    private fun findMatchingEpguRegion(
        regions: List<ru.mesh.expressive.data.remote.EpguRegionModelDto>,
        rawRegion: String?,
        rgn: Int,
        regionName: String
    ): ru.mesh.expressive.data.remote.EpguRegionModelDto? {
        if (regions.isEmpty()) return null
        if (!rawRegion.isNullOrBlank()) {
            regions.firstOrNull {
                it.regionCode.equals(rawRegion, ignoreCase = true) ||
                    it.mdmCode.equals(rawRegion, ignoreCase = true)
            }?.let { return it }
        }
        if (rgn > 0 && rgn != ru.mesh.expressive.data.remote.RegionRegistry.REGION_GOSUSLUGI_RF) {
            // Ищем по названию ПЕРЕД числовым rgn: в v1/regions используется ОКАТО, а rgn — код ГИБДД
            // (напр. Саратов rgn=64, ОКАТО=63..., тогда как 64... — это Сахалин; Липецк rgn=48, ОКАТО=42...).
            val cleanTargetName = regionName.substringBefore('(').trim()
            if (cleanTargetName.isNotBlank()) {
                regions.firstOrNull { region ->
                    val name = region.regionName.orEmpty().trim()
                    name.equals(cleanTargetName, ignoreCase = true) ||
                        name.equals(regionName, ignoreCase = true) ||
                        (name.length >= 4 && cleanTargetName.contains(name, ignoreCase = true)) ||
                        (cleanTargetName.length >= 4 && name.contains(cleanTargetName, ignoreCase = true))
                }?.let { return it }
            }
            val rgnStr = rgn.toString()
            val rgnPadded = rgnStr.padStart(2, '0')
            regions.firstOrNull { region ->
                val code = region.regionCode.orEmpty().trim()
                val mdm = region.mdmCode.orEmpty().trim()
                code == rgnStr || code == rgnPadded || mdm == rgnStr || mdm == rgnPadded
            }?.let { return it }
        }
        return null
    }

    internal fun buildEpguWelcomeRegionCandidates(
        rawRegion: String?,
        matchedRegion: ru.mesh.expressive.data.remote.EpguRegionModelDto?,
        rgn: Int,
        detectedCode: String?
    ): List<String> {
        val result = LinkedHashSet<String>()
        rawRegion?.trim()?.takeIf { it.isNotBlank() }?.let { result.add(it) }
        matchedRegion?.regionCode?.trim()?.takeIf { it.isNotBlank() }?.let { result.add(it) }
        matchedRegion?.mdmCode?.trim()?.takeIf { it.isNotBlank() }?.let { result.add(it) }
        detectedCode?.trim()?.takeIf { it.isNotBlank() }?.let { result.add(it) }
        if (result.isEmpty() && rgn > 0 && rgn != ru.mesh.expressive.data.remote.RegionRegistry.REGION_GOSUSLUGI_RF) {
            result.add(rgn.toString())
        }
        return result.toList()
    }

    internal suspend fun runEpguWelcomeWithPolling(
        studentId: String,
        regionCode: String,
        studentType: String
    ): EpguWelcomeResult {
        var lastCode = 0
        repeat(20) { attempt ->
            val resp = try {
                executeGosuslugiWithRefresh {
                    gosuslugiApi.sendWelcome(
                        ru.mesh.expressive.data.remote.EpguWelcomeRequest(
                            studentId = studentId,
                            region = regionCode,
                            studentType = studentType
                        )
                    )
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                    "EPGU_HTTP",
                    "POST /api/myschool/v1/datamart/welcome failed (region=$regionCode): ${t.javaClass.simpleName}: ${t.message}"
                )
                return EpguWelcomeResult(lastCode, null)
            }

            lastCode = resp.code()
            val body = runCatching { resp.body() }.getOrNull()
            val extractedMdm = if (studentType == "college") {
                body?.mdmUniversalId?.takeIf { it.isNotBlank() } ?: body?.mdmId?.takeIf { it.isNotBlank() }
            } else {
                body?.mdmId?.takeIf { it.isNotBlank() } ?: body?.mdmUniversalId?.takeIf { it.isNotBlank() }
            }

            if (lastCode == 200 || extractedMdm != null) {
                return EpguWelcomeResult(lastCode, extractedMdm)
            }
            if (lastCode != 202) {
                return EpguWelcomeResult(lastCode, null)
            }
            if (attempt < 19) {
                kotlinx.coroutines.delay(3000L)
            }
        }
        return EpguWelcomeResult(lastCode, null)
    }

    suspend fun loadScheduleForDateRange(beginDate: String, endDate: String): Boolean = withContext(Dispatchers.IO) {
        if (ru.mesh.expressive.data.remote.RegionRegistry.currentRegion.isGosuslugiProvider) {
            return@withContext loadGosuslugiScheduleForDateRange(beginDate, endDate)
        }
        try {
            val rawToken = sessionManager.authToken ?: return@withContext false
            val cleanRaw = rawToken.removePrefix("Bearer ").trim()
            val bearerToken = if (rawToken.startsWith("Bearer ")) rawToken else "Bearer $rawToken"
            val activeGuid = _studentProfile.value.contingentGuid
            val dynamicProfileId = sessionManager.profileId.toLongOrNull() ?: 0L
            val dynamicStudentId = sessionManager.studentId
            val isCollege = RegionRegistry.currentRegion.isCollege

            if (activeGuid.isBlank() && !isCollege) return@withContext false

            val evResp = if (activeGuid.isNotBlank()) {
                runCatching {
                    MeshNetworkClient.eventCalendarApi.getEvents(
                        token = bearerToken,
                        profileId = dynamicProfileId,
                        personIds = activeGuid,
                        beginDate = beginDate,
                        endDate = endDate
                    )
                }.getOrNull()
            } else null

            if (evResp != null && evResp.isSuccessful && evResp.body()?.response != null) {
                val eventsList = evResp.body()!!.response.orEmpty()
                val eventMap = mutableMapOf<String, MutableList<LessonScheduleItem>>()

                eventsList.sortedBy { it.startAt }.forEach { ev ->
                    val startIso = ev.startAt ?: ""
                    val dateKey = if (startIso.length >= 10) startIso.substring(0, 10) else beginDate
                    val startTime = if (startIso.length >= 16) startIso.substring(11, 16) else ""
                    val finishIso = ev.finishAt ?: ""
                    val endTime = if (finishIso.length >= 16) finishIso.substring(11, 16) else ""

                    val roomFormatted = when {
                        !ev.roomNumber.isNullOrBlank() -> "Каб. ${ev.roomNumber}"
                        !ev.roomName.isNullOrBlank() -> "Каб. ${ev.roomName}"
                        ev.lessonType.equals("ELECTRONIC", ignoreCase = true) -> ""
                        else -> "Кабинет"
                    }

                    val teacherObj = ev.teacher ?: ev.author
                    val teacherFormatted = if (teacherObj != null) {
                        val f = teacherObj.firstName?.firstOrNull()?.let { "$it." } ?: ""
                        val m = teacherObj.middleName?.firstOrNull()?.let { "$it." } ?: ""
                        "${teacherObj.lastName ?: ""} $f$m".trim()
                    } else "Учитель"

                    val hwDesc = ev.homework?.descriptions?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.joinToString("; ")?.ifBlank { null }
                    val mappedMarks = mapEventMarks(ev, dateKey)
                    val firstMark = ev.marks?.firstOrNull()
                    val rawMarkStr = firstMark?.value?.trim()
                    val isPt = firstMark?.isPoint == true || rawMarkStr?.endsWith(".") == true || rawMarkStr == "."
                    val markVal = rawMarkStr?.removeSuffix(".")?.removeSuffix("*")?.trim()?.toIntOrNull()
                    val markW = firstMark?.weight ?: 1.0

                    val currentDayLessons = eventMap.getOrPut(dateKey) { mutableListOf() }
                    val lessonNum = currentDayLessons.size + 1

                    val eventMatCount = (ev.homework?.materials?.let { (it.countHomework ?: 0) + (it.countLearn ?: 0) + (it.countExecute ?: 0) } ?: 0) +
                        (ev.materials?.let { (it.countHomework ?: 0) + (it.countLearn ?: 0) + (it.countExecute ?: 0) } ?: 0)

                    val lessonItem = LessonScheduleItem(
                        id = ev.id?.toString() ?: "ev_${lessonNum}_$dateKey",
                        subject = ev.subjectName ?: "Урок",
                        subjectId = ev.subjectId ?: 0L,
                        date = dateKey,
                        lessonNumber = lessonNum,
                        startTime = startTime,
                        endTime = endTime,
                        room = roomFormatted,
                        teacherName = if (teacherFormatted.isNotBlank()) teacherFormatted else "Учитель",
                        isOngoing = false,
                        isCanceled = ev.cancelled == true,
                        isReplaced = ev.replaced == true || ev.isReplacedField == true || !ev.replacementGroupsIds.isNullOrEmpty(),
                        attendanceStatus = if (ev.isMissedLesson == true) AttendanceType.ABSENT_UNEXCUSED else AttendanceType.PRESENT,
                        mark = markVal,
                        rawMark = rawMarkStr,
                        isPoint = isPt,
                        pointDate = firstMark?.pointDate,
                        markId = firstMark?.id,
                        markWeight = markW,
                        markComment = firstMark?.comment,
                        marks = mappedMarks,
                        homework = hwDesc,
                        topic = ev.lessonTheme ?: ev.title,
                        isControlWork = ev.courseLessonType == "THEMATIC_TEST" ||
                            ev.courseLessonType == "MODULE_TEST" ||
                            ev.lessonForm?.name?.contains("контрольн", ignoreCase = true) == true,
                        lessonFormName = ev.lessonForm?.name,
                        materialsCount = eventMatCount,
                        source = ev.source,
                        lessonType = ev.lessonType
                    )
                    currentDayLessons.add(lessonItem)
                }

                val updated = _weekSchedule.value.toMutableMap()
                try {
                    val sdfDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                    val curD = sdfDate.parse(beginDate)
                    val endD = sdfDate.parse(endDate)
                    if (curD != null && endD != null) {
                        val walkCal = java.util.Calendar.getInstance().apply { time = curD }
                        while (!walkCal.time.after(endD)) {
                            val dStr = sdfDate.format(walkCal.time)
                            if (!eventMap.containsKey(dStr) && !updated.containsKey(dStr)) {
                                updated[dStr] = emptyList()
                            }
                            walkCal.add(java.util.Calendar.DAY_OF_MONTH, 1)
                        }
                    }
                } catch (_: Exception) {}

                // Не теряем уже загруженные ФИО/замены/отмены при листании недель.
                val existingById = _weekSchedule.value.values.flatten().associateBy { it.id }
                updated.putAll(
                    mergeScheduleMeta(eventMap, existingById) { date ->
                        webScheduleCache[date]?.lessons.orEmpty()
                    }
                )
                _weekSchedule.value = updated
                sessionManager.cachedWeekSchedule = updated
                return@withContext true
            }

            if (isCollege && dynamicStudentId > 0L) {
                val startD = java.time.LocalDate.parse(beginDate)
                val endD = java.time.LocalDate.parse(endDate)
                val rangeDates = buildList {
                    var d = startD
                    while (!d.isAfter(endD)) {
                        add(d.toString())
                        d = d.plusDays(1)
                    }
                }
                val todayStr = java.time.LocalDate.now().toString()
                val tomorrowStr = java.time.LocalDate.now().plusDays(1).toString()
                val schResp = runCatching {
                    MeshNetworkClient.familyMobileApi.getScheduleShort(
                        token = bearerToken,
                        profileId = dynamicProfileId,
                        subsystem = RegionRegistry.currentRegion.mesSubsystem,
                        studentId = dynamicStudentId,
                        dates = rangeDates.joinToString(","),
                        skipUnauthNotify = "1"
                    )
                }.getOrNull()
                val fallbackMap = if (schResp?.isSuccessful == true && schResp.body()?.isJsonObject == true) {
                    parseScheduleShortIntoMap(schResp.body(), todayStr, tomorrowStr)
                } else {
                    fetchWebScheduleAsEventMap(
                        dates = rangeDates,
                        rawToken = cleanRaw,
                        bearerToken = bearerToken,
                        profileId = dynamicProfileId,
                        studentId = dynamicStudentId
                    )
                }
                if (fallbackMap.isNotEmpty()) {
                    val updated = _weekSchedule.value.toMutableMap()
                    rangeDates.forEach { dStr ->
                        if (!fallbackMap.containsKey(dStr) && !updated.containsKey(dStr)) {
                            updated[dStr] = emptyList()
                        }
                    }
                    updated.putAll(fallbackMap)
                    _weekSchedule.value = updated
                    sessionManager.cachedWeekSchedule = updated
                    return@withContext true
                }
            }
        } catch (_: Exception) {}
        false
    }

    private suspend fun loadGosuslugiScheduleForDateRange(beginDate: String, endDate: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val studentId = sessionManager.epguStudentId?.takeIf { it.isNotBlank() }
                ?: _studentProfile.value.id.takeIf { it.isNotBlank() }
                ?: run {
                    val primaryRole = sessionManager.epguRole?.takeIf { it == "STUDENT" || it == "PARENT" } ?: "STUDENT"
                    val sResp = executeGosuslugiWithRefresh { gosuslugiApi.getStudents(primaryRole) }
                    val primaryList = sResp.body().orEmpty()
                    val resolvedList = if (ru.mesh.expressive.data.remote.EpguStudentSelector.shouldProbeAlternateRole(
                            primaryRole = primaryRole,
                            primarySuccess = sResp.isSuccessful,
                            primaryList = primaryList,
                            hadSavedRole = sessionManager.epguRole
                        )
                    ) {
                        val fallbackRole = if (primaryRole == "STUDENT") "PARENT" else "STUDENT"
                        val altResp = executeGosuslugiWithRefresh { gosuslugiApi.getStudents(fallbackRole) }
                        val altList = altResp.body().orEmpty()
                        if (ru.mesh.expressive.data.remote.EpguStudentSelector.shouldSwitchToAlternateRole(
                                primaryRole = primaryRole,
                                primarySuccess = sResp.isSuccessful,
                                primaryList = primaryList,
                                altSuccess = altResp.isSuccessful,
                                altList = altList
                            )
                        ) {
                            sessionManager.epguRole = fallbackRole
                            altList
                        } else {
                            primaryList
                        }
                    } else {
                        primaryList
                    }
                    pickBestEpguStudent(resolvedList, sessionManager.selectedChildId)?.studentId
                        ?.also { sessionManager.epguStudentId = it }
                }
                ?: return@withContext false

            val startLocal = runCatching { java.time.LocalDate.parse(beginDate.take(10)) }.getOrNull()
                ?: return@withContext false
            val endLocal = runCatching { java.time.LocalDate.parse(endDate.take(10)) }.getOrNull()
                ?: return@withContext false

            val intervalIds = ru.mesh.expressive.data.remote.GosuslugiIntervalHelper
                .intervalIdsForRange(startLocal, endLocal)
            val isCollege = sessionManager.epguIsCollege
            val lessonsObjType = if (isCollege) "student_lessons_college" else "student_lessons"
            val marksObjType = if (isCollege) "student_marks_college" else "student_marks"
            val hwObjType = if (isCollege) "student_homeworks_materials_college" else "student_homeworks_materials"

            val requests = buildList {
                for (wId in intervalIds) {
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(lessonsObjType, studentId, wId))
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(marksObjType, studentId, wId))
                    add(ru.mesh.expressive.data.remote.EpguDatamartRequest(hwObjType, studentId, wId))
                }
            }

            val dmList = mutableListOf<ru.mesh.expressive.data.remote.EpguDatamartResponse>()
            for (chunk in requests.chunked(25)) {
                val dmResp = fetchDatamartChunkWithPolling(chunk)
                if (dmResp.isSuccessful && dmResp.code() != 202) {
                    dmList.addAll(dmResp.body().orEmpty())
                }
            }
            if (dmList.isEmpty()) return@withContext false
            val lessons = if (isCollege) {
                GosuslugiMapper.convertCollegeLessons(
                    GosuslugiMapper.extractItems(dmList, lessonsObjType, ru.mesh.expressive.data.remote.EpguCollegeLessonDto::class.java)
                )
            } else {
                GosuslugiMapper.extractItems(dmList, lessonsObjType, ru.mesh.expressive.data.remote.EpguLessonDto::class.java)
            }
            val marks = if (isCollege) {
                GosuslugiMapper.convertCollegeMarks(
                    GosuslugiMapper.extractItems(dmList, marksObjType, ru.mesh.expressive.data.remote.EpguCollegeMarkDto::class.java)
                )
            } else {
                GosuslugiMapper.extractItems(dmList, marksObjType, ru.mesh.expressive.data.remote.EpguMarkDto::class.java)
            }
            val homeworks = if (isCollege) {
                GosuslugiMapper.convertCollegeHomeworks(
                    GosuslugiMapper.extractItems(dmList, hwObjType, ru.mesh.expressive.data.remote.EpguCollegeHomeworkDto::class.java)
                )
            } else {
                GosuslugiMapper.extractItems(dmList, hwObjType, ru.mesh.expressive.data.remote.EpguHomeworkDto::class.java)
            }

            val mapped = GosuslugiMapper.mapLessons(lessons, marks, homeworks)
            val eventMap = mapped.groupBy { it.date }

            val updated = _weekSchedule.value.toMutableMap()
            val isoFmt = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE
            var cursor = startLocal
            while (!cursor.isAfter(endLocal)) {
                val dStr = cursor.format(isoFmt)
                if (!eventMap.containsKey(dStr) && !updated.containsKey(dStr)) {
                    updated[dStr] = emptyList()
                }
                cursor = cursor.plusDays(1)
            }
            updated.putAll(eventMap)
            _weekSchedule.value = updated
            sessionManager.cachedWeekSchedule = updated
            return@withContext true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun selectChild(childId: String) {
        if (childId.isBlank()) return
        val currentChildren = _childrenList.value
        val selected = currentChildren.firstOrNull { it.id == childId }
        sessionManager.selectedChildId = childId
        if (RegionRegistry.currentRegion.isGosuslugiProvider) {
            sessionManager.epguStudentId = childId
            sessionManager.epguMdmId = null
        } else {
            val numericId = childId.toLongOrNull() ?: 0L
            if (numericId > 0L) {
                sessionManager.studentId = numericId
                sessionManager.personId = numericId
            }
        }
        val savedChildren = _childrenList.value
        val savedParentFlag = _isParentAccount.value
        sessionManager.clearCache()
        sessionManager.cachedChildrenList = savedChildren
        sessionManager.isParentAccount = savedParentFlag
        if (selected != null) {
            _studentProfile.value = _studentProfile.value.copy(
                id = selected.id,
                firstName = selected.firstName,
                lastName = selected.lastName,
                middleName = selected.middleName,
                className = selected.className,
                schoolName = selected.schoolName
            )
        }
        _weekSchedule.value = emptyMap()
        _homeworkList.value = emptyList()
        _subjectSummaries.value = emptyList()
        fetchRemoteData()
    }

    fun logout() {
        _childrenList.value = emptyList()
        _isParentAccount.value = false
        ru.mesh.expressive.data.remote.GosuslugiApiClient.clearCookies()
        sessionManager.logout()
        _corePeriods.value = emptyList()
        _epguRegions.value = emptyList()
        _epguSyncError.value = null
        _workbookState.value = WorkbookUiState()
        _cachedLessonRanksMap.clear()
        loadDemoData()
    }

    private fun updateMergedAttendance(
        attDto: AttendanceResponseDTO? = rawAttendanceDto,
        visits: List<SchoolVisitRecord> = _attendance.value.visits,
        emias: List<EmiasRecord> = _attendance.value.emiasCertificates
    ) {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val todayStr = sdf.format(Date())
        val yesterdayCal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
        val yesterdayStr = sdf.format(yesterdayCal.time)

        val visitsByDate = groupVisitsByDate(visits)

        val attDays = attDto?.attendance.orEmpty()
        val attByDate = mutableMapOf<String, AttendanceDayItemDTO>()
        attDays.forEach { day ->
            if (day.date.isNotBlank()) {
                attByDate[day.date] = day
            }
        }

        // Planned Absences
        val plannedList = mutableListOf<PlannedAbsenceItem>()
        attDays.forEach { day ->
            val isPlanned = day.reasonId == 6 || day.reasonId == 9 || day.notified == true ||
                day.lessons.any { it.notified == true || it.reasonId == 6 || it.reasonId == 9 }
            if (isPlanned) {
                val missed = day.lessons.map { l ->
                    val sched = findLessonInSchedule(day.date, l.scheduleItemId, l.subjectName, l.bellId)
                    val tStr = when {
                        !l.beginTime.isNullOrBlank() && !l.endTime.isNullOrBlank() -> "${l.beginTime}—${l.endTime}"
                        sched != null && sched.startTime.isNotBlank() -> "${sched.startTime}—${sched.endTime}"
                        else -> ""
                    }
                    MissedLessonItem(
                        lessonNumber = sched?.lessonNumber ?: 1,
                        subjectName = l.subjectName ?: sched?.subject ?: "Урок",
                        timeStr = tStr,
                        theme = sched?.topic ?: "",
                        reason = getAttendanceReasonName(l.reasonId ?: day.reasonId, l.healthStatus, l.notified ?: day.notified),
                        description = l.description ?: day.description ?: "",
                        isExcused = true,
                        isNotified = l.notified == true || day.notified == true,
                        isPlanned = true
                    )
                }
                val cnt = if (missed.isNotEmpty()) missed.size else 1
                val cntFormatted = when {
                    cnt % 10 == 1 && cnt % 100 != 11 -> "$cnt урок"
                    cnt % 10 in 2..4 && (cnt % 100 < 10 || cnt % 100 >= 20) -> "$cnt урока"
                    else -> "$cnt уроков"
                }
                val shortDate = formatShortAbsenceDate(day.date)
                val desc = day.description?.takeIf { it.isNotBlank() }
                    ?: missed.mapNotNull { it.description.takeIf { d -> d.isNotBlank() } }.firstOrNull()
                    ?: "Запланированный пропуск"
                plannedList.add(
                    PlannedAbsenceItem(
                        id = "plan_${day.date}",
                        date = day.date,
                        dateFormatted = shortDate,
                        lessonsCount = cnt,
                        lessonsCountFormatted = cntFormatted,
                        description = desc,
                        reasonName = getAttendanceReasonName(day.reasonId, null, day.notified),
                        lessons = missed
                    )
                )
            }
        }
        val sortedPlanned = plannedList.sortedBy { it.date }

        // Merged Days Timeline
        val allDates = (visitsByDate.keys + attByDate.keys).distinct().sortedDescending()
        val timelineDays = allDates.map { dStr ->
            val dayVisits = visitsByDate[dStr].orEmpty()
            val attDay = attByDate[dStr]
            val isToday = (dStr == todayStr)
            val isYesterday = (dStr == yesterdayStr)
            val isFuture = (dStr > todayStr)
            val (dateFmt, dow) = formatTimelineDay(dStr, isToday, isYesterday)

            val missed = attDay?.lessons.orEmpty().map { l ->
                val sched = findLessonInSchedule(dStr, l.scheduleItemId, l.subjectName, l.bellId)
                val tStr = when {
                    !l.beginTime.isNullOrBlank() && !l.endTime.isNullOrBlank() -> "${l.beginTime}—${l.endTime}"
                    sched != null && sched.startTime.isNotBlank() -> "${sched.startTime}—${sched.endTime}"
                    else -> ""
                }
                val isPlan = l.reasonId == 6 || l.reasonId == 9 || l.notified == true || attDay?.notified == true
                MissedLessonItem(
                    lessonNumber = sched?.lessonNumber ?: 1,
                    subjectName = l.subjectName ?: sched?.subject ?: "Урок",
                    timeStr = tStr,
                    theme = sched?.topic ?: "",
                    reason = getAttendanceReasonName(l.reasonId ?: attDay?.reasonId, l.healthStatus, l.notified ?: attDay?.notified),
                    description = l.description ?: attDay?.description ?: "",
                    isExcused = isAttendanceExcused(l.reasonId ?: attDay?.reasonId, l.healthStatus, l.notified ?: attDay?.notified),
                    isNotified = l.notified == true || attDay?.notified == true,
                    isPlanned = isPlan
                )
            }

            val plan = sortedPlanned.find { it.date == dStr }
            val hasIll = attDay?.lessons?.any { it.healthStatus != null } == true ||
                attDay?.reasonId == 1 || attDay?.reasonId == 5
            val allExcused = missed.isEmpty() || missed.all { it.isExcused }

            AttendanceDayRecord(
                rawDate = dStr,
                dateFormatted = dateFmt,
                dayOfWeek = dow,
                isToday = isToday,
                isFuture = isFuture,
                visits = dayVisits,
                missedLessons = missed,
                plannedAbsence = plan,
                hasIllness = hasIll,
                isExcused = allExcused,
                summary = attDay?.summary ?: ""
            )
        }

        // Real attendance stats (up to today)
        var totalMissed = 0
        var excused = 0
        var unexcused = 0
        var illness = 0
        attDays.filter { it.date <= todayStr }.forEach { day ->
            if (day.lessons.isNotEmpty()) {
                day.lessons.forEach { l ->
                    totalMissed++
                    val isEx = isAttendanceExcused(l.reasonId ?: day.reasonId, l.healthStatus, l.notified ?: day.notified)
                    if (isEx) excused++ else unexcused++
                    if (l.healthStatus != null || l.reasonId == 1 || l.reasonId == 5) illness++
                }
            } else if (day.reasonId != null || day.notified == true) {
                totalMissed += 6
                val isEx = isAttendanceExcused(day.reasonId, null, day.notified)
                if (isEx) excused += 6 else unexcused += 6
                if (day.reasonId == 1 || day.reasonId == 5) illness += 6
            }
        }

        val updated = AttendanceSummary(
            totalLessons = totalMissed,
            attendedLessons = if (totalMissed > 0) 100 else 0,
            excusedAbsences = excused,
            unexcusedAbsences = unexcused,
            percentage = 100.0,
            totalAbsenceLessons = totalMissed,
            illnessAbsences = illness,
            plannedAbsencesCount = sortedPlanned.size,
            plannedAbsences = sortedPlanned,
            days = timelineDays,
            emiasCertificates = emias,
            visits = visits
        )

        _attendance.value = updated
        sessionManager.cachedAttendance = updated

        // Проставляем статусы отсутствия ("Н") на соответствующие уроки в расписании
        if (attByDate.isNotEmpty() && _weekSchedule.value.isNotEmpty()) {
            fun resolveAbsenceType(reasonId: Int?, healthStatus: String?, notified: Boolean?): AttendanceType {
                if (healthStatus == "SICK" || healthStatus == "SICK_WITH_INFECTION" || reasonId == 1 || reasonId == 5) {
                    return AttendanceType.ABSENT_ILLNESS
                }
                if (isAttendanceExcused(reasonId, healthStatus, notified)) {
                    return AttendanceType.ABSENT_EXCUSED
                }
                return AttendanceType.ABSENT_UNEXCUSED
            }

            var scheduleChanged = false
            val updatedWeek = _weekSchedule.value.mapValues { (dStr, dayLessons) ->
                val attDay = attByDate[dStr]
                if (attDay == null || dayLessons.isEmpty()) {
                    dayLessons
                } else {
                    val missedList = attDay.lessons
                    dayLessons.map { lesson ->
                        val matched = if (missedList.isNotEmpty()) {
                            ru.mesh.expressive.util.matchMissedLessonForScheduleItem(lesson, missedList, dayLessons)
                        } else null

                        val newStatus = when {
                            matched != null -> resolveAbsenceType(
                                matched.reasonId ?: attDay.reasonId,
                                matched.healthStatus,
                                matched.notified ?: attDay.notified
                            )
                            missedList.isEmpty() && (attDay.reasonId != null || attDay.notified == true) ->
                                resolveAbsenceType(attDay.reasonId, null, attDay.notified)
                            missedList.isNotEmpty() && lesson.attendanceStatus != AttendanceType.LATE ->
                                AttendanceType.PRESENT
                            else -> lesson.attendanceStatus
                        }
                        if (newStatus != lesson.attendanceStatus) {
                            scheduleChanged = true
                            lesson.copy(attendanceStatus = newStatus)
                        } else {
                            lesson
                        }
                    }
                }
            }
            if (scheduleChanged) {
                val tomorrowStr = java.time.LocalDate.now().plusDays(1).toString()
                _weekSchedule.value = updatedWeek
                sessionManager.cachedWeekSchedule = updatedWeek
                _scheduleToday.value = updatedWeek[todayStr].orEmpty()
                _scheduleTomorrow.value = updatedWeek[tomorrowStr].orEmpty()
                sessionManager.cachedScheduleToday = _scheduleToday.value
                sessionManager.cachedScheduleTomorrow = _scheduleTomorrow.value
            }
        }
    }

    private fun findLessonInSchedule(date: String, scheduleItemId: Long?, subjectName: String?, bellId: Long?): LessonScheduleItem? {
        val dayLessons = _weekSchedule.value[date].orEmpty()
        if (dayLessons.isEmpty()) return null
        if (scheduleItemId != null && scheduleItemId > 0) {
            val byId = dayLessons.find { it.id == scheduleItemId.toString() || it.id.endsWith("_$scheduleItemId") }
            if (byId != null) return byId
        }
        if (!subjectName.isNullOrBlank()) {
            val bySubj = dayLessons.find { it.subject.equals(subjectName, ignoreCase = true) }
            if (bySubj != null) return bySubj
        }
        return null
    }

    private fun getAttendanceReasonName(reasonId: Int?, healthStatus: String?, notified: Boolean?): String {
        if (healthStatus == "SICK" || healthStatus == "SICK_WITH_INFECTION") return "Пропуск по болезни"
        if (healthStatus == "EXEMPT") return "Освобождение"
        return when (reasonId) {
            1 -> "Пропуск по болезни"
            2 -> "Пропуск по самочувствию"
            3 -> "Пропуск по семейным обстоятельствам"
            4 -> "Пропуск без уведомления"
            5 -> "Пропуск по болезни (ЕМИАС)"
            6 -> "Запланированный пропуск"
            7 -> "Карантин"
            8 -> "Пропуск без уведомления"
            9 -> "Запланированный пропуск"
            10 -> "Индивидуальный учебный план"
            11 -> "Каникулы"
            12 -> "Каникулы"
            else -> if (notified == true) "Запланированный пропуск" else "Пропуск без уведомления"
        }
    }

    private fun isAttendanceExcused(reasonId: Int?, healthStatus: String?, notified: Boolean?): Boolean {
        if (healthStatus != null) return true
        if (notified == true) return true
        return when (reasonId) {
            1, 2, 3, 5, 6, 7, 9, 10, 11, 12 -> true
            else -> false
        }
    }

    private fun formatShortAbsenceDate(isoDate: String): String {
        return try {
            val d = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(isoDate)
            if (d != null) {
                SimpleDateFormat("d MMM", Locale("ru")).format(d).trimEnd('.')
            } else isoDate
        } catch (_: Exception) { isoDate }
    }

    private fun formatTimelineDay(isoDate: String, isToday: Boolean, isYesterday: Boolean): Pair<String, String> {
        return try {
            val d = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(isoDate)
            if (d != null) {
                val dateFmt = SimpleDateFormat("d MMMM", Locale("ru")).format(d)
                val dow = when {
                    isToday -> "сегодня"
                    isYesterday -> "вчера"
                    else -> SimpleDateFormat("EEEE", Locale("ru")).format(d).lowercase()
                }
                dateFmt to dow
            } else isoDate to ""
        } catch (_: Exception) { isoDate to "" }
    }

    internal val lessonWorkIdCache = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    internal val workbookUploadMutex = kotlinx.coroutines.sync.Mutex()

    internal fun uploadBytesToStudentWorkStorage(
        workId: Long,
        fileName: String,
        bytes: ByteArray,
        mimeType: String
    ): Result<String> {
        val token = sessionManager.authToken
            ?: return Result.failure(IllegalStateException("Не выполнена авторизация"))
        val profileId = sessionManager.profileId
        val activeRegion = RegionRegistry.currentRegion
        val baseSchoolUrl = activeRegion.apiSchoolUrl.trimEnd('/')
        val ejPrefix = activeRegion.ejApiPrefix
        val client = okhttp3.OkHttpClient()

        val accessReq = okhttp3.Request.Builder()
            .url("$baseSchoolUrl/$ejPrefix/attachments/v1/files/by_student_work/$workId/storage_access")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Profile-id", profileId)
            .addHeader("X-Mes-Subsystem", activeRegion.mesSubsystem)
            .build()

        val accessResp = client.newCall(accessReq).execute()
        val accessBody = accessResp.body?.string() ?: ""
        if (!accessResp.isSuccessful) {
            return Result.failure(IllegalStateException("Ошибка доступа к хранилищу: HTTP ${accessResp.code} $accessBody"))
        }
        val accessJson = com.google.gson.JsonParser.parseString(accessBody).asJsonObject
        val fileUuid = accessJson.get("file_uuid")?.asString
            ?: return Result.failure(IllegalStateException("Отсутствует file_uuid"))
        val fileLink = accessJson.get("file_link")?.asString
            ?: return Result.failure(IllegalStateException("Отсутствует file_link"))
        val storageToken = accessJson.get("token")?.asString
            ?: return Result.failure(IllegalStateException("Отсутствует токен хранилища"))

        val multipartBody = okhttp3.MultipartBody.Builder()
            .setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart(
                "content",
                fileName,
                bytes.toRequestBody(mimeType.toMediaType())
            )
            .build()

        val uploadReq = okhttp3.Request.Builder()
            .url(fileLink)
            .post(multipartBody)
            .addHeader("Authorization", "Bearer $storageToken")
            .build()

        val uploadResp = client.newCall(uploadReq).execute()
        if (!uploadResp.isSuccessful) {
            val err = uploadResp.body?.string() ?: ""
            return Result.failure(IllegalStateException("Ошибка загрузки файла: HTTP ${uploadResp.code} $err"))
        }
        return Result.success(fileUuid)
    }

    suspend fun uploadStudentWorkPhoto(
        lessonScheduleItemId: Long,
        fileName: String,
        bytes: ByteArray,
        mimeType: String = "image/jpeg",
        variant: Int? = 1,
        orderNumber: Int = 1
    ): Result<String> = withContext(Dispatchers.IO) {
        workbookUploadMutex.lock()
        try {
            if (bytes.size > WorkbookTimeUtils.MAX_FILE_SIZE_BYTES) {
                return@withContext Result.failure(IllegalStateException("Размер файла превышает 5 МБ"))
            }
            val token = sessionManager.authToken
                ?: return@withContext Result.failure(IllegalStateException("Не выполнена авторизация"))
            val studentId = sessionManager.studentId
            val profileId = sessionManager.profileId
            val client = okhttp3.OkHttpClient()
            val gson = com.google.gson.Gson()

            var workId = lessonWorkIdCache[lessonScheduleItemId]
            if (workId == null) {
                val createPayload = mutableMapOf<String, Any>(
                    "lesson_schedule_item_id" to lessonScheduleItemId,
                    "student_profile_id" to studentId,
                    "work_type" to "INDEPENDENT_WORK"
                )
                if (variant != null && variant > 0) {
                    createPayload["variant"] = variant
                }
                val createJson = gson.toJson(createPayload)
                val activeRegion = RegionRegistry.currentRegion
                val baseSchoolUrl = activeRegion.apiSchoolUrl.trimEnd('/')
                val ejPrefix = activeRegion.ejApiPrefix
                val createReq = okhttp3.Request.Builder()
                    .url("$baseSchoolUrl/$ejPrefix/attachments/v1/student_work")
                    .post(createJson.toRequestBody("application/json".toMediaType()))
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Profile-id", profileId)
                    .addHeader("X-Mes-Subsystem", activeRegion.mesSubsystem)
                    .build()

                val createResp = client.newCall(createReq).execute()
                val createBody = createResp.body?.string() ?: ""
                android.util.Log.d("MeshWorkPhoto", "POST student_work HTTP ${createResp.code}: $createBody")
                if (createResp.isSuccessful) {
                    val parsedCreate = com.google.gson.JsonParser.parseString(createBody).asJsonObject
                    workId = parsedCreate.get("id")?.asLong
                } else {
                    val errMsg = try {
                        com.google.gson.JsonParser.parseString(createBody)
                            .asJsonObject.getAsJsonObject("error")?.get("errorText")?.asString
                            ?: "HTTP ${createResp.code}"
                    } catch (_: Exception) {
                        "HTTP ${createResp.code}"
                    }
                    return@withContext Result.failure(IllegalStateException(errMsg))
                }
                if (workId == null) {
                    return@withContext Result.failure(IllegalStateException("Создание работы недоступно"))
                }
                lessonWorkIdCache[lessonScheduleItemId] = workId
            }

            val fileUuid = uploadBytesToStudentWorkStorage(workId, fileName, bytes, mimeType)
                .getOrElse { return@withContext Result.failure(it) }

            val ext = fileName.substringAfterLast('.', "jpeg").lowercase()
            val attachJson = gson.toJson(
                mapOf(
                    "files" to listOf(
                        mapOf(
                            "file_uuid" to fileUuid,
                            "file_name" to fileName,
                            "order_number" to orderNumber.coerceAtLeast(1),
                            "size" to bytes.size,
                            "extension" to ext
                        )
                    )
                )
            )
            val attachReq = okhttp3.Request.Builder()
                .url("${RegionRegistry.currentRegion.apiSchoolUrl.trimEnd('/')}/${RegionRegistry.currentRegion.ejApiPrefix}/attachments/v1/files/by_student_work/$workId")
                .post(attachJson.toRequestBody("application/json".toMediaType()))
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Profile-id", profileId)
                .addHeader("X-Mes-Subsystem", RegionRegistry.currentRegion.mesSubsystem)
                .build()

            val attachResp = client.newCall(attachReq).execute()
            if (!attachResp.isSuccessful) {
                val err = attachResp.body?.string() ?: ""
                return@withContext Result.failure(IllegalStateException("Ошибка прикрепления файла: HTTP ${attachResp.code} $err"))
            }

            Result.success(fileName)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            workbookUploadMutex.unlock()
        }
    }

    suspend fun fetchRoundingLimits(): RoundingLimits = withContext(Dispatchers.IO) {
        val rawToken = sessionManager.authToken
        val profileId = sessionManager.profileId.toLongOrNull() ?: 0L
        if (!rawToken.isNullOrBlank() && profileId > 0L) {
            try {
                val bearer = if (rawToken.startsWith("Bearer ")) rawToken else "Bearer $rawToken"
                val studentId = _studentProfile.value.id.toLongOrNull()?.takeIf { it > 0L } ?: profileId
                val resp = MeshNetworkClient.emiasApi.getRoundingLimits(
                    token = bearer,
                    profileId = profileId,
                    studentId = studentId
                )
                if (resp.isSuccessful && resp.body() != null) {
                    val dto = resp.body()!!
                    val t3 = dto.for3?.takeIf { it in 2.0..3.4 }
                    val t4 = dto.for4?.takeIf { it in 3.0..4.4 }
                    val t5 = dto.for5?.takeIf { it in 4.0..5.0 }
                    if (t3 != null && t4 != null && t5 != null) {
                        sessionManager.serverRoundingLimit3 = t3.toFloat()
                        sessionManager.serverRoundingLimit4 = t4.toFloat()
                        sessionManager.serverRoundingLimit5 = t5.toFloat()
                        sessionManager.hasServerRoundingLimits = true
                    }
                }
            } catch (_: Exception) {}
        }
        getCachedRoundingLimits()
    }

    fun getCachedRoundingLimits(): RoundingLimits {
        return if (sessionManager.isManualRoundingOverride) {
            RoundingLimits(
                three = sessionManager.manualRoundingLimit3.toDouble(),
                four = sessionManager.manualRoundingLimit4.toDouble(),
                five = sessionManager.manualRoundingLimit5.toDouble(),
                isFromServer = sessionManager.hasServerRoundingLimits,
                isManualOverride = true
            )
        } else {
            RoundingLimits(
                three = sessionManager.serverRoundingLimit3.toDouble(),
                four = sessionManager.serverRoundingLimit4.toDouble(),
                five = sessionManager.serverRoundingLimit5.toDouble(),
                isFromServer = sessionManager.hasServerRoundingLimits,
                isManualOverride = false
            )
        }
    }

}

private val LESSON_SCENARIO_MATERIAL_TYPES = setOf(
    "lesson_template",
    "lesson_template_meeting",
    "lesson_template_thematic",
    "interactive_presentation",
    "composed_document",
    "illustration_abstract",
    "video_lesson",
    "workbook",
    "self_education",
    "spec",
    "game_app",
    "laboratory",
    "laboratory_exercise"
)

private val DIGITAL_TEST_MATERIAL_TYPES = setOf(
    "kim_variant",
    "test_specification",
    "test_spec",
    "test",
    "final_test",
    "functional_grammar_test"
)

internal data class LrsMaterialStatus(
    val isDone: Boolean,
    val needsReview: Boolean,
    val scoreText: String?,
    val bestScore: Double
)

private val LRS_ACTIVITY_UUID_REGEX = Regex(
    "/materials/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"
)

internal fun shouldReplaceLrsStatus(prev: LrsMaterialStatus?, candidate: LrsMaterialStatus): Boolean {
    if (prev == null) return true
    if (candidate.bestScore > prev.bestScore) return true
    if (candidate.bestScore < prev.bestScore) return false
    if (!prev.isDone && candidate.isDone) return true
    if (prev.isDone == candidate.isDone && !prev.needsReview && candidate.needsReview) return true
    return prev.scoreText == null && candidate.scoreText != null
}

private fun com.google.gson.JsonObject.optFiniteDouble(key: String): Double? =
    get(key)
        ?.takeIf { !it.isJsonNull && it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asDouble
        ?.takeIf { it.isFinite() }

private fun formatLrsNumber(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else String.format(java.util.Locale.US, "%.1f", value)

internal fun parseLrsResultsMap(root: com.google.gson.JsonElement?): Map<String, LrsMaterialStatus> {
    if (root == null || root.isJsonNull) return emptyMap()
    val items = when {
        root.isJsonArray -> root.asJsonArray
        root.isJsonObject -> root.asJsonObject.getAsJsonArray("content")
            ?: root.asJsonObject.getAsJsonArray("items")
            ?: return emptyMap()
        else -> return emptyMap()
    }
    val result = mutableMapOf<String, LrsMaterialStatus>()
    for (el in items) {
        if (!el.isJsonObject) continue
        val obj = el.asJsonObject
        val contextObj = obj.get("context")?.takeIf { it.isJsonObject }?.asJsonObject
        val activityId = obj.get("activity_id")
            ?.takeIf { !it.isJsonNull && it.isJsonPrimitive }
            ?.asString
        val materialId = contextObj?.get("material_id")
            ?.takeIf { !it.isJsonNull && it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }
            ?: activityId?.let { LRS_ACTIVITY_UUID_REGEX.find(it)?.groupValues?.getOrNull(1) }
            ?: continue

        val statusEl = obj.get("status")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }
        val statusInt = statusEl?.asJsonPrimitive?.takeIf { it.isNumber }?.asInt
        val statusStr = statusEl?.asJsonPrimitive?.takeIf { it.isString }?.asString

        val needsReview = statusInt == 1 || statusInt == 3 ||
            statusStr.equals("allHomeworksWithoutDetailedAnswerChecked", ignoreCase = true) ||
            statusStr.equals("finalResults", ignoreCase = true)
        val isDone = statusInt == 2 ||
            statusStr.equals("allHomeworksChecked", ignoreCase = true)

        val recMark = obj.optFiniteDouble("recommended_mark")
        val recScale = obj.optFiniteDouble("recommended_mark_scale")
        val rawScore = obj.optFiniteDouble("score")
        val rawMaxScore = obj.optFiniteDouble("max_score")

        if (!isDone && !needsReview && recMark == null && rawScore == null) continue

        val effectivePair: Pair<Double, Double>? = when {
            recMark != null && recScale != null && recScale > 0.0 -> {
                if (recMark == 0.0 && rawScore != null && rawScore > 0.0 && rawMaxScore != null && rawMaxScore > 0.0) {
                    rawScore to rawMaxScore
                } else {
                    recMark to recScale
                }
            }
            rawScore != null && rawMaxScore != null && rawMaxScore > 0.0 -> rawScore to rawMaxScore
            else -> null
        }

        val scoreText = effectivePair?.let { (got, max) ->
            "${formatLrsNumber(got)}/${formatLrsNumber(max)}"
        }

        val candidate = LrsMaterialStatus(
            isDone = isDone,
            needsReview = needsReview,
            scoreText = scoreText,
            bestScore = effectivePair?.first ?: recMark ?: rawScore ?: -1.0
        )
        if (shouldReplaceLrsStatus(result[materialId], candidate)) {
            result[materialId] = candidate
        }
    }
    return result
}

internal fun buildMealTransactionDetails(order: OrderItemDTO): Pair<String, List<MealTransactionItem>> {
    val receiptItems = mutableListOf<MealTransactionItem>()
    order.items.forEach { sub ->
        val complex = sub.complex
        if (complex != null) {
            val complexAmount = (complex.amount ?: 1).coerceAtLeast(1)
            val subDishes = complex.complexItems.orEmpty().filter { !it.name.isNullOrBlank() }
            if (subDishes.isNotEmpty() && (complex.allowSelectItems == true || subDishes.size > 1 || complex.name.isNullOrBlank())) {
                subDishes.forEach { ci ->
                    receiptItems += MealTransactionItem(
                        name = ci.name!!.trim(),
                        amount = ((ci.amount ?: 1) * complexAmount).coerceAtLeast(1),
                        priceRub = ci.price?.takeIf { it > 0 }?.div(100.0)
                    )
                }
            } else {
                val cname = complex.name?.trim().takeIf { !it.isNullOrBlank() } ?: "Комплекс"
                receiptItems += MealTransactionItem(
                    name = cname,
                    amount = complexAmount,
                    priceRub = complex.price?.takeIf { it > 0 }?.div(100.0)
                )
            }
        }
        val dish = sub.dish
        if (dish != null) {
            val dname = dish.name?.trim().takeIf { !it.isNullOrBlank() } ?: "Буфет"
            receiptItems += MealTransactionItem(
                name = dname,
                amount = (dish.amount ?: 1).coerceAtLeast(1),
                priceRub = dish.price?.takeIf { it > 0 }?.div(100.0)
            )
        }
    }
    if (receiptItems.isEmpty()) {
        return "Буфет / Комплекс" to emptyList()
    }
    val title = receiptItems.joinToString(", ") { item ->
        if (item.amount > 1) "${item.name} ×${item.amount}" else item.name
    }
    return title to receiptItems
}
