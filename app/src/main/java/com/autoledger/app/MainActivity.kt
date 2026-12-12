package com.autoledger.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Receipt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.autoledger.app.capture.SampleNotifications
import com.autoledger.app.di.AppContainer
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Transaction
import com.autoledger.app.quick.QuickActionIntents
import com.autoledger.app.ui.MainViewModel
import com.autoledger.app.ui.components.BatchReceiptConfirmDialog
import com.autoledger.app.ui.components.QuickRecordDialog
import com.autoledger.app.ui.components.TransactionEditorDialog
import com.autoledger.app.ui.screens.AssetsScreen
import com.autoledger.app.ui.screens.BillsScreen
import com.autoledger.app.ui.screens.RulesScreen
import com.autoledger.app.ui.screens.SettingsScreen
import com.autoledger.app.ui.screens.StatsScreen
import com.autoledger.app.ui.theme.AutoLedgerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private sealed interface IncomingAction {
    data class SharedImage(val uri: Uri, val seq: Long) : IncomingAction
    data class DeepLink(val uriString: String, val seq: Long) : IncomingAction
    data class OpenQuickRecord(val seq: Long) : IncomingAction
}

/**
 * Single-activity host for 一笔 (YiBi).
 *
 * Edge-to-edge Compose shell with five bottom tabs (明细 / 资产 / 统计 / 规则 / 设置) and three
 * zero-permission entry points:
 *  1. Share payment screenshot (`ACTION_SEND` with an image MIME type) or the system Photo
 *     Picker -> offline OCR.
 *  2. Quick Settings Tile (`QuickRecordTileService`) and in-app button -> natural-language quick entry.
 *  3. DeepLink (`yibi://record?...` / `yibi://add?...`) -> automated recording or 1-tap confirm.
 */
class MainActivity : ComponentActivity() {

    private var actionSeq: Long = 0L
    private val _incomingAction = MutableStateFlow<IncomingAction?>(null)
    private val incomingAction: StateFlow<IncomingAction?> = _incomingAction.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        dispatchIncomingIntent(intent)

