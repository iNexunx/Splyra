package com.kulipai.splyra.ui.screen.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.kulipai.splyra.runtime.OfficialPluginSpec
import com.kulipai.splyra.runtime.PluginInfo
import com.kulipai.splyra.runtime.PluginManager
import com.kulipai.splyra.ui.components.LocalSplyraToast
import com.kulipai.splyra.ui.components.SplyraFrostedSubpageScaffold
import com.kulipai.splyra.ui.components.liquid.LiquidIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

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

    fun refreshPlugins() {
        isLoading = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                PluginManager.listPlugins(context)
            }
            plugins = loaded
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
                                    text = stringResource(R.string.settings_plugins_refresh),
                                    onClick = { refreshPlugins() },
                                    enabled = !isLoading,
                                )
                            }
                        }
                    }
                }

                item(key = "sec_official") {
                    SmallTitle(text = stringResource(R.string.plugins_section_official))
                }

                items(catalogEntries, key = { "official_${it.first.moduleName}" }) { (spec, runtimeInfo) ->
                    OfficialPluginCard(
                        spec = spec,
                        plugin = runtimeInfo,
                        onOpenReleases = { openReleasesUrl(spec.releasesUrl) },
                        onImport = { launchImportPicker() },
                        onToggleEnabled = { checked ->
                            if (runtimeInfo != null) togglePluginEnabled(runtimeInfo, checked)
                        },
                        onRemove = {
                            if (runtimeInfo != null) {
                                removePlugin(runtimeInfo)
                            }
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
                        RuntimePluginCard(
                            plugin = plugin,
                            onImport = { launchImportPicker() },
                            onToggleEnabled = { checked -> togglePluginEnabled(plugin, checked) },
                            onRemove = { removePlugin(plugin) },
                        )
                    }
                }
            }
        }
    }

@Composable
private fun pluginKindLabel(kind: String): String = when (kind.lowercase()) {
    "lua" -> stringResource(R.string.plugins_kind_lua)
    "hybrid" -> stringResource(R.string.plugins_kind_hybrid)
    else -> stringResource(R.string.plugins_kind_native)
}

@Composable
private fun OfficialPluginCard(
    spec: OfficialPluginSpec,
    plugin: PluginInfo?,
    onOpenReleases: () -> Unit,
    onImport: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val installed = plugin?.installed == true
    val loaded = plugin?.loaded == true
    val enabled = plugin?.enabled != false
    val canRemove = installed && (plugin.source == "imported" || plugin.source == "user")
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
            .padding(horizontal = 12.dp),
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
                TextButton(
                    text = stringResource(
                        if (installed) R.string.plugins_releases_btn else R.string.plugins_download_releases,
                    ),
                    onClick = onOpenReleases,
                    colors = if (!installed) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
                    modifier = Modifier.weight(1f),
                    minHeight = 34.dp,
                )
                TextButton(
                    text = stringResource(
                        if (installed) R.string.plugins_reinstall_action else R.string.plugins_import_action,
                    ),
                    onClick = onImport,
                    colors = if (installed) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
                    modifier = Modifier.weight(1f),
                    minHeight = 34.dp,
                )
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
    onImport: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val canRemove = plugin.installed && (plugin.source == "imported" || plugin.source == "user")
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
            .padding(horizontal = 12.dp),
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
