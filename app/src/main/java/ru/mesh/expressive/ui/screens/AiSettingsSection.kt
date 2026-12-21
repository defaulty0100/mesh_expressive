package ru.mesh.expressive.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import ru.mesh.expressive.ui.components.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import ru.mesh.expressive.ui.components.IconButton
import androidx.compose.material3.MaterialTheme
import ru.mesh.expressive.ui.components.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import ru.mesh.expressive.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.mesh.expressive.data.ai.AiEndpoint
import ru.mesh.expressive.data.ai.AiEndpointConfig
import ru.mesh.expressive.data.ai.isReady
import ru.mesh.expressive.data.ai.isValidAiBaseUrl
import ru.mesh.expressive.data.ai.normalizeAiBaseUrl
import ru.mesh.expressive.data.repository.AiRepository
import ru.mesh.expressive.ui.theme.PillShape
import java.util.UUID

internal fun LazyListScope.aiSettingsItems(
    config: AiEndpointConfig,
    gradualCdzInsert: Boolean = false,
    onGradualCdzInsertChange: ((Boolean) -> Unit)? = null,
    gradualCdzMinutes: Int = 0,
    onGradualCdzMinutesChange: ((Int) -> Unit)? = null,
    onAdd: () -> Unit,
    onEdit: (AiEndpoint) -> Unit,
    onDelete: (AiEndpoint) -> Unit,
    onActivate: (AiEndpoint) -> Unit,
) {
    item(key = "ai_section") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingsSectionHeader("ИИ")
            Text(
                text = "OpenAI-совместимые API для авторешения ЦДЗ. Ключи хранятся " +
                    "в зашифрованных настройках приложения. Текст заданий отправляется " +
                    "на выбранный вами сервер.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
            )

            val count = config.endpoints.size + 1
            config.endpoints.forEachIndexed { index, endpoint ->
                val active = config.activeId == endpoint.id
                ExpressiveSegmentedCard(index = index, count = count) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AiSettingsIconBadge(active = active)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = endpoint.name.ifBlank { endpoint.baseUrl },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = endpoint.baseUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (endpoint.model.isBlank()) {
                                    "Модель не выбрана"
                                } else {
                                    "Модель: ${endpoint.model}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (endpoint.model.isBlank()) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        RadioButton(
                            selected = active,
                            enabled = endpoint.isReady() || active,
                            onClick = { if (!active) onActivate(endpoint) },
                        )
                        IconButton(onClick = { onEdit(endpoint) }) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "Изменить API",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onDelete(endpoint) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Удалить API",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            ExpressiveSegmentedCard(index = config.endpoints.size, count = count) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onAdd),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AiSettingsIconBadge(active = false, add = true)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (config.endpoints.isEmpty()) "Добавить API" else "Добавить ещё API",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (config.endpoints.isEmpty()) {
                                "Без настроенного API кнопка молнии в ЦДЗ скрыта"
                            } else {
                                "Можно переключаться между несколькими провайдерами"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    if (onGradualCdzInsertChange != null) {
        item(key = "ai_gradual_cdz") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsSectionHeader("Молния ИИ в ЦДЗ")
                ExpressiveSegmentedCard(index = 0, count = 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onGradualCdzInsertChange(!gradualCdzInsert) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Вставлять ответы постепенно",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (gradualCdzInsert) {
                                    "Молния заполняет и сохраняет задания по одному, а не все сразу"
                                } else {
                                    "Выключено: молния вставит и сохранит все ответы сразу"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = gradualCdzInsert,
                            onCheckedChange = onGradualCdzInsertChange,
                        )
                    }
                }
                if (gradualCdzInsert && onGradualCdzMinutesChange != null) {
                    Text(
                        text = "Время постепенного заполнения",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, top = 4.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(0, 2, 5, 10, 15, 30).forEach { mins ->
                            FilterChip(
                                selected = gradualCdzMinutes == mins,
                                onClick = { onGradualCdzMinutesChange(mins) },
                                shape = PillShape,
                                label = {
                                    Text(
                                        text = if (mins == 0) "Авто (~15с/зад)" else "$mins мин",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiSettingsIconBadge(active: Boolean, add: Boolean = false) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(14.dp),
            color = if (active) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = when {
                        add -> Icons.Rounded.Add
                        active -> Icons.Rounded.AutoAwesome
                        else -> Icons.Rounded.SmartToy
                    },
                    contentDescription = null,
                    tint = if (active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiEndpointEditorDialog(
    existing: AiEndpoint?,
    onDismiss: () -> Unit,
    onSave: (AiEndpoint) -> Unit,
) {
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl.orEmpty()) }
    var apiKey by remember(existing?.id) { mutableStateOf(existing?.apiKey.orEmpty()) }
    var model by remember(existing?.id) { mutableStateOf(existing?.model.orEmpty()) }
    var keyVisible by remember { mutableStateOf(false) }
    var models by remember(existing?.id) { mutableStateOf<List<String>>(emptyList()) }
    var loadingModels by remember { mutableStateOf(false) }
    var modelsError by remember { mutableStateOf<String?>(null) }
    val repository = remember { AiRepository() }
    val scope = rememberCoroutineScope()

    val normalizedBase = normalizeAiBaseUrl(baseUrl)
    val baseUrlValid = isValidAiBaseUrl(baseUrl)
    val canSave = name.isNotBlank() && baseUrlValid && model.isNotBlank()

    fun loadModels() {
        if (loadingModels || !baseUrlValid) return
        loadingModels = true
        modelsError = null
        scope.launch {
            val result = repository.listModels(
                AiEndpoint(
                    name = name,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                ),
            )
            val loaded = result.getOrNull()
            if (loaded == null) {
                modelsError = result.exceptionOrNull()?.message ?: "Не удалось получить модели"
            } else {
                models = loaded
                modelsError = if (loaded.isEmpty()) {
                    "Сервер не вернул модели. Введите идентификатор вручную."
                } else {
                    null
                }
            }
            loadingModels = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.SmartToy,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp),
            )
        },
        title = {
            Text(
                text = if (existing == null) "Новый API" else "Настроить API",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Нужен OpenAI-совместимый base URL. Если провайдер требует " +
                        "путь /v1, укажите его в адресе.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    placeholder = { Text("Мой API") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    placeholder = { Text("https://api.example.com/v1") },
                    isError = baseUrl.isNotBlank() && !baseUrlValid,
                    supportingText = if (baseUrl.isNotBlank() && !baseUrlValid) {
                        { Text("Укажите корректный адрес, например https://api.deepseek.com/v1") }
                    } else {
                        null
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API-ключ") },
                    placeholder = { Text("Можно оставить пустым для локального сервера") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = if (keyVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { keyVisible = !keyVisible }) {
                            Icon(
                                imageVector = if (keyVisible) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (keyVisible) "Скрыть ключ" else "Показать ключ",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Модель",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedButton(
                        onClick = ::loadModels,
                        enabled = normalizedBase.isNotBlank() && !loadingModels,
                        shape = PillShape,
                    ) {
                        if (loadingModels) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (loadingModels) "Загрузка" else "Из /models")
                    }
                }
                OutlinedTextField(
                    value = model,
                    onValueChange = {
                        model = it
                        modelsError = null
                    },
                    label = { Text("Идентификатор модели") },
                    placeholder = { Text("Введите модель вручную") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                modelsError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (models.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        models.forEach { id ->
                            FilterChip(
                                selected = model == id,
                                onClick = {
                                    model = id
                                    modelsError = null
                                },
                                label = { Text(id, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                shape = PillShape,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        AiEndpoint(
                            id = existing?.id ?: UUID.randomUUID().toString(),
                            name = name,
                            baseUrl = normalizedBase,
                            apiKey = apiKey,
                            model = model,
                        ),
                    )
                },
                enabled = canSave,
                shape = PillShape,
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
    )
}

@Composable
internal fun AiEndpointDeleteDialog(
    endpoint: AiEndpoint,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(32.dp),
            )
        },
        title = { Text("Удалить API?", fontWeight = FontWeight.Bold) },
        text = {
            Text("«${endpoint.name.ifBlank { endpoint.baseUrl }}» будет удалён вместе с ключом.")
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = PillShape,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text("Удалить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
    )
}
