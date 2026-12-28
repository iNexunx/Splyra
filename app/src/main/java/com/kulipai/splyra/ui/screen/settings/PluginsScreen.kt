package com.kulipai.splyra.ui.screen.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kulipai.splyra.R
import com.kulipai.splyra.runtime.HostSandboxRunner
import com.kulipai.splyra.runtime.PluginConfigStore
import com.kulipai.splyra.runtime.PluginHelperManager
import com.kulipai.splyra.runtime.PluginInfo
import com.kulipai.splyra.runtime.PluginManager
import com.kulipai.splyra.runtime.PluginManifestParser
import com.kulipai.splyra.runtime.PluginUiPageContribution
import com.kulipai.splyra.runtime.PluginUpdateChecker
import com.kulipai.splyra.runtime.PluginUpdateResult
import com.kulipai.splyra.runtime.RootAppController
import com.kulipai.splyra.ui.components.LocalSplyraToast
import com.kulipai.splyra.ui.components.SplyraFrostedSubpageScaffold
import com.kulipai.splyra.ui.components.SplyraSheet
import com.kulipai.splyra.ui.components.SplyraSheetCard
import com.kulipai.splyra.ui.components.SplyraSheetPickerRow
import com.kulipai.splyra.ui.components.liquid.LiquidIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

private const val UI_PAGE_JSON_MARKER = "__SPLYRA_UIPAGE_JSON__:"

private data class ParsedUiPageItem(
    val type: String, // "text" | "kv" | "button"
    val label: String,
    val value: String,
    val action: String,
)

private data class ParsedUiPageSection(
    val title: String,
    val items: List<ParsedUiPageItem>,
)

private data class ParsedUiPageResult(
    val title: String = "",
    val sections: List<ParsedUiPageSection> = emptyList(),
    val consoleText: String = "",
    val errorText: String = "",
)

