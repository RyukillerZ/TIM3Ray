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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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

/** TIM3Ray: turn auto-switch on, choose the backups for the main config, their order and the time each one gets. */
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
                ConfigText(primary.name, typeAndGroup(primary.type, primary.group), modifier = Modifier.padding(horizontal = 16.dp))
            }
            BodyText(
                stringResource(if (primary != null) R.string.tim3_auto_switch_primary_hint else R.string.tim3_auto_switch_primary_none)
            )

            SectionTitle(stringResource(R.string.tim3_auto_switch_backups_title))
            val backups = state.backups
            if (backups.isEmpty() && state.missing == 0 && !state.loading) {
                BodyText(stringResource(R.string.tim3_auto_switch_backups_empty))
            }
            backups.forEachIndexed { position, item ->
                key(item.fingerprint) {
                    BackupEntry(
                        position = position + 1,
                        item = item,
                        canMoveUp = position > 0,
                        canMoveDown = position < backups.lastIndex,
                        onMove = { up -> run { viewModel.move(item.fingerprint, up) } },
                        onRemove = { run { viewModel.remove(item.fingerprint) } },
                    )
                }
            }
            if (state.missing > 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = pluralStringResource(R.plurals.tim3_auto_switch_missing, state.missing, state.missing),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { run { viewModel.removeMissing() } }) {
                        Text(stringResource(R.string.tim3_auto_switch_remove_missing))
                    }
                }
            }
            BodyText(stringResource(R.string.tim3_auto_switch_backups_hint))
            Button(
                onClick = { picking = true },
                modifier = Modifier.padding(16.dp),
            ) {
                Text(stringResource(R.string.tim3_auto_switch_add_backups))
            }
            NavigationBarsSpacer()
        }
    }

    if (picking) {
        PickDialog(
            candidates = state.candidates.filter { !it.inList },
            onDismiss = { picking = false },
            onConfirm = { guids ->
                picking = false
                run { viewModel.add(guids) }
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
private fun BodyText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/** "TYPE · group", or the type alone when the group is unknown. */
@Composable
private fun typeAndGroup(type: String, group: String): String =
    if (group.isEmpty()) type else stringResource(R.string.tim3_auto_switch_type_group, type, group)

/** A config's name and type. */
@Composable
private fun ConfigText(name: String, type: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = name, style = MaterialTheme.typography.bodyLarge)
        Text(text = type, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One backup: its place and name, and three separate actions (up, down, remove), each named. */
@Composable
private fun BackupEntry(
    position: Int,
    item: AutoSwitchViewModel.Item,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMove: (up: Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConfigText(
            name = stringResource(R.string.tim3_auto_switch_item, position, item.name),
            type = typeAndGroup(item.type, item.group),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { onMove(true) }, enabled = canMoveUp) {
            Icon(
                painter = painterResource(R.drawable.ic_tim3_arrow_up_24dp),
                contentDescription = stringResource(R.string.tim3_auto_switch_move_up, item.name),
            )
        }
        IconButton(onClick = { onMove(false) }, enabled = canMoveDown) {
            Icon(
                painter = painterResource(R.drawable.ic_tim3_arrow_down_24dp),
                contentDescription = stringResource(R.string.tim3_auto_switch_move_down, item.name),
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                painter = painterResource(R.drawable.ic_delete_24dp),
                contentDescription = stringResource(R.string.tim3_auto_switch_remove, item.name),
            )
        }
    }
}

/** Configs that are not backups yet; each row is one checkbox toggle. Picks are added in tap order. */
@Composable
private fun PickDialog(
    candidates: List<AutoSwitchViewModel.Candidate>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    // Uncommitted picks owned by this dialog (GUIDs); kept across recreation.
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tim3_auto_switch_pick_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (candidates.isEmpty()) {
                    Text(stringResource(R.string.tim3_auto_switch_pick_none))
                }
                candidates.forEachIndexed { index, c ->
                    // Backups may come from any group: a header starts each group's configs.
                    if (c.group.isNotEmpty() && (index == 0 || candidates[index - 1].group != c.group)) {
                        Text(
                            text = c.group,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(top = if (index == 0) 0.dp else 12.dp, bottom = 4.dp)
                                .semantics { heading() },
                        )
                    }
                    key(c.guid) {
                        val checked = c.guid in picked
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { on -> picked = if (on) picked + c.guid else picked - c.guid },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // The row carries the toggle; the box only shows its state.
                            Checkbox(checked = checked, onCheckedChange = null)
                            ConfigText(c.name, c.type, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(picked) }, enabled = picked.isNotEmpty()) {
                Text(stringResource(R.string.tim3_auto_switch_add_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
