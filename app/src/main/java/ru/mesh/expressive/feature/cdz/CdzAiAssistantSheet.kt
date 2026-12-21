package ru.mesh.expressive.feature.cdz

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WarningAmber
import ru.mesh.expressive.ui.components.Button
import ru.mesh.expressive.ui.components.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import ru.mesh.expressive.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.mesh.expressive.ui.components.M3CircularWavyLoader
import ru.mesh.expressive.ui.components.M3ConnectedButtonGroup
import ru.mesh.expressive.ui.theme.ExpressiveBottomSheetShape
import ru.mesh.expressive.ui.theme.PillShape
import ru.mesh.expressive.ui.theme.expressiveSheetSegmentShape

/**
 * Единая шторка ИИ-помощника ЦДЗ, встраиваемая прямо в полноэкранное окно [CdzSolveOverlay].
 *
 * Не использует вложенное окно ModalBottomSheet, поэтому фон шторки ровно доходит до самого
 * нижнего края экрана за системным навбаром без пустой полосы под листом.
 */
@Composable
internal fun CdzAiAssistantSheet(
    visible: Boolean,
    taskCount: Int,
    unsolvedCount: Int = taskCount,
    onlyUnsolved: Boolean = false,
    onOnlyUnsolvedChange: (Boolean) -> Unit = {},
    imageCount: Int,
    preparedImagesCount: Int,
    preparingImages: Boolean,
    promptMode: CdzPromptMode,
    onPromptModeChange: (CdzPromptMode) -> Unit,
    exportFeedback: String?,
    onExport: (CdzPromptMode, CdzImageDestination) -> Unit,
    scriptText: String,
    onScriptTextChange: (String) -> Unit,
    onPasteScript: () -> Unit,
    onClearScript: () -> Unit,
    applyingScript: Boolean,
    streaming: Boolean = false,
    delayedSendStatus: String? = null,
    autoSolveDurationMinutes: Int = 0,
    onAutoSolveDurationChange: ((Int) -> Unit)? = null,
    aiGradualInsert: Boolean = false,
    onAiGradualInsertChange: ((Boolean) -> Unit)? = null,
    onRegenerateAi: (() -> Unit)? = null,
    onApplyScript: () -> Unit,
    onApplyScriptDelayed: () -> Unit = {},
    report: CdzAiBatchSaveReport?,
    onDismiss: () -> Unit,
) {
    BackHandler(enabled = visible, onBack = onDismiss)

    val scope = rememberCoroutineScope()
    val dragOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(LocalDensity.current) { 96.dp.toPx() }

    LaunchedEffect(visible) {
        if (visible) {
            dragOffsetY.snapTo(0f)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = CdzMotion.effectsFastFloat()),
            exit = fadeOut(animationSpec = CdzMotion.effectsFastFloat()),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.52f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(
                animationSpec = CdzMotion.spatialDefaultIntOffset(),
                initialOffsetY = { it },
            ) + fadeIn(animationSpec = CdzMotion.effectsFastFloat()),
            exit = slideOutVertically(
                animationSpec = CdzMotion.spatialDefaultIntOffset(),
                targetOffsetY = { it },
            ) + fadeOut(animationSpec = CdzMotion.effectsFastFloat()),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .graphicsLayer {
                        translationY = dragOffsetY.value.coerceAtLeast(0f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = ExpressiveBottomSheetShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 1f),
                tonalElevation = 6.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Зона захвата (Drag handle + свайп вниз)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (dragOffsetY.value > dismissThresholdPx) {
                                            onDismiss()
                                        } else {
                                            scope.launch {
                                                dragOffsetY.animateTo(
                                                    0f,
                                                    animationSpec = CdzMotion.spatialDefaultFloat(),
                                                )
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        scope.launch {
                                            dragOffsetY.animateTo(
                                                0f,
                                                animationSpec = CdzMotion.spatialDefaultFloat(),
                                            )
                                        }
                                    },
                                    onVerticalDrag = { _, dragAmount ->
                                        scope.launch {
                                            val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                                            dragOffsetY.snapTo(next)
                                        }
                                    },
                                )
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 32.dp, height = 4.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
                        )
                    }

                    CdzAiAssistantSheetContent(
                        taskCount = taskCount,
                        unsolvedCount = unsolvedCount,
                        onlyUnsolved = onlyUnsolved,
                        onOnlyUnsolvedChange = onOnlyUnsolvedChange,
                        imageCount = imageCount,
                        preparedImagesCount = preparedImagesCount,
                        preparingImages = preparingImages,
                        promptMode = promptMode,
                        onPromptModeChange = onPromptModeChange,
                        exportFeedback = exportFeedback,
                        onExport = onExport,
                        scriptText = scriptText,
                        onScriptTextChange = onScriptTextChange,
                        onPasteScript = onPasteScript,
                        onClearScript = onClearScript,
                        applyingScript = applyingScript,
                        streaming = streaming,
                        delayedSendStatus = delayedSendStatus,
                        autoSolveDurationMinutes = autoSolveDurationMinutes,
                        onAutoSolveDurationChange = onAutoSolveDurationChange,
                        aiGradualInsert = aiGradualInsert,
                        onAiGradualInsertChange = onAiGradualInsertChange,
                        onRegenerateAi = onRegenerateAi,
                        onApplyScript = onApplyScript,
                        onApplyScriptDelayed = onApplyScriptDelayed,
                        report = report,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CdzAiAssistantSheetContent(
    taskCount: Int,
    unsolvedCount: Int = taskCount,
    onlyUnsolved: Boolean = false,
    onOnlyUnsolvedChange: (Boolean) -> Unit = {},
    imageCount: Int,
    preparedImagesCount: Int,
    preparingImages: Boolean,
    promptMode: CdzPromptMode,
    onPromptModeChange: (CdzPromptMode) -> Unit,
    exportFeedback: String?,
    onExport: (CdzPromptMode, CdzImageDestination) -> Unit,
    scriptText: String,
    onScriptTextChange: (String) -> Unit,
    onPasteScript: () -> Unit,
    onClearScript: () -> Unit,
    applyingScript: Boolean,
    streaming: Boolean = false,
    delayedSendStatus: String? = null,
    autoSolveDurationMinutes: Int = 0,
    onAutoSolveDurationChange: ((Int) -> Unit)? = null,
    aiGradualInsert: Boolean = false,
    onAiGradualInsertChange: ((Boolean) -> Unit)? = null,
    onRegenerateAi: (() -> Unit)? = null,
    onApplyScript: () -> Unit,
    onApplyScriptDelayed: () -> Unit = {},
    report: CdzAiBatchSaveReport?,
    modifier: Modifier = Modifier,
) {
    val hasImages = imageCount > 0

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Шапка шторки
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 1f),
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.SmartToy,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ИИ-помощник ЦДЗ",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val hasPartialProgress = unsolvedCount in 1 until taskCount
                val effectiveCount = if (hasPartialProgress && onlyUnsolved) unsolvedCount else taskCount
                Text(
                    text = if (hasImages) {
                        "Заданий: $effectiveCount • Изображений: $imageCount"
                    } else {
                        "Заданий: $effectiveCount • Без изображений"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val hasPartialProgress = unsolvedCount in 1 until taskCount
        if (hasPartialProgress) {
            FilterChip(
                selected = onlyUnsolved,
                onClick = { onOnlyUnsolvedChange(!onlyUnsolved) },
                shape = PillShape,
                label = {
                    Text(
                        text = "Только нерешённые ($unsolvedCount из $taskCount)",
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
                leadingIcon = if (onlyUnsolved) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        }

        // Верхняя секция: экспорт промпта (ветвление при наличии фото)
        if (!hasImages) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AiSheetSegmentItem(
                    index = 0,
                    count = 2,
                    icon = Icons.Rounded.Description,
                    title = "Обычный промпт (решу сам)",
                    subtitle = "Читаемый текст всех заданий и вариантов для самостоятельного ввода",
                    highlighted = false,
                    enabled = !preparingImages,
                    onClick = { onExport(CdzPromptMode.NORMAL, CdzImageDestination.TEXT_ONLY) },
                )
                AiSheetSegmentItem(
                    index = 1,
                    count = 2,
                    icon = Icons.Rounded.AutoAwesome,
                    title = "Промпт со скриптом для нейронки",
                    subtitle = "Скопирует задания с JSON-схемой для автозаполнения в блоке ниже",
                    highlighted = true,
                    enabled = !preparingImages,
                    onClick = { onExport(CdzPromptMode.SCRIPT, CdzImageDestination.TEXT_ONLY) },
                )
            }
        } else {
            M3ConnectedButtonGroup(
                items = listOf(CdzPromptMode.NORMAL, CdzPromptMode.SCRIPT),
                selectedItem = promptMode,
                onItemSelected = onPromptModeChange,
                label = { mode ->
                    if (mode == CdzPromptMode.NORMAL) "Обычный промпт" else "Промпт со скриптом"
                },
                icon = { mode ->
                    if (mode == CdzPromptMode.NORMAL) Icons.Rounded.Description else Icons.Rounded.AutoAwesome
                },
                scrollable = false,
                useBackdropBlur = false,
                modifier = Modifier.fillMaxWidth(),
            )

            if (preparingImages) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        M3CircularWavyLoader(size = 20.dp)
                        Text(
                            text = "Подготовка изображений ($imageCount шт.)...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val imagesReady = !preparingImages && preparedImagesCount > 0
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AiSheetSegmentItem(
                    index = 0,
                    count = 3,
                    icon = Icons.Rounded.PhotoLibrary,
                    title = "В галерею + промпт в буфер",
                    subtitle = if (imagesReady) {
                        "Сохранит фото ($preparedImagesCount шт.) в Pictures/MeshExpressive"
                    } else if (preparingImages) {
                        "Ожидание загрузки изображений..."
                    } else {
                        "Фото не удалось скачать — используйте только текст"
                    },
                    highlighted = true,
                    enabled = imagesReady,
                    onClick = { onExport(promptMode, CdzImageDestination.GALLERY_AND_TEXT) },
                )
                AiSheetSegmentItem(
                    index = 1,
                    count = 3,
                    icon = Icons.Rounded.ContentCopy,
                    title = "В историю буфера (Gboard)",
                    subtitle = "Фото по очереди в буфер обмена, затем текст промпта",
                    highlighted = false,
                    enabled = imagesReady,
                    onClick = { onExport(promptMode, CdzImageDestination.CLIPBOARD_HISTORY) },
                )
                AiSheetSegmentItem(
                    index = 2,
                    count = 3,
                    icon = Icons.Rounded.Description,
                    title = "Только текст промпта",
                    subtitle = "Без сохранения картинок, со ссылками на фото внутри текста",
                    highlighted = false,
                    enabled = true,
                    onClick = { onExport(promptMode, CdzImageDestination.TEXT_ONLY) },
                )
            }
        }

        AnimatedVisibility(visible = !exportFeedback.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 1f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = exportFeedback.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )

        // Нижняя секция: вставка и запуск JSON-скрипта
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Автозаполнение по скрипту",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Отметит и сохранит ответы на сервере без завершения ЦДЗ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilledTonalButton(
                    onClick = onPasteScript,
                    enabled = !applyingScript && !streaming,
                    shape = PillShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentPaste,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Вставить",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (onRegenerateAi != null && scriptText.isNotBlank()) {
                    FilledTonalButton(
                        onClick = onRegenerateAi,
                        enabled = !applyingScript && !streaming,
                        shape = PillShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Повторить",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (scriptText.isNotBlank()) {
                    TextButton(
                        onClick = onClearScript,
                        enabled = !applyingScript && !streaming,
                        shape = PillShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Очистить",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = streaming) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 1f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    M3CircularWavyLoader(
                        size = 20.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "ИИ пишет ответ…",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Скрипт появляется по мере генерации",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.82f),
                        )
                    }
                }
            }
        }

        OutlinedTextField(
            value = scriptText,
            onValueChange = onScriptTextChange,
            enabled = !applyingScript,
            readOnly = streaming,
            minLines = 4,
            maxLines = 8,
            shape = RoundedCornerShape(16.dp),
            textStyle = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
            ),
            placeholder = {
                Text(
                    text = "{\"answers\": [{\"task\": 1, \"answer\": \"...\"}]}",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 1f),
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 1f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = onApplyScript,
            enabled = scriptText.isNotBlank() && !applyingScript && !streaming,
            shape = PillShape,
            contentPadding = PaddingValues(vertical = 14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (applyingScript || streaming) {
                M3CircularWavyLoader(
                    size = 20.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = when {
                        streaming -> "ИИ пишет ответ..."
                        delayedSendStatus != null -> delayedSendStatus
                        else -> "Отправка ответов..."
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Заполнить и сохранить",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (onAiGradualInsertChange != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(
                        enabled = !applyingScript && !streaming,
                        onClick = { onAiGradualInsertChange(!aiGradualInsert) },
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Вставлять ответы постепенно",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (aiGradualInsert) {
                                "Молния ИИ заполняет задания по одному, а не все сразу"
                            } else {
                                "Выключено: молния ИИ вставит и сохранит все ответы сразу"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = aiGradualInsert,
                        onCheckedChange = onAiGradualInsertChange,
                        enabled = !applyingScript && !streaming,
                    )
                }
            }
        }

        if (onAutoSolveDurationChange != null) {
            val presets = listOf(0, 2, 5, 10, 15, 30)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (aiGradualInsert) {
                        "Время постепенного заполнения"
                    } else {
                        "Время прохождения теста при отложенной отправке"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    presets.forEach { mins ->
                        val selected = autoSolveDurationMinutes == mins
                        FilterChip(
                            selected = selected,
                            onClick = { onAutoSolveDurationChange(mins) },
                            enabled = !applyingScript && !streaming,
                            shape = PillShape,
                            label = {
                                Text(
                                    text = if (mins == 0) "Авто (~15с/зад)" else "$mins мин",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }

        FilledTonalButton(
            onClick = onApplyScriptDelayed,
            enabled = scriptText.isNotBlank() && !applyingScript && !streaming,
            shape = PillShape,
            contentPadding = PaddingValues(vertical = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            if (applyingScript && delayedSendStatus != null) {
                M3CircularWavyLoader(
                    size = 18.dp,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = delayedSendStatus,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                val effectivePerTaskSec = if (autoSolveDurationMinutes > 0) {
                    ((autoSolveDurationMinutes * 60) / taskCount.coerceAtLeast(1)).coerceAtLeast(3)
                } else {
                    15
                }
                val buttonLabel = if (autoSolveDurationMinutes > 0) {
                    "Отправить за $autoSolveDurationMinutes мин (~${effectivePerTaskSec}с/зад)"
                } else {
                    "Отправить с задержкой (~15с/задание)"
                }
                Text(
                    text = buttonLabel,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        AnimatedVisibility(visible = report != null) {
            report?.let { res ->
                AiScriptReportCard(report = res)
            }
        }
    }
}

@Composable
private fun AiSheetSegmentItem(
    index: Int,
    count: Int,
    icon: ImageVector,
    title: String,
    subtitle: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val bgColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 1f)
        highlighted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 1f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
        highlighted -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val subColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        highlighted -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(expressiveSheetSegmentShape(index, count))
            .clickable(enabled = enabled, onClick = onClick),
        shape = expressiveSheetSegmentShape(index, count),
        color = bgColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (highlighted && enabled) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 1f)
                },
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (highlighted && enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            contentColor
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = subColor,
            )
        }
    }
}

@Composable
private fun AiScriptReportCard(report: CdzAiBatchSaveReport) {
    val isFatal = report.fatalError != null || report.totalAttempted == 0
    val hasWarnings = report.warnings.isNotEmpty() || report.savedCount < report.totalAttempted
    val containerColor = when {
        isFatal -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 1f)
        hasWarnings -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 1f)
        else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 1f)
    }
    val contentColor = when {
        isFatal -> MaterialTheme.colorScheme.onErrorContainer
        hasWarnings -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val icon = when {
        isFatal -> Icons.Rounded.ErrorOutline
        hasWarnings -> Icons.Rounded.WarningAmber
        else -> Icons.Rounded.CheckCircle
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = report.fatalError
                        ?: if (report.totalAttempted == 0) {
                            "Не найдено ответов для сохранения"
                        } else {
                            "Сохранено ${report.savedCount} из ${report.totalAttempted}"
                        },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                )
            }
            if (report.fatalError == null) {
                Text(
                    text = if (report.totalAttempted == 0) {
                        "Проверьте формат ответа от ИИ или настройки API в разделе Настройки > ИИ."
                    } else {
                        "Ответы отмечены в заданиях и отправлены на сервер. Само ЦДЗ не завершено."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.88f),
                )
            }
            if (report.warnings.isNotEmpty()) {
                val visible = report.warnings.take(6)
                visible.forEach { warn ->
                    Text(
                        text = "• $warn",
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor,
                    )
                }
                if (report.warnings.size > visible.size) {
                    Text(
                        text = "И ещё замечаний: ${report.warnings.size - visible.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor.copy(alpha = 0.85f),
                    )
                }
            }
        }
    }
}