@Composable
fun PluginsScreen(
    onBack: () -> Unit,
    enableBackHandler: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = LocalSplyraToast.current
    val colors = MiuixTheme.colorScheme

    var plugins by remember { mutableStateOf<List<PluginInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var checkingUpdates by remember { mutableStateOf(false) }
    var updatingPluginId by remember { mutableStateOf<String?>(null) }
    var updateResults by remember { mutableStateOf<Map<String, PluginUpdateResult>>(emptyMap()) }
    var selectedDetailPlugin by remember { mutableStateOf<PluginInfo?>(null) }
    var activeUiPage by remember { mutableStateOf<Pair<PluginInfo, PluginUiPageContribution>?>(null) }

    fun refreshPlugins() {
        isLoading = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                PluginManager.listPlugins(context)
            }
            plugins = loaded
            selectedDetailPlugin?.let { sel ->
                selectedDetailPlugin = loaded.firstOrNull {
                    it.pluginId.equals(sel.pluginId, ignoreCase = true) &&
                        it.moduleName.equals(sel.moduleName, ignoreCase = true)
                } ?: sel
            }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        refreshPlugins()
    }

    val importPluginLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    PluginManager.importPluginFromUri(context, uri)
                }
                res.onSuccess { info ->
                    refreshPlugins()
                    toast.success(context.getString(R.string.settings_plugins_import_ok, info.moduleName))
                }.onFailure { err ->
                    toast.error(context.getString(R.string.settings_plugins_import_fail, err.message ?: ""))
                }
            }
        }
    }

    fun launchImportPicker() {
        importPluginLauncher.launch(
            arrayOf(
                "*/*",
                "application/octet-stream",
                "application/zip",
                "application/x-zip-compressed",
            ),
        )
    }

    fun openReleasesUrl(url: String) {
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!opened) {
            toast.error(context.getString(R.string.plugins_open_url_fail))
        }
    }

    fun removePlugin(plugin: PluginInfo) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                PluginManager.removePlugin(context, plugin)
            }
            if (ok) {
                if (selectedDetailPlugin?.pluginId.equals(plugin.pluginId, ignoreCase = true)) {
                    selectedDetailPlugin = null
                }
                refreshPlugins()
                toast.info(context.getString(R.string.settings_plugins_removed, plugin.moduleName))
            } else {
                toast.error(context.getString(R.string.settings_plugins_remove_fail))
            }
        }
    }

    fun togglePluginEnabled(plugin: PluginInfo, enabled: Boolean) {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                PluginManager.setPluginEnabled(context, plugin.pluginId, enabled)
            }
            res.onSuccess { updated ->
                refreshPlugins()
                toast.info(
                    context.getString(
                        if (enabled) R.string.plugins_enabled_toast else R.string.plugins_disabled_toast,
                        updated.name.ifBlank { updated.moduleName },
                    ),
                )
            }.onFailure { err ->
                toast.error(err.message ?: context.getString(R.string.plugins_toggle_fail))
            }
        }
    }

    fun checkSingleUpdate(pluginId: String, repo: String, currentVersion: String, assetPattern: String = "") {
        if (checkingUpdates || repo.isBlank()) return
        checkingUpdates = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                PluginUpdateChecker.checkGitHubRelease(
                    pluginId = pluginId,
                    repo = repo,
                    currentVersion = currentVersion,
                    assetPattern = assetPattern,
                )
            }
            updateResults = updateResults + (pluginId.lowercase() to res)
            checkingUpdates = false
            when {
                res.error.isNotBlank() -> toast.error(context.getString(R.string.plugins_updates_error, res.error))
                res.hasUpdate -> toast.info(context.getString(R.string.plugins_updates_found, 1))
                else -> toast.success(context.getString(R.string.plugins_updates_none))
            }
        }
    }

    fun installUpdate(update: PluginUpdateResult) {
        if (updatingPluginId != null) return
        if (update.downloadUrl.isBlank()) {
            if (update.releaseUrl.isNotBlank()) openReleasesUrl(update.releaseUrl)
            return
        }
        updatingPluginId = update.pluginId.lowercase()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                PluginUpdateChecker.downloadAndInstallUpdate(
                    context = context,
                    downloadUrl = update.downloadUrl,
                    assetName = update.assetName,
                )
            }
            updatingPluginId = null
            res.onSuccess { info ->
                updateResults = updateResults + (
                    update.pluginId.lowercase() to update.copy(
                        currentVersion = info.version,
                        hasUpdate = false,
                    )
                    )
                refreshPlugins()
                toast.success(
                    context.getString(
                        R.string.plugins_update_ok,
                        info.name.ifBlank { info.moduleName },
                        info.version.ifBlank { update.latestVersion },
                    ),
                )
            }.onFailure { err ->
                toast.error(context.getString(R.string.plugins_update_fail, err.message ?: ""))
            }
        }
    }

    BackHandler(enabled = enableBackHandler) {
        onBack()
    }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val toolbarButtonFill = colors.onSurface.copy(alpha = 0.06f)
    val installedPlugins = remember(plugins) {
        plugins
            .filter { it.installed }
            .sortedWith(
                compareByDescending<PluginInfo> { it.enabled }
                    .thenBy { it.name.ifBlank { it.moduleName }.lowercase() },
            )
    }
    val subtitle = if (installedPlugins.isNotEmpty()) {
        stringResource(R.string.plugins_installed_count_subtitle, installedPlugins.size)
    } else {
        null
    }

    SplyraFrostedSubpageScaffold(
        title = stringResource(R.string.plugins_page_title),
        subtitle = subtitle,
        onBack = onBack,
        backContentDescription = stringResource(R.string.about_back),
        actions = { kyantBackdrop ->
            LiquidIconButton(
                onClick = { if (!isLoading) refreshPlugins() },
                backdrop = kyantBackdrop,
                size = 38.dp,
                showBorder = false,
                surfaceColor = toolbarButtonFill,
            ) {
                Icon(
                    imageVector = MiuixIcons.Refresh,
                    contentDescription = stringResource(R.string.settings_plugins_refresh),
                    modifier = Modifier.size(19.dp),
                    tint = colors.onSurface,
                )
            }
        },
        overlayContent = {
            // KernelSU-style floating + action button to import / overwrite .zip or .so plugins
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 20.dp, bottom = 20.dp)
                    .size(56.dp)
                    .shadow(elevation = 6.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(colors.primary)
                    .clickable(onClick = { launchImportPicker() }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MiuixIcons.Add,
                    contentDescription = stringResource(R.string.plugins_import_action),
                    modifier = Modifier.size(26.dp),
                    tint = colors.onPrimary,
                )
            }
        },
    ) { topBarPadding ->
        if (installedPlugins.isEmpty() && !isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topBarPadding, bottom = navBarBottom + 88.dp, start = 32.dp, end = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(colors.onSurface.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Add,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = colors.onSurfaceVariantSummary,
                        )
                    }
                    Text(
                        text = stringResource(R.string.plugins_empty_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.plugins_empty_hint),
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topBarPadding + 8.dp, bottom = navBarBottom + 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(
                    items = installedPlugins,
                    key = { "${it.pluginId}_${it.moduleName}_${it.path}" },
                ) { plugin ->
                    val updKey = plugin.pluginId.lowercase()
                    val updateInfo = updateResults[updKey]
                    val isUpdating = updatingPluginId == updKey
                    PluginCard(
                        plugin = plugin,
                        updateResult = updateInfo,
                        isUpdating = isUpdating,
                        onOpenDetails = { selectedDetailPlugin = plugin },
                        onOpenUiPage = { page -> activeUiPage = plugin to page },
                        onUpdate = { if (updateInfo != null) installUpdate(updateInfo) },
                        onToggleEnabled = { checked -> togglePluginEnabled(plugin, checked) },
                        onRemove = { removePlugin(plugin) },
                    )
                }
            }
        }
    }

    selectedDetailPlugin?.let { detail ->
        val updKey = detail.pluginId.lowercase()
        val updateInfo = updateResults[updKey]
        val repo = detail.update.repo.ifBlank { detail.repository }
        PluginDetailSheet(
            show = true,
            plugin = detail,
            updateResult = updateInfo,
            checkingUpdates = checkingUpdates,
            isUpdating = updatingPluginId == updKey,
            onDismiss = { selectedDetailPlugin = null },
            onCheckUpdate = {
                checkSingleUpdate(detail.pluginId, repo, detail.version, detail.update.assetPattern)
            },
            onInstallUpdate = {
                if (updateInfo != null) installUpdate(updateInfo)
            },
            onOpenReleases = { url -> openReleasesUrl(url) },
            onOpenUiPage = { page -> activeUiPage = detail to page },
            onChanged = { refreshPlugins() },
        )
    }

    activeUiPage?.let { (plugin, page) ->
        PluginUiPageSheet(
            show = true,
            plugin = plugin,
            page = page,
            onDismiss = { activeUiPage = null },
        )
    }
}

