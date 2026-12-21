package ru.mesh.expressive.ui.components

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import org.json.JSONArray
import org.json.JSONObject
import ru.mesh.expressive.data.repository.CdzAttemptInfoView
import ru.mesh.expressive.data.repository.CdzResultTaskView
import ru.mesh.expressive.feature.cdz.CdzGridResult
import ru.mesh.expressive.feature.cdz.CdzOption
import ru.mesh.expressive.feature.cdz.CdzOptionMedia
import ru.mesh.expressive.feature.cdz.CdzQuestionContent
import ru.mesh.expressive.feature.cdz.CdzRichText
import ru.mesh.expressive.feature.cdz.CdzTableResult
import ru.mesh.expressive.feature.cdz.answerType
import ru.mesh.expressive.feature.cdz.gapAnswers
import ru.mesh.expressive.feature.cdz.hasRenderableAnswer
import ru.mesh.expressive.feature.cdz.imageGapPositions
import ru.mesh.expressive.feature.cdz.imageGapSelection
import ru.mesh.expressive.feature.cdz.visibleString
import ru.mesh.expressive.feature.cdz.inlineSelections
import ru.mesh.expressive.feature.cdz.label
import ru.mesh.expressive.feature.cdz.parseGrid
import ru.mesh.expressive.feature.cdz.parseGridValues
import ru.mesh.expressive.feature.cdz.parseInlineChoices
import ru.mesh.expressive.feature.cdz.parseMatch
import ru.mesh.expressive.feature.cdz.parseOptions
import ru.mesh.expressive.feature.cdz.parseOrderMultiple
import ru.mesh.expressive.feature.cdz.parseTable
import ru.mesh.expressive.feature.cdz.parseTableValues
import ru.mesh.expressive.feature.cdz.resultTextValues
import ru.mesh.expressive.feature.cdz.selectedOptionIds
import ru.mesh.expressive.feature.cdz.textAnswers
import ru.mesh.expressive.feature.cdz.visibleCorrectAnswer
import ru.mesh.expressive.ui.theme.ExpressiveCardShape
import ru.mesh.expressive.ui.theme.ExpressiveHeroShape
import ru.mesh.expressive.ui.theme.LocalIsDarkTheme
import ru.mesh.expressive.ui.theme.PillShape
import ru.mesh.expressive.ui.theme.ScoreGreenContainerDark
import ru.mesh.expressive.ui.theme.ScoreGreenContainerLight
import ru.mesh.expressive.ui.theme.ScoreGreenDark
import ru.mesh.expressive.ui.theme.ScoreGreenLight
import ru.mesh.expressive.ui.theme.ScoreOrangeContainerDark
import ru.mesh.expressive.ui.theme.ScoreOrangeContainerLight
import ru.mesh.expressive.ui.theme.ScoreOrangeDark
import ru.mesh.expressive.ui.theme.ScoreOrangeLight
import ru.mesh.expressive.ui.theme.ScoreRedContainerDark
import ru.mesh.expressive.ui.theme.ScoreRedContainerLight
import ru.mesh.expressive.ui.theme.ScoreRedDark
import ru.mesh.expressive.ui.theme.ScoreRedLight
import ru.mesh.expressive.ui.viewmodel.CdzResultUiState
import ru.mesh.expressive.ui.viewmodel.MeshMainViewModel

