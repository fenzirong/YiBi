package com.autoledger.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Receipt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.autoledger.app.capture.SampleNotifications
import com.autoledger.app.di.AppContainer
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Transaction
import com.autoledger.app.ui.MainViewModel
import com.autoledger.app.ui.components.TransactionEditorDialog
import com.autoledger.app.ui.screens.AssetsScreen
import com.autoledger.app.ui.screens.BillsScreen
import com.autoledger.app.ui.screens.RulesScreen
import com.autoledger.app.ui.screens.SettingsScreen
import com.autoledger.app.ui.screens.StatsScreen
import com.autoledger.app.ui.theme.AutoLedgerTheme

/**
 * Single-activity host for 一笔 (YiBi).
 *
 * Edge-to-edge Compose shell: five bottom tabs (明细 / 资产 / 统计 / 规则 / 设置), a FAB that opens
 * the manual-entry editor on the ledger tab, and one snackbar host wired to [MainViewModel]'s
 * transient messages.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // `AutoLedgerApp.instance` is nullable (it is only set in Application.onCreate), so read the
        // graph from the activity's own Application reference instead of the static holder.
        val container: AppContainer = (application as AutoLedgerApp).container
        setContent {
            AutoLedgerTheme {
                AutoLedgerRoot(container = container)
            }
        }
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
private fun AutoLedgerRoot(container: AppContainer) {
    val viewModel: MainViewModel = viewModel(factory = MainViewModel.factory(container))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var editorVisible by rememberSaveable { mutableStateOf(false) }
    var editingTransaction by remember { mutableStateOf<Transaction?>(null) }

    // One-tap sample for the empty state: prefer a notification sample so the notification
    // pipeline (filter -> parse -> classify -> dedup) is what gets exercised.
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
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = {
                            Icon(imageVector = tab.icon, contentDescription = tab.label)
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        },
        floatingActionButton = {
            if (currentTab == MainTab.BILLS) {
                FloatingActionButton(
                    onClick = {
                        editingTransaction = null
                        editorVisible = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(imageVector = Icons.Rounded.Add, contentDescription = "记一笔")
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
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
                    }
                )

                MainTab.ASSETS -> AssetsScreen(
                    state = state,
                    onAddAccount = viewModel::addAccount,
                    onUpdateAccountBalance = viewModel::updateAccountBalance,
                    onDeleteAccount = viewModel::deleteAccount,
                    onTransfer = viewModel::recordTransfer,
                    onMarkReimbursed = viewModel::markReimbursed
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
                    onPreviewFloatingOverlay = viewModel::previewFloatingOverlay
                )
            }
        }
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
            },
            onSave = { existingId, amountCents, type, categoryId, merchant, channel, note,
                ledgerId, accountId, toAccountId, tags, reimbursementStatus ->
                viewModel.saveManualTransaction(
                    existingId = existingId,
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
                    reimbursementStatus = reimbursementStatus
                )
                editorVisible = false
                editingTransaction = null
            },
            onDelete = { id ->
                viewModel.deleteTransaction(id)
                editorVisible = false
                editingTransaction = null
            }
        )
    }
}