@Composable
private fun pluginKindLabel(kind: String): String = when (kind.lowercase()) {
    "lua" -> stringResource(R.string.plugins_kind_lua)
    "hybrid" -> stringResource(R.string.plugins_kind_hybrid)
    else -> stringResource(R.string.plugins_kind_native)
}

@Composable
private fun PluginCapabilityChip(label: String, highlighted: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (highlighted) colors.primary.copy(alpha = 0.14f) else colors.onSurface.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = if (highlighted) colors.primary else colors.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun CompactActionPill(
    label: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val bg = when {
        primary -> colors.primary.copy(alpha = if (enabled) 0.14f else 0.06f)
        else -> colors.onSurface.copy(alpha = if (enabled) 0.07f else 0.04f)
    }
    val fg = when {
        !enabled -> colors.onSurfaceVariantSummary.copy(alpha = 0.5f)
        primary -> colors.primary
        else -> colors.onSurface
    }
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun PluginCard(
    plugin: PluginInfo,
    updateResult: PluginUpdateResult?,
    isUpdating: Boolean,
    onOpenDetails: () -> Unit,
    onOpenUiPage: (PluginUiPageContribution) -> Unit,
    onUpdate: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val canRemove = plugin.installed && (plugin.source == "imported" || plugin.source == "user")
    val hasUpdate = plugin.installed && updateResult?.hasUpdate == true
    val versionStr = plugin.version.takeIf { it.isNotBlank() }?.let { "v$it" } ?: "—"
    val metaLine = buildList {
        add(versionStr)
        add(pluginKindLabel(plugin.kind))
        if (plugin.author.isNotBlank()) add(plugin.author)
    }.joinToString(" · ")
    val titleText = plugin.name.ifBlank { plugin.moduleName }
    val firstUiPage = if (plugin.enabled) plugin.uiPages.firstOrNull() else null

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clickable(onClick = onOpenDetails),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = titleText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (plugin.enabled) colors.onSurface else colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metaLine,
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (plugin.hasManifest) {
                    Switch(
                        checked = plugin.enabled,
                        onCheckedChange = onToggleEnabled,
                    )
                }
            }

            if (plugin.description.isNotBlank()) {
                Text(
                    text = plugin.description,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (plugin.error.isNotBlank()) {
                Text(
                    text = plugin.error,
                    fontSize = 11.sp,
                    color = colors.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!plugin.enabled) {
                    PluginCapabilityChip(stringResource(R.string.plugins_status_disabled))
                } else if (hasUpdate && updateResult != null) {
                    PluginCapabilityChip(
                        label = "v${plugin.version} → v${updateResult.latestVersion}",
                        highlighted = true,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (hasUpdate) {
                    CompactActionPill(
                        label = stringResource(
                            if (isUpdating) R.string.plugins_updating else R.string.plugins_update_action,
                        ),
                        primary = true,
                        enabled = !isUpdating,
                        onClick = onUpdate,
                    )
                } else if (firstUiPage != null) {
                    CompactActionPill(
                        label = stringResource(R.string.plugins_open_page),
                        primary = true,
                        onClick = { onOpenUiPage(firstUiPage) },
                    )
                }
                CompactActionPill(
                    label = stringResource(R.string.plugins_details_action),
                    onClick = onOpenDetails,
                )
                if (canRemove) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(colors.onSurface.copy(alpha = 0.06f))
                            .clickable(onClick = onRemove),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Delete,
                            contentDescription = stringResource(R.string.settings_plugins_remove),
                            modifier = Modifier.size(16.dp),
                            tint = colors.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailKvRow(label: String, value: String, monospace: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = colors.onSurfaceVariantSummary,
            modifier = Modifier.weight(0.36f),
        )
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            color = colors.onSurface,
            modifier = Modifier.weight(0.64f),
        )
    }
}

@Composable
private fun PluginDetailSheet(
    show: Boolean,
    plugin: PluginInfo,
    updateResult: PluginUpdateResult?,
    checkingUpdates: Boolean,
    isUpdating: Boolean,
    onDismiss: () -> Unit,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenReleases: (String) -> Unit,
    onOpenUiPage: (PluginUiPageContribution) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = LocalSplyraToast.current
    val colors = MiuixTheme.colorScheme
    val repo = plugin.update.repo.ifBlank { plugin.repository }
    var runningHelpers by remember(plugin.pluginId) {
        mutableStateOf<List<com.kulipai.splyra.runtime.HelperSessionInfo>>(emptyList())
    }
    var helperBusyId by remember(plugin.pluginId) { mutableStateOf<String?>(null) }

    LaunchedEffect(plugin.pluginId, plugin.helpers) {
        if (plugin.helpers.isNotEmpty() && plugin.installed) {
            runningHelpers = withContext(Dispatchers.IO) {
                PluginHelperManager.listHelpers(context).filter {
                    it.pluginId.equals(plugin.pluginId, ignoreCase = true)
                }
            }
        }
    }

    val stringValues = remember(plugin.pluginId, plugin.configFields) {
        mutableStateMapOf<String, String>()
    }
    val boolValues = remember(plugin.pluginId, plugin.configFields) {
        mutableStateMapOf<String, Boolean>()
    }

    LaunchedEffect(plugin.pluginId, plugin.configFields) {
        stringValues.clear()
        boolValues.clear()
        if (plugin.configFields.isNotEmpty()) {
            val effective = withContext(Dispatchers.IO) {
                PluginManager.loadPluginConfig(context, plugin.pluginId, plugin.configFields)
            }
            for (field in plugin.configFields) {
                if (field.type == "boolean") {
                    boolValues[field.key] = (effective[field.key] as? Boolean) ?: field.defaultBool
                } else {
                    stringValues[field.key] = effective[field.key]?.toString() ?: field.defaultValue
                }
            }
        }
    }

    fun saveConfig() {
        val out = LinkedHashMap<String, Any>()
        for (field in plugin.configFields) {
            when (field.type) {
                "boolean" -> out[field.key] = boolValues[field.key] ?: field.defaultBool
                "integer" -> {
                    val raw = stringValues[field.key].orEmpty().trim()
                    val num = raw.toLongOrNull()
                    if (num == null) {
                        toast.error(context.getString(R.string.plugins_config_invalid_number, field.title))
                        return
                    }
                    if ((field.minimum != null && num < field.minimum) ||
                        (field.maximum != null && num > field.maximum)
                    ) {
                        toast.error(context.getString(R.string.plugins_config_range_error, field.title))
                        return
                    }
                    out[field.key] = num
                }
                "number" -> {
                    val raw = stringValues[field.key].orEmpty().trim()
                    val num = raw.toDoubleOrNull()
                    if (num == null || num.isNaN()) {
                        toast.error(context.getString(R.string.plugins_config_invalid_number, field.title))
                        return
                    }
                    if ((field.minimum != null && num < field.minimum) ||
                        (field.maximum != null && num > field.maximum)
                    ) {
                        toast.error(context.getString(R.string.plugins_config_range_error, field.title))
                        return
                    }
                    out[field.key] = num
                }
                else -> out[field.key] = stringValues[field.key].orEmpty()
            }
        }
        PluginManager.savePluginConfig(context, plugin.pluginId, out)
        toast.success(context.getString(R.string.plugins_config_saved))
    }

    fun resetConfig() {
        PluginManager.resetPluginConfig(context, plugin.pluginId)
        for (field in plugin.configFields) {
            if (field.type == "boolean") {
                boolValues[field.key] = field.defaultBool
            } else {
                stringValues[field.key] = field.defaultValue
            }
        }
        toast.info(context.getString(R.string.plugins_config_reset_ok))
    }

    SplyraSheet(
        show = show,
        title = plugin.name.ifBlank { plugin.moduleName },
        summary = "${plugin.pluginId} · v${plugin.version.ifBlank { "—" }}",
        onDismissRequest = onDismiss,
        allowExpand = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (plugin.uiPages.isNotEmpty()) {
                SmallTitle(text = stringResource(R.string.plugins_detail_ui_pages))
                SplyraSheetCard {
                    plugin.uiPages.forEachIndexed { idx, page ->
                        if (idx > 0) HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenUiPage(page) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = page.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = page.entry,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.onSurfaceVariantSummary,
                                )
                            }
                            TextButton(
                                text = stringResource(R.string.plugins_open_page),
                                onClick = { onOpenUiPage(page) },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                minHeight = 32.dp,
                            )
                        }
                    }
                }
            }

            if (plugin.configFields.isNotEmpty()) {
                SmallTitle(text = stringResource(R.string.plugins_detail_config))
                SplyraSheetCard {
                    plugin.configFields.forEachIndexed { idx, field ->
                        if (idx > 0) HorizontalDivider()
                        when {
                            field.type == "boolean" -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = field.title,
                                            fontSize = 14.sp,
                                            color = colors.onSurface,
                                        )
                                        if (field.description.isNotBlank()) {
                                            Text(
                                                text = field.description,
                                                fontSize = 11.sp,
                                                color = colors.onSurfaceVariantSummary,
                                            )
                                        }
                                    }
                                    Switch(
                                        checked = boolValues[field.key] ?: field.defaultBool,
                                        onCheckedChange = { boolValues[field.key] = it },
                                    )
                                }
                            }
                            field.enumValues.isNotEmpty() -> {
                                SplyraSheetPickerRow(
                                    title = field.title,
                                    options = field.enumValues,
                                    selected = stringValues[field.key] ?: field.defaultValue,
                                    optionLabel = { it },
                                    onSelect = { stringValues[field.key] = it },
                                )
                            }
                            else -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    TextField(
                                        value = stringValues[field.key] ?: field.defaultValue,
                                        onValueChange = { stringValues[field.key] = it },
                                        label = field.title,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (field.description.isNotBlank()) {
                                        Text(
                                            text = field.description,
                                            fontSize = 11.sp,
                                            color = colors.onSurfaceVariantSummary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        text = stringResource(R.string.plugins_config_save),
                        onClick = { saveConfig() },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = stringResource(R.string.plugins_config_reset),
                        onClick = { resetConfig() },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if ('/' in repo) {
                SmallTitle(text = stringResource(R.string.plugins_detail_updates))
                SplyraSheetCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val statusText = when {
                            updateResult == null -> stringResource(R.string.plugins_detail_not_checked)
                            updateResult.error.isNotBlank() -> updateResult.error
                            updateResult.hasUpdate -> stringResource(R.string.plugins_detail_latest_ver, updateResult.latestVersion)
                            else -> stringResource(
                                R.string.plugins_detail_up_to_date,
                                updateResult.latestVersion.ifBlank { plugin.version },
                            )
                        }
                        Text(
                            text = statusText,
                            fontSize = 13.sp,
                            color = if (updateResult?.error?.isNotBlank() == true) colors.error else colors.onSurface,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(
                                text = stringResource(
                                    if (checkingUpdates) R.string.plugins_checking_updates else R.string.plugins_check_updates,
                                ),
                                onClick = onCheckUpdate,
                                enabled = !checkingUpdates,
                                modifier = Modifier.weight(1f),
                                minHeight = 34.dp,
                            )
                            if (updateResult?.hasUpdate == true) {
                                TextButton(
                                    text = stringResource(
                                        if (isUpdating) R.string.plugins_updating else R.string.plugins_update_action,
                                    ),
                                    onClick = onInstallUpdate,
                                    enabled = !isUpdating,
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    modifier = Modifier.weight(1f),
                                    minHeight = 34.dp,
                                )
                            } else {
                                TextButton(
                                    text = stringResource(R.string.plugins_releases_btn),
                                    onClick = {
                                        onOpenReleases(
                                            updateResult?.releaseUrl?.ifBlank { "https://github.com/$repo/releases" }
                                                ?: "https://github.com/$repo/releases",
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    minHeight = 34.dp,
                                )
                            }
                        }
                    }
                }
            }

            val highRiskPerms = plugin.permissions.filter { it in PluginManifestParser.HIGH_RISK_PERMISSIONS }
            val needsRootCheck = highRiskPerms.any { it.equals("root.exec", ignoreCase = true) }
            var hostRootReady by remember(plugin.pluginId, needsRootCheck) { mutableStateOf<Boolean?>(null) }
            var checkingHostRoot by remember(plugin.pluginId, needsRootCheck) { mutableStateOf(false) }

            LaunchedEffect(plugin.pluginId, needsRootCheck) {
                if (needsRootCheck) {
                    checkingHostRoot = true
                    hostRootReady = withContext(Dispatchers.IO) {
                        RootAppController.ensureRootAccess(context).granted
                    }
                    checkingHostRoot = false
                }
            }

            if (highRiskPerms.isNotEmpty() && plugin.installed && plugin.hasManifest) {
                SmallTitle(text = stringResource(R.string.plugins_detail_high_risk_perms))
                SplyraSheetCard {
                    if (needsRootCheck) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = when (hostRootReady) {
                                    true -> stringResource(R.string.plugins_host_root_ready)
                                    false -> stringResource(R.string.plugins_host_root_missing)
                                    null -> "…"
                                },
                                fontSize = 12.sp,
                                color = if (hostRootReady == true) colors.primary else colors.onSurfaceVariantSummary,
                                modifier = Modifier.weight(1f),
                            )
                            CompactActionPill(
                                label = stringResource(R.string.plugins_host_root_recheck),
                                enabled = !checkingHostRoot,
                                onClick = {
                                    checkingHostRoot = true
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            RootAppController.probeRoot(context)
                                        }
                                        hostRootReady = res.granted
                                        checkingHostRoot = false
                                        if (!res.granted) {
                                            toast.error(res.detail)
                                        }
                                    }
                                },
                            )
                        }
                        HorizontalDivider()
                    }
                    highRiskPerms.forEachIndexed { idx, perm ->
                        if (idx > 0) HorizontalDivider()
                        val granted = plugin.grantedPermissions.any { it.equals(perm, ignoreCase = true) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = perm,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = granted,
                                onCheckedChange = { checked ->
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            PluginManager.setPluginPermission(context, plugin.pluginId, perm, checked)
                                        }
                                        res.onSuccess {
                                            onChanged()
                                            toast.info(
                                                context.getString(
                                                    if (checked) R.string.plugins_perm_granted_toast else R.string.plugins_perm_revoked_toast,
                                                    perm,
                                                ),
                                            )
                                        }.onFailure { err ->
                                            toast.error(err.message ?: perm)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (plugin.helpers.isNotEmpty() && plugin.installed) {
                SmallTitle(text = stringResource(R.string.plugins_detail_helpers))
                SplyraSheetCard {
                    plugin.helpers.forEachIndexed { idx, helper ->
                        if (idx > 0) HorizontalDivider()
                        val session = runningHelpers.firstOrNull { it.helperId.equals(helper.id, ignoreCase = true) && it.running }
                        val busy = helperBusyId == helper.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${helper.id} (${helper.privilege} · ${helper.lifecycle})",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = if (session != null) {
                                        stringResource(R.string.plugins_helper_running, session.pid)
                                    } else {
                                        stringResource(R.string.plugins_helper_stopped)
                                    },
                                    fontSize = 11.sp,
                                    color = if (session != null) colors.primary else colors.onSurfaceVariantSummary,
                                )
                            }
                            TextButton(
                                text = stringResource(
                                    if (session != null) R.string.plugins_helper_stop else R.string.plugins_helper_start,
                                ),
                                enabled = !busy,
                                onClick = {
                                    helperBusyId = helper.id
                                    scope.launch {
                                        if (session != null) {
                                            withContext(Dispatchers.IO) {
                                                PluginHelperManager.stopHelper(plugin.pluginId, helper.id)
                                            }
                                            toast.info(context.getString(R.string.plugins_helper_stopped_toast, helper.id))
                                        } else {
                                            val res = withContext(Dispatchers.IO) {
                                                PluginHelperManager.startHelper(context, plugin.pluginId, helper.id)
                                            }
                                            res.onSuccess {
                                                toast.success(context.getString(R.string.plugins_helper_started_toast, helper.id))
                                            }.onFailure { err ->
                                                toast.error(err.message ?: helper.id)
                                            }
                                        }
                                        runningHelpers = withContext(Dispatchers.IO) {
                                            PluginHelperManager.listHelpers(context).filter {
                                                it.pluginId.equals(plugin.pluginId, ignoreCase = true)
                                            }
                                        }
                                        helperBusyId = null
                                    }
                                },
                                colors = if (session == null) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
                                minHeight = 32.dp,
                            )
                        }
                    }
                }
            }

            SmallTitle(text = stringResource(R.string.plugins_detail_metadata))
            SplyraSheetCard {
                DetailKvRow(stringResource(R.string.plugins_detail_id), plugin.pluginId, monospace = true)
                HorizontalDivider()
                DetailKvRow(stringResource(R.string.plugins_detail_module), plugin.moduleName, monospace = true)
                if (plugin.author.isNotBlank()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_author), plugin.author)
                }
                if (plugin.license.isNotBlank()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_license), plugin.license)
                }
                if (plugin.repository.isNotBlank()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_repo), plugin.repository, monospace = true)
                }
                HorizontalDivider()
                DetailKvRow(stringResource(R.string.plugins_detail_modes), plugin.modes.joinToString(", "))
                if (plugin.capabilities.isNotEmpty()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_capabilities), plugin.capabilities.joinToString(", "))
                }
                if (plugin.permissions.isNotEmpty()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_permissions), plugin.permissions.joinToString(", "))
                }
                if (plugin.stubs.isNotEmpty()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_stubs), plugin.stubs.joinToString(", "), monospace = true)
                }
                if (plugin.installDir.isNotBlank()) {
                    HorizontalDivider()
                    DetailKvRow(stringResource(R.string.plugins_detail_install_dir), plugin.installDir, monospace = true)
                }
            }
        }
    }
}