/**
 * Полноэкранный read-only просмотр сохранённого результата ЦДЗ в отдельном окне [Dialog].
 *
 * Изолирован от основного окна (не просвечивает док/экран позади), поддерживает
 * пользовательские обои с заблюренным хедером и непрозрачные M3 Expressive карточки.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CdzResultOverlay(viewModel: MeshMainViewModel) {
    val state by viewModel.cdzResultState.collectAsState()
    if (!state.visible) return

    val context = LocalContext.current
    val wallpaperPath by viewModel.wallpaperPath.collectAsState()
    val wallpaperDim by viewModel.wallpaperDim.collectAsState()
    val wallpaperBlur by viewModel.wallpaperBlur.collectAsState()
    val isDarkTheme = LocalIsDarkTheme.current
    val hasWallpaper = !wallpaperPath.isNullOrBlank()

    Dialog(
        onDismissRequest = { viewModel.closeCdzResult() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler { viewModel.closeCdzResult() }

        val view = LocalView.current
        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (window != null) {
                    window.setDimAmount(0f)
                    @Suppress("DEPRECATION")
                    window.statusBarColor = android.graphics.Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = android.graphics.Color.TRANSPARENT
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !isDarkTheme
                        isAppearanceLightNavigationBars = !isDarkTheme
                    }
                }
            }
        }

        var dialogBoxSize by remember { mutableStateOf(IntSize.Zero) }
        val blurredWallpaperState = rememberBlurredWallpaperState(
            wallpaperPath = wallpaperPath,
            dimAlpha = wallpaperDim,
            blurRadius = wallpaperBlur,
            isDarkTheme = isDarkTheme,
            targetWidthPx = dialogBoxSize.width,
            targetHeightPx = dialogBoxSize.height,
        )

        CompositionLocalProvider(LocalBlurredWallpaper provides blurredWallpaperState) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (hasWallpaper) {
                            Color.Transparent
                        } else {
                            MaterialTheme.colorScheme.background.copy(alpha = 1f)
                        }
                    )
                    .onSizeChanged { dialogBoxSize = it },
            ) {
                if (hasWallpaper) {
                    WallpaperBackground(
                        wallpaperPath = wallpaperPath,
                        dimAlpha = wallpaperDim,
                        blurRadius = wallpaperBlur,
                        isDarkTheme = isDarkTheme,
                    )
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = if (hasWallpaper) {
                        Color.Transparent
                    } else {
                        MaterialTheme.colorScheme.background.copy(alpha = 1f)
                    },
                    topBar = {
                        val clipboardManager = LocalClipboardManager.current
                        var copied by remember { mutableStateOf(false) }
                        LaunchedEffect(copied) {
                            if (copied) {
                                kotlinx.coroutines.delay(1500)
                                copied = false
                            }
                        }
                        CdzResultHeader(
                            title = state.title.ifBlank { "Результат ЦДЗ" },
                            hasWallpaper = hasWallpaper,
                            canRefresh = !state.loading && state.url != null,
                            canCopyAnswers = !state.loading && state.tasks.isNotEmpty(),
                            copied = copied,
                            browserUrl = state.url,
                            onClose = { viewModel.closeCdzResult() },
                            onRefresh = { viewModel.retryCdzResult() },
                            onCopyAnswers = {
                                val text = formatCdzAnswersText(
                                    title = state.title.ifBlank { "Результат ЦДЗ" },
                                    tasks = state.tasks,
                                )
                                clipboardManager.setText(AnnotatedString(text))
                                copied = true
                                Toast.makeText(context, "Ответы скопированы", Toast.LENGTH_SHORT).show()
                            },
                            onOpenBrowser = { url ->
                                runCatching {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                }
                            },
                        )
                    },
                ) { padding ->
                    ProvideOpaqueCdzResultSurfaces {
                        CdzResultBody(
                            state = state,
                            onRetry = { viewModel.retryCdzResult() },
                            onClose = { viewModel.closeCdzResult() },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = padding.calculateTopPadding()),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CdzResultHeader(
    title: String,
    hasWallpaper: Boolean,
    canRefresh: Boolean,
    canCopyAnswers: Boolean,
    copied: Boolean,
    browserUrl: String?,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onCopyAnswers: () -> Unit,
    onOpenBrowser: (String) -> Unit,
) {
    val headerShape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
    val blurredWallpaper = LocalBlurredWallpaper.current
    val headerContainerColor = MaterialTheme.colorScheme.surfaceContainer.let { base ->
        when {
            hasWallpaper && blurredWallpaper.androidBitmap != null && base.alpha >= 0.99f -> base.copy(alpha = 0.78f)
            hasWallpaper -> base
            else -> base.copy(alpha = 1f)
        }
    }

    Surface(
        shape = headerShape,
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (hasWallpaper) {
                    Modifier.cardBackdropBlur(headerShape)
                } else {
                    Modifier
                }
            )
            .background(headerContainerColor, headerShape),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsTopHeight(WindowInsets.statusBars)
            )
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    ExpressiveIconButton(
                        tooltipText = "Закрыть",
                        onClick = onClose,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                    }
                },
                actions = {
                    if (canCopyAnswers) {
                        ExpressiveIconButton(
                            tooltipText = if (copied) "Скопировано" else "Скопировать ответы",
                            onClick = onCopyAnswers,
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = "Скопировать ответы",
                            )
                        }
                    }
                    if (canRefresh) {
                        ExpressiveIconButton(
                            tooltipText = "Обновить",
                            onClick = onRefresh,
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Обновить")
                        }
                    }
                    if (!browserUrl.isNullOrBlank()) {
                        ExpressiveIconButton(
                            tooltipText = "Открыть в браузере",
                            onClick = { onOpenBrowser(browserUrl) },
                        ) {
                            Icon(Icons.Rounded.OpenInBrowser, contentDescription = "Открыть в браузере")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            )
        }
    }
}

@Composable
private fun ProvideOpaqueCdzResultSurfaces(content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val opaqueScheme = remember(scheme) { scheme.withOpaqueResultSurfaces() }
    MaterialTheme(colorScheme = opaqueScheme, content = content)
}

private fun ColorScheme.withOpaqueResultSurfaces(): ColorScheme = copy(
    surfaceContainerLowest = surfaceContainerLowest.copy(alpha = 1f),
    surfaceContainerLow = surfaceContainerLow.copy(alpha = 1f),
    surfaceContainer = surfaceContainer.copy(alpha = 1f),
    surfaceContainerHigh = surfaceContainerHigh.copy(alpha = 1f),
    surfaceContainerHighest = surfaceContainerHighest.copy(alpha = 1f),
    surfaceVariant = surfaceVariant.copy(alpha = 1f),
    primaryContainer = primaryContainer.copy(alpha = 1f),
    secondaryContainer = secondaryContainer.copy(alpha = 1f),
    tertiaryContainer = tertiaryContainer.copy(alpha = 1f),
    errorContainer = errorContainer.copy(alpha = 1f),
)

@Composable
private fun CdzResultBody(
    state: CdzResultUiState,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        when {
            state.loading -> {
                Surface(
                    shape = ExpressiveHeroShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(24.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        M3CircularWavyLoader(size = 44.dp)
                        Text(
                            text = "Загружаем результат...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            state.error != null -> {
                Surface(
                    shape = ExpressiveHeroShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = state.error.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.url != null) {
                                Button(onClick = onRetry, shape = PillShape) {
                                    Text("Повторить")
                                }
                            }
                            FilledTonalButton(onClick = onClose, shape = PillShape) {
                                Text("Закрыть")
                            }
                        }
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = navBottom + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    state.info?.let { info ->
                        item { CdzSummaryCard(info) }
                    }
                    if (state.tasks.isEmpty()) {
                        item {
                            Surface(
                                shape = ExpressiveCardShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "В результате нет заданий.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(20.dp),
                                )
                            }
                        }
                    }
                    items(state.tasks, key = { it.number }) { task ->
                        CdzTaskCard(task)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CdzSummaryCard(info: CdzAttemptInfoView) {
    val isDark = LocalIsDarkTheme.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ExpressiveHeroShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Итог попытки",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    info.attemptNum?.let { num ->
                        Text(
                            text = "Попытка №$num",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                info.scoreText?.let { score ->
                    Surface(
                        shape = PillShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = "Баллы: $score",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            val metaParts = listOfNotNull(
                info.durationText?.let { "Время: $it" },
                info.completedAt?.let { "Завершено: $it" },
            )
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val statBadges = buildList {
                info.amountCorrect?.takeIf { it > 0 }?.let {
                    add(
                        Triple(
                            "Верно: $it",
                            if (isDark) ScoreGreenContainerDark else ScoreGreenContainerLight,
                            if (isDark) ScoreGreenDark else ScoreGreenLight,
                        )
                    )
                }
                info.amountPartiallyCorrect?.takeIf { it > 0 }?.let {
                    add(
                        Triple(
                            "Частично: $it",
                            if (isDark) ScoreOrangeContainerDark else ScoreOrangeContainerLight,
                            if (isDark) ScoreOrangeDark else ScoreOrangeLight,
                        )
                    )
                }
                info.amountWrong?.takeIf { it > 0 }?.let {
                    add(
                        Triple(
                            "Неверно: $it",
                            if (isDark) ScoreRedContainerDark else ScoreRedContainerLight,
                            if (isDark) ScoreRedDark else ScoreRedLight,
                        )
                    )
                }
                info.amountMissed?.takeIf { it > 0 }?.let {
                    add(
                        Triple(
                            "Без ответа: $it",
                            MaterialTheme.colorScheme.surfaceContainerHighest,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    )
                }
                info.amountWaiting?.takeIf { it > 0 }?.let {
                    add(
                        Triple(
                            "На проверке: $it",
                            MaterialTheme.colorScheme.tertiaryContainer,
                            MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    )
                }
            }

            if (statBadges.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    statBadges.forEach { (text, bg, fg) ->
                        Surface(shape = PillShape, color = bg) {
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = fg,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CdzTaskCard(task: CdzResultTaskView) {
    val isDark = LocalIsDarkTheme.current
    val correctness = task.feedback?.optString("correctness").orEmpty()
    val awaitingReview = task.awaitingReview ||
        task.status.equals("AWAIT_FOR_REVIEW", ignoreCase = true) ||
        task.status.equals("NOT_CHECKED", ignoreCase = true)
    val statusMeta = taskStatusMeta(
        status = if (awaitingReview) "not_checked" else task.status,
        isDark = isDark,
    )
    val userAnswer = task.userAnswer?.takeIf { hasRenderableAnswer(task.answer, it) }
    val correctAnswer = remember(task.answer, task.feedback, awaitingReview, correctness) {
        if (awaitingReview || correctness.equals("CORRECT", ignoreCase = true)) {
            null
        } else {
            visibleCorrectAnswer(task.answer, task.feedback)
                ?.takeIf { hasRenderableAnswer(task.answer, it) }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ExpressiveCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = task.number.toString(),
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                task.scoreText?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                statusMeta?.let { meta ->
                    Surface(
                        shape = PillShape,
                        color = meta.bgColor,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = meta.icon,
                                contentDescription = null,
                                tint = meta.fgColor,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = meta.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = meta.fgColor,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            if (task.question.length() > 0) {
                CdzQuestionContent(elements = task.question)
            }
            userAnswer?.let { answer ->
                AnswerBlock(
                    label = "Ваш ответ",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    ResultAnswerPayload(task.answer, answer)
                }
            }
            correctAnswer?.let { answer ->
                AnswerBlock(
                    label = "Правильный ответ",
                    containerColor = if (isDark) ScoreGreenContainerDark else ScoreGreenContainerLight,
                    labelColor = if (isDark) ScoreGreenDark else ScoreGreenLight,
                ) {
                    ResultAnswerPayload(task.answer, answer)
                }
            }
            if (task.feedbackText.isNotBlank()) {
                AnswerBlock(
                    label = "Комментарий",
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    labelColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Text(
                        text = task.feedbackText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun AnswerBlock(
    label: String,
    containerColor: Color,
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = labelColor,
            )
            content()
        }
    }
}

@Composable
private fun ResultAnswerPayload(
    answer: JSONObject,
    payload: JSONObject,
) {
    val type = answerType(answer).ifBlank { payload.visibleString("@answer_type").orEmpty() }
    val options = remember(answer) { parseOptions(answer) }
    val optionById = remember(options) { options.associateBy { it.id } }
    val optionOrder = remember(options) { options.withIndex().associate { (index, option) -> option.id to index } }

    when (type) {
        "answer/single", "answer/multiple" -> {
            val ids = remember(payload) {
                buildList {
                    payload.optJSONArray("ids")?.let { ids ->
                        for (index in 0 until ids.length()) ids.visibleString(index)?.let(::add)
                    }
                    payload.optJSONArray("options_ids")?.let { ids ->
                        for (index in 0 until ids.length()) ids.visibleString(index)?.let(::add)
                    }
                    payload.visibleString("id")?.let(::add)
                }.distinct()
                    .sortedBy { optionOrder[it] ?: Int.MAX_VALUE }
            }
            ids.forEach { id -> OptionLine(optionById[id]) }
        }

        "answer/order" -> {
            val ids = remember(payload) { idArray(payload.optJSONArray("ids_order")) }
            ids.forEachIndexed { index, id -> OptionLine(optionById[id], "${index + 1}.") }
        }

        "answer/order/multiple" -> {
            val groups = remember(answer, payload) {
                val groupOptions = parseOrderMultiple(answer).associateBy { it.groupId }
                val grouped = payload.optJSONArray("grouped_options") ?: JSONArray()
                buildList {
                    for (index in 0 until grouped.length()) {
                        val group = grouped.optJSONObject(index) ?: continue
                        val groupId = group.visibleString("order_group_id").orEmpty()
                        val ids = idArray(group.optJSONArray("ids_order"))
                        val items = ids.mapNotNull { id ->
                            groupOptions[groupId]?.options?.firstOrNull { it.id == id } ?: optionById[id]
                        }
                        if (items.isNotEmpty()) add(items)
                    }
                }
            }
            groups.forEachIndexed { groupIndex, items ->
                Text(
                    text = "Группа ${groupIndex + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                items.forEachIndexed { index, option -> OptionLine(option, "${index + 1}.") }
            }
        }

        "answer/match" -> {
            val pairs = remember(payload) { parseMatch(payload).entries.toList() }
            pairs.forEach { (source, target) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    OptionLine(optionById[source], modifier = Modifier.weight(1f))
                    Text("→", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OptionLine(optionById[target], modifier = Modifier.weight(1f))
                }
            }
        }

        "answer/groups" -> {
            val groups = remember(payload) {
                val grouped = payload.optJSONArray("groups") ?: JSONArray()
                buildList {
                    for (index in 0 until grouped.length()) {
                        val group = grouped.optJSONObject(index) ?: continue
                        val groupId = group.visibleString("order_group_id")
                            ?: group.visibleString("group_id").orEmpty()
                        val ids = idArray(
                            group.optJSONArray("options_ids") ?: group.optJSONArray("ids")
                        )
                        add(groupId to ids)
                    }
                }
            }
            groups.forEach { (groupId, ids) ->
                val groupOption = optionById[groupId]?.takeIf { it.isGroup }
                if (groupOption != null) {
                    CdzRichText(
                        text = groupOption.label(),
                        spans = groupOption.textSpans,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                ids.forEach { id -> OptionLine(optionById[id]) }
            }
        }

        "answer/table" -> {
            val table = remember(answer) { parseTable(answer) }
            val values = remember(payload) { parseTableValues(payload) }
            if (values.isNotEmpty()) CdzTableResult(table = table, values = values)
        }

        "answer/grid" -> {
            val grid = remember(answer) { parseGrid(answer) }
            val values = remember(payload) { parseGridValues(payload) }
            if (values.isNotEmpty()) CdzGridResult(grid = grid, values = values)
        }

        "answer/inline/choice/single", "answer/gap/match/text",
        "answer/text/line_highlighting/match" -> {
            val choices = remember(answer) { parseInlineChoices(answer) }
            val selected = remember(payload) { inlineSelections(payload) }
            choices.forEach { choice ->
                val optionId = selected[choice.positionId] ?: return@forEach
                val option = choice.options.firstOrNull { it.id == optionId } ?: optionById[optionId]
                OptionLine(option, "${choice.position}.")
            }
        }

        "answer/gap/text/input" -> {
            val gaps = remember(answer, payload) {
                gapAnswers(payload, answer.optJSONArray("text_position"))
            }
            gaps.forEach { gap ->
                if (gap.values.isNotEmpty()) {
                    Text(
                        text = "${gap.index + 1}. ${gap.values.joinToString(" / ")}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        "answer/gap/match/background/image/selection" -> {
            val positions = remember(answer) { imageGapPositions(answer) }
            val selected = remember(payload, positions) { imageGapSelection(payload, positions) }
            if (selected.isNotEmpty()) {
                Text(
                    text = "Пропуски: ${selected.joinToString(", ")}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        "answer/string/multiple" -> {
            val lines = remember(payload) {
                val answers = payload.optJSONArray("answers") ?: JSONArray()
                buildList {
                    for (index in 0 until answers.length()) {
                        val item = answers.optJSONObject(index) ?: continue
                        addAll(idArray(item.optJSONArray("strings")))
                    }
                }
            }
            lines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        "answer/number", "answer/number/interval", "answer/string", "answer/free" -> {
            val values = remember(payload) { textAnswers(payload) }
            values.forEach { value ->
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        else -> {
            val values = remember(payload) { resultTextValues(payload) }
            values.forEach { value ->
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun OptionLine(
    option: CdzOption?,
    prefix: String = "",
    modifier: Modifier = Modifier,
) {
    if (option == null) return
    val text = option.label()
    if (text.isBlank() && option.imageUrl.isBlank() && option.video == null && option.audio == null) return
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (text.isNotBlank()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (prefix.isNotBlank()) {
                    Text(
                        text = prefix,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CdzRichText(
                    text = text,
                    spans = if (option.text.isNotBlank()) option.textSpans else emptyList(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        CdzOptionMedia(option)
    }
}

private fun idArray(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    return (0 until array.length())
        .mapNotNull { array.visibleString(it) }
}

private data class TaskStatusMeta(
    val label: String,
    val bgColor: Color,
    val fgColor: Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

@Composable
private fun taskStatusMeta(status: String?, isDark: Boolean): TaskStatusMeta? = when (status?.lowercase()) {
    "correct", "right", "true" -> TaskStatusMeta(
        label = "Верно",
        bgColor = if (isDark) ScoreGreenContainerDark else ScoreGreenContainerLight,
        fgColor = if (isDark) ScoreGreenDark else ScoreGreenLight,
        icon = Icons.Rounded.CheckCircle,
    )
    "incorrect", "wrong", "false" -> TaskStatusMeta(
        label = "Неверно",
        bgColor = if (isDark) ScoreRedContainerDark else ScoreRedContainerLight,
        fgColor = if (isDark) ScoreRedDark else ScoreRedLight,
        icon = Icons.Rounded.ErrorOutline,
    )
    "partially_correct", "partial" -> TaskStatusMeta(
        label = "Частично верно",
        bgColor = if (isDark) ScoreOrangeContainerDark else ScoreOrangeContainerLight,
        fgColor = if (isDark) ScoreOrangeDark else ScoreOrangeLight,
        icon = Icons.Rounded.CheckCircle,
    )
    "not_checked", "pending", "in_progress", "waiting" -> TaskStatusMeta(
        label = "На проверке",
        bgColor = MaterialTheme.colorScheme.tertiaryContainer,
        fgColor = MaterialTheme.colorScheme.onTertiaryContainer,
        icon = Icons.Rounded.HourglassTop,
    )
    else -> null
}

private fun formatCdzAnswersText(
    title: String,
    tasks: List<CdzResultTaskView>,
): String = buildString {
    appendLine(title.ifBlank { "Результат ЦДЗ" })
    tasks.forEach { task ->
        val awaitingReview = task.awaitingReview ||
            task.status.equals("AWAIT_FOR_REVIEW", ignoreCase = true) ||
            task.status.equals("NOT_CHECKED", ignoreCase = true)
        val correctness = task.feedback?.optString("correctness").orEmpty()
        val correctPayload = if (!awaitingReview && !correctness.equals("CORRECT", ignoreCase = true)) {
            visibleCorrectAnswer(task.answer, task.feedback)
                ?.takeIf { hasRenderableAnswer(task.answer, it) }
        } else {
            null
        }
        val userPayload = task.userAnswer?.takeIf { hasRenderableAnswer(task.answer, it) }
        val payload = correctPayload ?: userPayload
        val prefix = if (correctPayload != null) "Правильный ответ" else "Ответ"
        val lines = if (payload != null) extractPayloadTextLines(task.answer, payload) else emptyList()
        appendLine()
        if (lines.isEmpty()) {
            appendLine("${task.number}. (без текстового ответа)")
        } else if (lines.size == 1) {
            appendLine("${task.number}. $prefix: ${lines.first()}")
        } else {
            appendLine("${task.number}. $prefix:")
            lines.forEach { line -> appendLine("  - $line") }
        }
    }
}.trimEnd()

private fun extractPayloadTextLines(
    answer: JSONObject,
    payload: JSONObject,
): List<String> {
    val type = answerType(answer).ifBlank { payload.visibleString("@answer_type").orEmpty() }
    val options = parseOptions(answer)
    val optionById = options.associateBy { it.id }
    val optionOrder = options.withIndex().associate { (index, option) -> option.id to index }
    fun optionText(option: CdzOption?, id: String): String =
        option?.label()?.takeIf { it.isNotBlank() } ?: id

    return when (type) {
        "answer/single", "answer/multiple" -> {
            val ids = buildList {
                payload.optJSONArray("ids")?.let { arr ->
                    for (i in 0 until arr.length()) arr.visibleString(i)?.let(::add)
                }
                payload.optJSONArray("options_ids")?.let { arr ->
                    for (i in 0 until arr.length()) arr.visibleString(i)?.let(::add)
                }
                payload.visibleString("id")?.let(::add)
            }.distinct()
                .sortedBy { optionOrder[it] ?: Int.MAX_VALUE }
            ids.map { id -> optionText(optionById[id], id) }
        }

        "answer/order" -> {
            idArray(payload.optJSONArray("ids_order")).mapIndexed { idx, id ->
                "${idx + 1}. ${optionText(optionById[id], id)}"
            }
        }

        "answer/order/multiple" -> {
            val groupOptions = parseOrderMultiple(answer).associateBy { it.groupId }
            val grouped = payload.optJSONArray("grouped_options") ?: JSONArray()
            buildList {
                for (i in 0 until grouped.length()) {
                    val group = grouped.optJSONObject(i) ?: continue
                    val groupId = group.visibleString("order_group_id").orEmpty()
                    val ids = idArray(group.optJSONArray("ids_order"))
                    val items = ids.map { id ->
                        val opt = groupOptions[groupId]?.options?.firstOrNull { it.id == id } ?: optionById[id]
                        optionText(opt, id)
                    }
                    if (items.isNotEmpty()) {
                        add("Группа ${i + 1}: ${items.joinToString(", ")}")
                    }
                }
            }
        }

        "answer/match" -> {
            parseMatch(payload).entries.map { (src, dst) ->
                "${optionText(optionById[src], src)} -> ${optionText(optionById[dst], dst)}"
            }
        }

        "answer/groups" -> {
            val grouped = payload.optJSONArray("groups") ?: JSONArray()
            buildList {
                for (i in 0 until grouped.length()) {
                    val group = grouped.optJSONObject(i) ?: continue
                    val groupId = group.visibleString("order_group_id")
                        ?: group.visibleString("group_id").orEmpty()
                    val ids = idArray(group.optJSONArray("options_ids") ?: group.optJSONArray("ids"))
                    val groupLabel = optionById[groupId]?.label()?.takeIf { it.isNotBlank() } ?: "Группа ${i + 1}"
                    val items = ids.map { id -> optionText(optionById[id], id) }
                    if (items.isNotEmpty()) add("$groupLabel: ${items.joinToString(", ")}")
                }
            }
        }

        "answer/inline/choice/single", "answer/gap/match/text",
        "answer/text/line_highlighting/match" -> {
            val choices = parseInlineChoices(answer)
            val selected = inlineSelections(payload)
            choices.mapNotNull { choice ->
                val optionId = selected[choice.positionId] ?: return@mapNotNull null
                val option = choice.options.firstOrNull { it.id == optionId } ?: optionById[optionId]
                "${choice.position}. ${optionText(option, optionId)}"
            }
        }

        "answer/gap/text/input" -> {
            gapAnswers(payload, answer.optJSONArray("text_position"))
                .filter { it.values.isNotEmpty() }
                .map { "${it.index + 1}. ${it.values.joinToString(" / ")}" }
        }

        "answer/gap/match/background/image/selection" -> {
            val positions = imageGapPositions(answer)
            val selected = imageGapSelection(payload, positions)
            if (selected.isNotEmpty()) listOf(selected.joinToString(", ")) else emptyList()
        }

        "answer/string/multiple" -> {
            val answers = payload.optJSONArray("answers") ?: JSONArray()
            buildList {
                for (i in 0 until answers.length()) {
                    val item = answers.optJSONObject(i) ?: continue
                    addAll(idArray(item.optJSONArray("strings")))
                }
            }
        }

        "answer/number", "answer/number/interval", "answer/string", "answer/free" -> textAnswers(payload)

        else -> resultTextValues(payload)
    }
}
