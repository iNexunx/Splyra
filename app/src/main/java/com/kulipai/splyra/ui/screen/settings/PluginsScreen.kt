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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kulipai.splyra.R
import com.kulipai.splyra.runtime.HostSandboxRunner
import com.kulipai.splyra.runtime.OfficialPluginSpec
import com.kulipai.splyra.runtime.PluginConfigField
import com.kulipai.splyra.runtime.PluginConfigStore
import com.kulipai.splyra.runtime.PluginInfo
import com.kulipai.splyra.runtime.PluginManager
import com.kulipai.splyra.runtime.PluginUiPageContribution
import com.kulipai.splyra.runtime.PluginUpdateChecker
import com.kulipai.splyra.runtime.PluginUpdateResult
import com.kulipai.splyra.ui.components.LocalSplyraToast
import com.kulipai.splyra.ui.components.SplyraFrostedSubpageScaffold
import com.kulipai.splyra.ui.components.SplyraSheet
import com.kulipai.splyra.ui.components.SplyraSheetCard
import com.kulipai.splyra.ui.components.SplyraSheetPickerRow
import com.kulipai.splyra.ui.components.liquid.LiquidIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

    fun checkAllUpdates() {
        if (checkingUpdates) return
        data class CheckTarget(val id: String, val repo: String, val version: String, val pattern: String)
        val targets = linkedMapOf<String, CheckTarget>()
        for (spec in PluginManager.OFFICIAL_CATALOG) {
            val installed = plugins.firstOrNull {
                it.moduleName.equals(spec.moduleName, ignoreCase = true) ||
                    it.pluginId.equals(spec.pluginId, ignoreCase = true) ||
                    it.pluginId.equals("dev.splyra.${spec.alias}", ignoreCase = true) ||
                    it.repository.equals(spec.repo, ignoreCase = true)
            }
            val key = (installed?.pluginId ?: spec.pluginId).lowercase()
            val repo = installed?.update?.repo?.ifBlank { installed.repository }?.ifBlank { spec.repo } ?: spec.repo
            targets[key] = CheckTarget(
                id = installed?.pluginId ?: spec.pluginId,
                repo = repo,
                version = installed?.version.orEmpty(),
                pattern = installed?.update?.assetPattern.orEmpty(),
            )
        }
        for (p in plugins) {
            if (!p.installed) continue
            val repo = p.update.repo.ifBlank { p.repository }
            if ('/' !in repo) continue
            val key = p.pluginId.lowercase()
            if (key !in targets) {
                targets[key] = CheckTarget(p.pluginId, repo, p.version, p.update.assetPattern)
            }
        }
        if (targets.isEmpty()) {
            toast.info(context.getString(R.string.plugins_updates_none))
            return
        }
        checkingUpdates = true
        scope.launch {
            val results = withContext(Dispatchers.IO) {
                targets.values.map { target ->
                    async {
                        target.id.lowercase() to PluginUpdateChecker.checkGitHubRelease(
                            pluginId = target.id,
                            repo = target.repo,
                            currentVersion = target.version,
                            assetPattern = target.pattern,
                        )
                    }
                }.awaitAll()
            }
            val merged = LinkedHashMap(updateResults)
            var foundCount = 0
            var firstErr = ""
            for ((key, r) in results) {
                merged[key] = r
                if (r.hasUpdate) foundCount++
                if (firstErr.isEmpty() && r.error.isNotBlank()) firstErr = r.error
            }
            updateResults = merged
            checkingUpdates = false
            when {
                foundCount > 0 -> toast.info(context.getString(R.string.plugins_updates_found, foundCount))
                firstErr.isNotBlank() -> toast.error(context.getString(R.string.plugins_updates_error, firstErr))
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
    val primaryAbi = remember { PluginManager.primaryAbi() }
    val installedCount = plugins.count { it.installed }

    val catalogEntries = PluginManager.OFFICIAL_CATALOG.map { spec ->
        val runtimeInfo = plugins.firstOrNull {
            it.moduleName.equals(spec.moduleName, ignoreCase = true) ||
                it.pluginId.equals(spec.pluginId, ignoreCase = true) ||
                it.pluginId.equals("dev.splyra.${spec.alias}", ignoreCase = true) ||
                it.repository.equals(spec.repo, ignoreCase = true)
        }
        spec to runtimeInfo
    }
    val matchedKeys = catalogEntries.mapNotNull { (_, info) -> info?.let { "${it.pluginId}:${it.moduleName}" } }.toSet()
    val otherPlugins = plugins.filter { "${it.pluginId}:${it.moduleName}" !in matchedKeys }

    SplyraFrostedSubpageScaffold(
        title = stringResource(R.string.plugins_page_title),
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
    ) { topBarPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = topBarPadding + 8.dp, bottom = navBarBottom + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "overview") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.plugins_overview_title),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.plugins_overview_meta,
                                        primaryAbi,
                                        installedCount,
                                    ),
                                    fontSize = 12.sp,
                                    color = colors.onSurfaceVariantSummary,
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.settings_plugins_dialog_summary),
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariantSummary,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceContainer)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.plugins_cli_hint),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(
                                text = stringResource(R.string.plugins_import_action),
                                onClick = { launchImportPicker() },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                text = stringResource(
                                    if (checkingUpdates) R.string.plugins_checking_updates else R.string.plugins_check_updates,
                                ),
                                onClick = { checkAllUpdates() },
                                enabled = !checkingUpdates,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            item(key = "sec_official") {
                SmallTitle(text = stringResource(R.string.plugins_section_official))
            }

            items(catalogEntries, key = { "official_${it.first.moduleName}" }) { (spec, runtimeInfo) ->
                val updKey = (runtimeInfo?.pluginId ?: spec.pluginId).lowercase()
                val updateInfo = updateResults[updKey]
                val isUpdating = updatingPluginId == updKey
                OfficialPluginCard(
                    spec = spec,
                    plugin = runtimeInfo,
                    updateResult = updateInfo,
                    isUpdating = isUpdating,
                    onOpenDetails = {
                        if (runtimeInfo != null) selectedDetailPlugin = runtimeInfo
                    },
                    onOpenReleases = { openReleasesUrl(updateInfo?.releaseUrl?.ifBlank { spec.releasesUrl } ?: spec.releasesUrl) },
                    onUpdate = { if (updateInfo != null) installUpdate(updateInfo) },
                    onImport = { launchImportPicker() },
                    onToggleEnabled = { checked ->
                        if (runtimeInfo != null) togglePluginEnabled(runtimeInfo, checked)
                    },
                    onRemove = {
                        if (runtimeInfo != null) removePlugin(runtimeInfo)
                    },
                )
            }

            item(key = "sec_runtime") {
                SmallTitle(text = stringResource(R.string.plugins_section_other))
            }

            if (otherPlugins.isEmpty()) {
                item(key = "other_empty") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.plugins_other_empty),
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariantSummary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(otherPlugins, key = { "other_${it.pluginId}_${it.moduleName}_${it.path}" }) { plugin ->
                    val updKey = plugin.pluginId.lowercase()
                    val updateInfo = updateResults[updKey]
                    val isUpdating = updatingPluginId == updKey
                    RuntimePluginCard(
                        plugin = plugin,
                        updateResult = updateInfo,
                        isUpdating = isUpdating,
                        onOpenDetails = { selectedDetailPlugin = plugin },
                        onUpdate = { if (updateInfo != null) installUpdate(updateInfo) },
                        onImport = { launchImportPicker() },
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
private fun OfficialPluginCard(
    spec: OfficialPluginSpec,
    plugin: PluginInfo?,
    updateResult: PluginUpdateResult?,
    isUpdating: Boolean,
    onOpenDetails: () -> Unit,
    onOpenReleases: () -> Unit,
    onUpdate: () -> Unit,
    onImport: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val installed = plugin?.installed == true
    val loaded = plugin?.loaded == true
    val enabled = plugin?.enabled != false
    val canRemove = installed && (plugin.source == "imported" || plugin.source == "user")
    val hasUpdate = installed && updateResult?.hasUpdate == true
    val statusLabel = when {
        installed && !enabled -> stringResource(R.string.plugins_status_disabled)
        loaded -> stringResource(R.string.settings_plugins_loaded)
        installed -> stringResource(R.string.settings_plugins_installed)
        else -> stringResource(R.string.settings_plugins_not_installed)
    }
    val statusBg = when {
        installed && !enabled -> colors.onSurface.copy(alpha = 0.08f)
        installed -> colors.primary.copy(alpha = 0.14f)
        else -> colors.onSurface.copy(alpha = 0.08f)
    }
    val statusFg = if (installed && enabled) colors.primary else colors.onSurfaceVariantSummary
    val versionStr = plugin?.version?.takeIf { it.isNotBlank() }?.let { "v$it" } ?: "—"
    val description = plugin?.description?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.plugins_emu_fallback_desc)
    val metaLine = buildList {
        add(plugin?.repository?.ifBlank { spec.repo } ?: spec.repo)
        add(versionStr)
        if (plugin != null && plugin.installed) add(pluginKindLabel(plugin.kind))
        add("ABI v${plugin?.abiVersion ?: 1}")
        add(plugin?.license?.ifBlank { spec.license } ?: spec.license)
    }.joinToString(" · ")

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .then(if (installed) Modifier.clickable(onClick = onOpenDetails) else Modifier),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${spec.moduleName} (${plugin?.pluginId?.ifBlank { spec.pluginId } ?: spec.pluginId})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metaLine,
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusBg)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = statusLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = statusFg,
                    )
                }
                if (installed && plugin.hasManifest) {
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggleEnabled,
                    )
                }
            }

            if (hasUpdate || (plugin != null && (plugin.configFields.isNotEmpty() || plugin.uiPages.isNotEmpty()))) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (hasUpdate && updateResult != null) {
                        PluginCapabilityChip(
                            label = "v${plugin?.version} → v${updateResult.latestVersion}",
                            highlighted = true,
                        )
                    }
                    if (plugin != null && plugin.configFields.isNotEmpty()) {
                        PluginCapabilityChip(stringResource(R.string.plugins_badge_config))
                    }
                    if (plugin != null && plugin.uiPages.isNotEmpty()) {
                        PluginCapabilityChip(stringResource(R.string.plugins_badge_page))
                    }
                }
            }

            Text(
                text = description,
                fontSize = 13.sp,
                color = colors.onSurfaceVariantSummary,
            )

            if (installed && plugin.path.isNotBlank()) {
                val pathStr = plugin.path
                val sizeLabel = remember(pathStr) {
                    val f = File(pathStr)
                    if (f.isFile) String.format("%.2f MB", f.length() / (1024.0 * 1024.0)) else ""
                }
                Text(
                    text = listOfNotNull(
                        plugin.source.takeIf { it.isNotBlank() },
                        sizeLabel.takeIf { it.isNotBlank() },
                        File(pathStr).name,
                    ).joinToString(" · "),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariantSummary,
                )
            }

            if (!installed) {
                Spacer(modifier = Modifier)
            }

            if (plugin != null && plugin.error.isNotBlank() && installed) {
                Text(
                    text = plugin.error,
                    fontSize = 11.sp,
                    color = colors.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasUpdate) {
                    TextButton(
                        text = stringResource(
                            if (isUpdating) R.string.plugins_updating else R.string.plugins_update_action,
                        ),
                        onClick = onUpdate,
                        enabled = !isUpdating,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                        minHeight = 34.dp,
                    )
                } else {
                    TextButton(
                        text = stringResource(
                            if (installed) R.string.plugins_releases_btn else R.string.plugins_download_releases,
                        ),
                        onClick = onOpenReleases,
                        colors = if (!installed) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
                        modifier = Modifier.weight(1f),
                        minHeight = 34.dp,
                    )
                }
                if (installed) {
                    TextButton(
                        text = stringResource(R.string.plugins_details_action),
                        onClick = onOpenDetails,
                        colors = if (!hasUpdate) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
                        modifier = Modifier.weight(1f),
                        minHeight = 34.dp,
                    )
                } else {
                    TextButton(
                        text = stringResource(R.string.plugins_import_action),
                        onClick = onImport,
                        modifier = Modifier.weight(1f),
                        minHeight = 34.dp,
                    )
                }
                if (canRemove) {
                    TextButton(
                        text = stringResource(R.string.settings_plugins_remove),
                        onClick = onRemove,
                        minHeight = 34.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RuntimePluginCard(
    plugin: PluginInfo,
    updateResult: PluginUpdateResult?,
    isUpdating: Boolean,
    onOpenDetails: () -> Unit,
    onUpdate: () -> Unit,
    onImport: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val canRemove = plugin.installed && (plugin.source == "imported" || plugin.source == "user")
    val hasUpdate = plugin.installed && updateResult?.hasUpdate == true
    val statusLabel = when {
        plugin.installed && !plugin.enabled -> stringResource(R.string.plugins_status_disabled)
        plugin.loaded -> stringResource(R.string.settings_plugins_loaded)
        plugin.installed -> stringResource(R.string.settings_plugins_installed)
        else -> stringResource(R.string.settings_plugins_not_installed)
    }
    val statusBg = if (plugin.installed && plugin.enabled) colors.primary.copy(alpha = 0.14f) else colors.onSurface.copy(alpha = 0.08f)
    val statusFg = if (plugin.installed && plugin.enabled) colors.primary else colors.onSurfaceVariantSummary
    val versionStr = plugin.version.takeIf { it.isNotBlank() }?.let { "v$it" } ?: "—"
    val metaLine = buildList {
        add(versionStr)
        add(pluginKindLabel(plugin.kind))
        if (plugin.kind != "lua") add("ABI v${plugin.abiVersion}")
        if (plugin.author.isNotBlank()) add(plugin.author)
        if (plugin.license.isNotBlank()) add(plugin.license)
        if (plugin.source.isNotBlank() && plugin.source != "none") add(plugin.source)
    }.joinToString(" · ")

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clickable(onClick = onOpenDetails),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (plugin.name.isNotBlank() && plugin.name != plugin.moduleName) {
                            "${plugin.name} · ${plugin.moduleName}"
                        } else {
                            "${plugin.moduleName} (${plugin.pluginId})"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metaLine,
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusBg)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = statusLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = statusFg,
                    )
                }
                if (plugin.installed && plugin.hasManifest) {
                    Switch(
                        checked = plugin.enabled,
                        onCheckedChange = onToggleEnabled,
                    )
                }
            }
            if (hasUpdate || plugin.configFields.isNotEmpty() || plugin.uiPages.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (hasUpdate && updateResult != null) {
                        PluginCapabilityChip(
                            label = "v${plugin.version} → v${updateResult.latestVersion}",
                            highlighted = true,
                        )
                    }
                    if (plugin.configFields.isNotEmpty()) {
                        PluginCapabilityChip(stringResource(R.string.plugins_badge_config))
                    }
                    if (plugin.uiPages.isNotEmpty()) {
                        PluginCapabilityChip(stringResource(R.string.plugins_badge_page))
                    }
                }
            }
            if (plugin.description.isNotBlank()) {
                Text(
                    text = plugin.description,
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }
            if (plugin.error.isNotBlank() && plugin.installed) {
                Text(
                    text = plugin.error,
                    fontSize = 11.sp,
                    color = colors.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasUpdate) {
                    TextButton(
                        text = stringResource(
                            if (isUpdating) R.string.plugins_updating else R.string.plugins_update_action,
                        ),
                        onClick = onUpdate,
                        enabled = !isUpdating,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        minHeight = 32.dp,
                    )
                }
                TextButton(
                    text = stringResource(R.string.plugins_details_action),
                    onClick = onOpenDetails,
                    minHeight = 32.dp,
                )
                TextButton(
                    text = stringResource(R.string.plugins_import_action),
                    onClick = onImport,
                    minHeight = 32.dp,
                )
                if (canRemove) {
                    TextButton(
                        text = stringResource(R.string.settings_plugins_remove),
                        onClick = onRemove,
                        minHeight = 32.dp,
                    )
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
) {
    val context = LocalContext.current
    val toast = LocalSplyraToast.current
    val colors = MiuixTheme.colorScheme
    val repo = plugin.update.repo.ifBlank { plugin.repository }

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