private fun escapeLuaString(raw: String): String = buildString(raw.length + 8) {
    for (ch in raw) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(ch)
        }
    }
}

private fun parseUiPageResult(output: String, logLines: List<String>, error: String): ParsedUiPageResult {
    val allTextLines = buildList {
        addAll(logLines)
        if (output.isNotBlank()) addAll(output.lines())
    }
    var jsonPayload: String? = null
    val consoleLines = mutableListOf<String>()
    for (line in allTextLines) {
        if (line.startsWith(UI_PAGE_JSON_MARKER)) {
            jsonPayload = line.removePrefix(UI_PAGE_JSON_MARKER).trim()
        } else if (line.isNotBlank()) {
            consoleLines.add(line)
        }
    }
    if (jsonPayload.isNullOrBlank()) {
        return ParsedUiPageResult(
            consoleText = consoleLines.joinToString("\n"),
            errorText = error,
        )
    }
    val obj = runCatching { JSONObject(jsonPayload) }.getOrNull()
        ?: return ParsedUiPageResult(consoleText = consoleLines.joinToString("\n"), errorText = error)
    val title = obj.optString("title", "")
    val sectionsArr = obj.optJSONArray("sections") ?: JSONArray()
    val sections = ArrayList<ParsedUiPageSection>(sectionsArr.length())
    for (i in 0 until sectionsArr.length()) {
        val secObj = sectionsArr.optJSONObject(i) ?: continue
        val secTitle = secObj.optString("title", "")
        val itemsArr = secObj.optJSONArray("items") ?: JSONArray()
        val items = ArrayList<ParsedUiPageItem>(itemsArr.length())
        for (j in 0 until itemsArr.length()) {
            val itObj = itemsArr.optJSONObject(j) ?: continue
            items.add(
                ParsedUiPageItem(
                    type = itObj.optString("type", "text").lowercase(),
                    label = itObj.optString("label", ""),
                    value = itObj.optString("value", ""),
                    action = itObj.optString("action", ""),
                ),
            )
        }
        sections.add(ParsedUiPageSection(secTitle, items))
    }
    return ParsedUiPageResult(
        title = title,
        sections = sections,
        consoleText = consoleLines.joinToString("\n"),
        errorText = error,
    )
}

