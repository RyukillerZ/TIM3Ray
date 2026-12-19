package com.v2ray.ang.ui.settings

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.SettingsSwitchItem
import kotlinx.coroutines.launch

/** TIM3Ray: turn auto-switch on, choose the backup for the main config and the time each one gets. */
class AutoSwitchActivity : BaseComponentActivity() {

    private val viewModel: AutoSwitchViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            // Configs may have been added, edited, replaced by a subscription update, or another
            // config selected on the main screen meanwhile.
            repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.refresh() }
        }
    }

    @Composable
    override fun ScreenContent() {
        AutoSwitchScreen(
            viewModel = viewModel,
            onBackClick = { finish() },
            onNotSaved = { toastError(R.string.tim3_toast_setting_not_saved) },
        )
    }
}

@Composable
fun AutoSwitchScreen(viewModel: AutoSwitchViewModel, onBackClick: () -> Unit, onNotSaved: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var picking by rememberSaveable { mutableStateOf(false) }

    fun run(action: suspend () -> Boolean) {
        scope.launch { if (!action()) onNotSaved() }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.tim3_title_auto_switch),
                onBackClick = onBackClick,
                isLoading = state.loading,
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
            SettingsSwitchItem(
                title = stringResource(R.string.tim3_title_auto_switch),
                summary = stringResource(
                    if (state.ready) R.string.tim3_summary_auto_switch else R.string.tim3_summary_auto_switch_needs_backup
                ),
                checked = state.enabled,
                onCheckedChange = { run { viewModel.setEnabled(it) } },
            )

            SectionTitle(stringResource(R.string.tim3_auto_switch_timeout_title))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AutoSwitchPolicy.TIMEOUT_CHOICES_S.forEach { seconds ->
                    FilterChip(
                        selected = state.timeoutS == seconds,
                        onClick = { run { viewModel.setTimeout(seconds) } },
                        label = { Text(stringResource(R.string.tim3_auto_switch_timeout_choice, seconds)) },
                    )
                }
            }

            SectionTitle(stringResource(R.string.tim3_auto_switch_primary_title))
            val primary = state.primary
            if (primary != null) {
                ConfigText(primary, modifier = Modifier.padding(horizontal = 16.dp))
            }
            BodyText(
                stringResource(if (primary != null) R.string.tim3_auto_switch_primary_hint else R.string.tim3_auto_switch_primary_none)
            )

            SectionTitle(stringResource(R.string.tim3_auto_switch_backup_title))
            val backup = state.backup
            if (backup != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConfigText(backup, modifier = Modifier.weight(1f))
                    IconButton(onClick = { run { viewModel.clearBackup() } }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete_24dp),
                            contentDescription = stringResource(R.string.tim3_auto_switch_remove, backup.name),
                        )
                    }
                }
            } else if (!state.loading) {
                BodyText(
                    stringResource(if (state.backupMissing) R.string.tim3_auto_switch_backup_missing else R.string.tim3_auto_switch_backup_none),
                    isError = state.backupMissing,
                )
            }
            BodyText(stringResource(R.string.tim3_auto_switch_backup_hint))
            Button(
                onClick = { picking = true },
                modifier = Modifier.padding(16.dp),
            ) {
                Text(stringResource(if (backup != null) R.string.tim3_auto_switch_change_backup else R.string.tim3_auto_switch_choose_backup))
            }
            NavigationBarsSpacer()
        }
    }

    if (picking) {
        PickDialog(
            candidates = state.candidates,
            selectedGuid = state.backup?.guid,
            onDismiss = { picking = false },
            onPick = { guid ->
                picking = false
                run { viewModel.setBackup(guid) }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun BodyText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/** A config's name and type. */
@Composable
private fun ConfigText(item: AutoSwitchViewModel.Item, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = item.name, style = MaterialTheme.typography.bodyLarge)
        Text(text = item.type, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Configs that can be the backup; each row is one radio choice, and choosing it saves at once. */
@Composable
private fun PickDialog(
    candidates: List<AutoSwitchViewModel.Item>,
    selectedGuid: String?,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tim3_auto_switch_pick_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (candidates.isEmpty()) {
                    Text(stringResource(R.string.tim3_auto_switch_pick_none))
                }
                candidates.forEach { c ->
                    key(c.guid) {
                        val selected = c.guid == selectedGuid
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = { onPick(c.guid) }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // The row carries the choice; the button only shows its state.
                            RadioButton(selected = selected, onClick = null)
                            ConfigText(c, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