        val container: AppContainer = (application as AutoLedgerApp).container
        setContent {
            val themeSettings by container.repository.observeSettings()
                .collectAsStateWithLifecycle(initialValue = AppSettings())
            AutoLedgerTheme(
                themeStyle = themeSettings.themeStyle,
                themeMode = themeSettings.themeMode
            ) {
                AutoLedgerRoot(
                    container = container,
                    incomingActionFlow = incomingAction,
                    onIncomingActionConsumed = { _incomingAction.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingIntent(intent)
    }

    private fun dispatchIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when {
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true -> {
                val uri = extractStreamUri(intent)
                if (uri != null) {
                    _incomingAction.value = IncomingAction.SharedImage(uri, ++actionSeq)
                }
            }

            intent.action == Intent.ACTION_VIEW && intent.data?.scheme.equals("yibi", ignoreCase = true) -> {
                val uriString = intent.dataString
                if (!uriString.isNullOrBlank()) {
                    _incomingAction.value = IncomingAction.DeepLink(uriString, ++actionSeq)
                }
            }

            intent.getBooleanExtra(QuickActionIntents.EXTRA_OPEN_QUICK_RECORD, false) -> {
                intent.removeExtra(QuickActionIntents.EXTRA_OPEN_QUICK_RECORD)
                _incomingAction.value = IncomingAction.OpenQuickRecord(++actionSeq)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUri(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
}

private enum class MainTab(val label: String, val icon: ImageVector) {
    BILLS("明细", Icons.Rounded.Receipt),
    ASSETS("资产", Icons.Rounded.AccountBalanceWallet),
    STATS("统计", Icons.Rounded.BarChart),
    RULES("规则", Icons.Rounded.Tune),
    SETTINGS("设置", Icons.Rounded.Settings)
}

@Composable
private fun AutoLedgerRoot(
    container: AppContainer,
    incomingActionFlow: StateFlow<IncomingAction?>,
    onIncomingActionConsumed: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: MainViewModel = viewModel(factory = MainViewModel.factory(container))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val incomingAction by incomingActionFlow.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var editorVisible by rememberSaveable { mutableStateOf(false) }
    var editingTransaction by remember { mutableStateOf<Transaction?>(null) }
    var quickRecordVisible by rememberSaveable { mutableStateOf(false) }

    // Zero-permission system Photo Picker for payment screenshot OCR.
    val pickReceiptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            quickRecordVisible = false
            viewModel.recognizeReceiptImage(context, uri)
        }
    }
    val launchReceiptPicker: () -> Unit = {
        pickReceiptLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    // Handle share-image, yibi:// DeepLink, and Quick Settings Tile intents.
    LaunchedEffect(incomingAction) {
        val action = incomingAction ?: return@LaunchedEffect
        when (action) {
            is IncomingAction.SharedImage -> {
                selectedTab = MainTab.BILLS.ordinal
                viewModel.recognizeReceiptImage(context, action.uri)
            }

            is IncomingAction.DeepLink -> {
                selectedTab = MainTab.BILLS.ordinal
                viewModel.handleDeepLink(action.uriString)
            }

            is IncomingAction.OpenQuickRecord -> {
                selectedTab = MainTab.BILLS.ordinal
                viewModel.clearQuickTextPreview()
                quickRecordVisible = true
            }
        }
        onIncomingActionConsumed()
    }

    // Open pre-filled TransactionEditorDialog when OCR or DeepLink (auto=false) produces a draft.
    LaunchedEffect(state.pendingEditorDraft) {
        val draft = state.pendingEditorDraft
        if (draft != null) {
            editingTransaction = draft
            editorVisible = true
        }
    }

    val quickSample = remember {
        SampleNotifications.samples.firstOrNull { it.event.source == CaptureSource.NOTIFICATION }
            ?: SampleNotifications.samples.firstOrNull()
    }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    val tabs = MainTab.values()
    val currentTab = tabs[selectedTab.coerceIn(0, tabs.lastIndex)]

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            // Editorial chrome: one hairline rule over a paper-flat bar, with a jade seal
            // indicator sitting behind the active tab.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.9f)
                )
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    tonalElevation = 0.dp
                ) {
                    tabs.forEachIndexed { index, tab ->
                        val selected = selectedTab == index
                        // Smooth tab transition: the glyph grows and inks in as the seal slides up.
                        val emphasis by animateFloatAsState(
                            targetValue = if (selected) 1f else 0f,
                            animationSpec = tween(
                                durationMillis = 240,
                                easing = FastOutSlowInEasing
                            ),
                            label = "tabEmphasis"
                        )
                        NavigationBarItem(
                            selected = selected,
                            onClick = { selectedTab = index },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    modifier = Modifier.graphicsLayer {
                                        val scale = 0.92f + 0.08f * emphasis
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = 0.70f + 0.30f * emphasis
                                    }
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Medium
                                    }
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (currentTab == MainTab.BILLS) {
                // Sleek squircle: 18.dp radii on a jade disc, so it reads as a carved stone
                // button rather than a stock Material circle.
                FloatingActionButton(
                    onClick = {
                        editingTransaction = null
                        editorVisible = true
                    },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    elevation = FloatingActionButtonDefaults.elevation(
                        defaultElevation = 4.dp,
                        pressedElevation = 10.dp,
                        focusedElevation = 4.dp,
                        hoveredElevation = 6.dp
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "记一笔",
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            // Cross-fade instead of a hard cut: the paper stays still, the content exhales.
            Crossfade(
                targetState = currentTab,
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                label = "tabContent"
            ) { tab ->
                when (tab) {
                    MainTab.BILLS -> BillsScreen(
                        state = state,
                        onChannelFilterSelected = viewModel::setChannelFilter,
                        onFilterChange = viewModel::updateFilter,
                        onLedgerSelected = viewModel::setActiveLedger,
                        onAddLedger = viewModel::addLedger,
                        onCalendarMonthChange = viewModel::setCalendarMonth,
                        onCalendarDaySelected = viewModel::selectCalendarDay,
                        onTransactionClick = { transaction ->
                            editingTransaction = transaction
                            editorVisible = true
                        },
                        onQuickSimulate = {
                            val sample = quickSample
                            if (sample != null) {
                                viewModel.commitSimulatedEvent(sample.event)
                            }
                        },
                        onOpenQuickRecord = {
                            viewModel.clearQuickTextPreview()
                            quickRecordVisible = true
                        },
                        onPickReceiptImage = launchReceiptPicker
                    )

                    MainTab.ASSETS -> AssetsScreen(
                        state = state,
                        onAddAccount = viewModel::addAccount,
                        onUpdateAccountBalance = viewModel::updateAccountBalance,
                        onDeleteAccount = viewModel::deleteAccount,
                        onTransfer = viewModel::recordTransfer,
                        onMarkReimbursed = viewModel::markReimbursed,
                        // 归物本 (v1.5.0)：物品台账 / 打卡 / 退役回血 / 心愿单 / 拔草转入 / 照片落盘。
                        onSaveOwnedItem = { item, syncExpense ->
                            viewModel.saveOwnedItem(item, syncExpense)
                        },
                        onDeleteOwnedItem = { id -> viewModel.deleteOwnedItem(id) },
                        onCheckInOwnedItem = { id -> viewModel.checkInOwnedItem(id) },
                        onRetireOrSellOwnedItem = { item, newStatus, resale, retireDay, recordIncome ->
                            viewModel.retireOrSellOwnedItem(
                                item,
                                newStatus,
                                resale,
                                retireDay,
                                recordIncome
                            )
                        },
                        onSaveWishItem = { wish -> viewModel.saveWishItem(wish) },
                        onDeleteWishItem = { id -> viewModel.deleteWishItem(id) },
                        onConvertWishToOwnedItem = { wish, priceCents, location, syncExpense ->
                            viewModel.convertWishToOwnedItem(
                                wish,
                                priceCents,
                                location,
                                syncExpense
                            )
                        },
                        onCopyItemPhoto = { uri -> viewModel.copyItemPhotoToLocal(context, uri) }
                    )

                    MainTab.STATS -> StatsScreen(
                        state = state,
                        onPeriodSelected = viewModel::setStatsPeriod,
                        onTypeSelected = viewModel::setStatsType,
                        onSetCategoryBudget = viewModel::setCategoryBudget,
                        onDeleteCategoryBudget = viewModel::deleteCategoryBudget
                    )

                    MainTab.RULES -> RulesScreen(
                        state = state,
                        onAddRule = viewModel::addRule,
                        onToggleRule = viewModel::toggleRule,
                        onDeleteRule = viewModel::deleteRule,
                        onAddCategory = viewModel::addCustomCategory,
                        onAddRecurring = viewModel::addRecurringTemplate,
                        onToggleRecurring = viewModel::toggleRecurringTemplate,
                        onRunRecurringNow = viewModel::runRecurringTemplateNow,
                        onDeleteRecurring = viewModel::deleteRecurringTemplate,
                        onSetCategoryBudget = viewModel::setCategoryBudget
                    )

                    MainTab.SETTINGS -> SettingsScreen(
                        state = state,
                        onSettingsChange = viewModel::updateSettings,
                        onSimulateParse = viewModel::simulateParse,
                        onCommitEvent = viewModel::commitSimulatedEvent,
                        onClearSimulation = viewModel::clearSimulation,
                        onBuildCsv = viewModel::buildCsvExport,
                        onImportOfficialCsv = viewModel::importOfficialCsv,
                        onExportBackupJson = viewModel::exportBackupJson,
                        onRestoreBackupJson = viewModel::restoreBackupJson,
                        onPreviewFloatingOverlay = viewModel::previewFloatingOverlay,
                        onOpenQuickRecord = {
                            viewModel.clearQuickTextPreview()
                            quickRecordVisible = true
                        },
                        onPickReceiptImage = launchReceiptPicker,
                        onTestDeepLink = viewModel::handleDeepLink,
                        onToggleKeepAlive = { enabled ->
                            viewModel.setKeepAliveEnabled(context, enabled)
                        },
                        onRebindListener = { viewModel.rebindNotificationListener(context) }
                    )
                }
            }
        }
    }

    if (quickRecordVisible) {
        QuickRecordDialog(
            preview = state.quickTextPreview,
            isOcrProcessing = state.isOcrProcessing,
            onInputChanged = viewModel::previewQuickText,
            onCommit = { text ->
                viewModel.commitQuickText(text) {
                    quickRecordVisible = false
                }
            },
            onPickReceiptImage = launchReceiptPicker,
            onDismiss = {
                quickRecordVisible = false
                viewModel.clearQuickTextPreview()
            }
        )
    }

    if (editorVisible) {
        TransactionEditorDialog(
            initial = editingTransaction,
            categories = state.categories,
            accounts = state.accounts,
            ledgers = state.ledgers,
            activeLedgerId = state.activeLedgerId,
            onDismiss = {
                editorVisible = false
                editingTransaction = null
                viewModel.consumePendingEditorDraft()
            },
            onSave = { existingId, amountCents, type, categoryId, merchant, channel, note,
                ledgerId, accountId, toAccountId, tags, reimbursementStatus, timestamp ->
                viewModel.saveManualTransaction(
                    existingId = existingId?.takeIf { it > 0L },
                    amountCents = amountCents,
                    type = type,
                    categoryId = categoryId,
                    merchant = merchant,
                    channel = channel,
                    note = note,
                    ledgerId = ledgerId,
                    accountId = accountId,
                    toAccountId = toAccountId,
                    tags = tags,
                    reimbursementStatus = reimbursementStatus,
                    timestamp = timestamp
                )
                editorVisible = false
                editingTransaction = null
                viewModel.consumePendingEditorDraft()
            },
            onDelete = { id ->
                if (id > 0L) {
                    viewModel.deleteTransaction(id)
                }
                editorVisible = false
                editingTransaction = null
                viewModel.consumePendingEditorDraft()
            }
        )
    }

    // 长截图批量识别结果：有草稿就摆出来，勾选后一次性入账。
    if (state.pendingBatchDrafts.isNotEmpty()) {
        BatchReceiptConfirmDialog(
            drafts = state.pendingBatchDrafts,
            onConfirm = { selected -> viewModel.commitBatchTransactions(selected) },
            onDismiss = viewModel::dismissBatchDrafts
        )
    }
}