@Composable
private fun PluginUiPageSheet(
    show: Boolean,
    plugin: PluginInfo,
    page: PluginUiPageContribution,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(ParsedUiPageResult()) }

    fun executePage(action: String? = null) {
        if (running) return
        running = true
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                val baseDir = plugin.installDir.ifBlank {
                    File(PluginManager.installedRoot(context), plugin.pluginId).absolutePath
                }
                val entryFile = File(baseDir, page.entry)
                if (!entryFile.isFile) {
                    return@withContext ParsedUiPageResult(
                        errorText = context.getString(R.string.plugins_uipage_missing, page.entry),
                    )
                }
                val cfgMap = PluginManager.loadPluginConfig(context, plugin.pluginId, plugin.configFields)
                val cfgJson = PluginConfigStore.toJsonString(cfgMap)
                val assetsPath = File(baseDir, "assets").absolutePath
                val cfgPath = PluginManager.configFile(context, plugin.pluginId).absolutePath
                val actionExpr = if (action.isNullOrBlank()) "nil" else "\"${escapeLuaString(action)}\""
                val bootstrap = """
                    local _Json = require("Json")
                    local _ctx = {
                        pluginId = "${escapeLuaString(plugin.pluginId)}",
                        installDir = "${escapeLuaString(baseDir)}",
                        assetsDir = "${escapeLuaString(assetsPath)}",
                        configPath = "${escapeLuaString(cfgPath)}",
                        config = _Json.decode("${escapeLuaString(cfgJson)}") or {},
                        action = $actionExpr,
                    }
                    local _fn, _lerr = loadfile("${escapeLuaString(entryFile.absolutePath)}")
                    if not _fn then error(_lerr) end
                    local _res = _fn(_ctx)
                    if type(_res) == "table" then
                        print("$UI_PAGE_JSON_MARKER" .. _Json.encode(_res))
                    end
                """.trimIndent()
                val evalRes = HostSandboxRunner.evalDetailed(context, bootstrap)
                parseUiPageResult(evalRes.output, evalRes.logs.map { it.msg }, evalRes.error)
            }
            result = parsed
            running = false
        }
    }

    LaunchedEffect(plugin.pluginId, page.entry) {
        executePage(null)
    }

    SplyraSheet(
        show = show,
        title = result.title.ifBlank { page.title },
        summary = "${plugin.name.ifBlank { plugin.moduleName }} · ${page.entry}",
        onDismissRequest = onDismiss,
        allowExpand = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (running) {
                Text(
                    text = stringResource(R.string.plugins_uipage_running),
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }

            if (result.errorText.isNotBlank()) {
                SplyraSheetCard {
                    Text(
                        text = result.errorText,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.error,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }

            for (section in result.sections) {
                if (section.title.isNotBlank()) {
                    SmallTitle(text = section.title)
                }
                SplyraSheetCard {
                    section.items.forEachIndexed { idx, item ->
                        if (idx > 0) HorizontalDivider()
                        when (item.type) {
                            "kv" -> DetailKvRow(item.label, item.value)
                            "button" -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(
                                        text = item.label.ifBlank { item.action },
                                        onClick = { executePage(item.action) },
                                        enabled = !running,
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                        modifier = Modifier.fillMaxWidth(),
                                        minHeight = 36.dp,
                                    )
                                }
                            }
                            else -> {
                                Text(
                                    text = item.value.ifBlank { item.label },
                                    fontSize = 13.sp,
                                    color = colors.onSurface,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (result.consoleText.isNotBlank()) {
                SmallTitle(text = stringResource(R.string.plugins_uipage_output))
                SplyraSheetCard {
                    Text(
                        text = result.consoleText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.onSurface,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }

            if (!running && result.sections.isEmpty() && result.consoleText.isBlank() && result.errorText.isBlank()) {
                Text(
                    text = stringResource(R.string.plugins_uipage_empty),
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }

            TextButton(
                text = stringResource(R.string.plugins_uipage_rerun),
                onClick = { executePage(null) },
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
