package com.v2ray.ang.ui.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.handler.GroupRules
import com.v2ray.ang.ui.compose.ConfirmDialog
import com.v2ray.ang.ui.compose.InputDialog
import com.v2ray.ang.ui.compose.InputField
import com.v2ray.ang.ui.compose.SelectListDialog

/** TIM3Ray groups: what a long-press on a group tab offers. */
internal enum class GroupOption { Rename, Delete }

/** Name entry for a new group or a rename; the typed text is this dialog's own until confirmed. */
@Composable
internal fun GroupNameDialog(
    title: String,
    initial: String,
    confirmText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    InputDialog(
        title = title,
        fields = listOf(InputField(label = stringResource(R.string.tim3_group_name_hint), value = name)),
        onFieldChange = { _, value -> name = value.take(GroupRules.MAX_NAME_LENGTH * 2) },
        confirmText = confirmText,
        dismissText = stringResource(R.string.action_cancel),
        onConfirm = { onConfirm(name) },
        onDismiss = onDismiss,
    )
}

@Composable
internal fun GroupOptionsDialog(groupName: String, onSelected: (GroupOption) -> Unit, onDismiss: () -> Unit) {
    SelectListDialog(
        options = GroupOption.entries,
        optionText = {
            stringResource(if (it == GroupOption.Rename) R.string.tim3_group_rename else R.string.tim3_group_delete)
        },
        onSelected = onSelected,
        onDismiss = onDismiss,
        title = groupName,
    )
}

/** Confirmation for deleting a group, saying what goes with it. */
@Composable
internal fun GroupDeleteDialog(prompt: GroupDeletePrompt, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val info = prompt.info
    val lines = buildList {
        add(pluralStringResource(R.plurals.tim3_group_delete_message, info.configs, info.name, info.configs))
        if (info.holdsSelected) add(stringResource(R.string.tim3_group_delete_has_selected))
        if (info.backups > 0) add(pluralStringResource(R.plurals.tim3_group_delete_has_backups, info.backups, info.backups))
    }
    ConfirmDialog(
        title = stringResource(R.string.tim3_group_delete),
        message = lines.joinToString("\n\n"),
        confirmText = stringResource(R.string.action_delete),
        dismissText = stringResource(R.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/** The groups a config can move to; with none, says how to make one. */
@Composable
internal fun MoveToGroupDialog(prompt: MoveToGroupPrompt, onAction: (MainAction) -> Unit) {
    val dismiss = { onAction(MainAction.DismissMoveToGroup) }
    if (prompt.targets.isEmpty()) {
        ConfirmDialog(
            title = stringResource(R.string.tim3_move_to_group_title, prompt.configName),
            message = stringResource(R.string.tim3_move_to_group_none),
            confirmText = stringResource(R.string.action_close),
            dismissText = null,
            onConfirm = dismiss,
            onDismiss = dismiss,
        )
        return
    }
    SelectListDialog(
        options = prompt.targets,
        optionText = { it.remarks },
        onSelected = { onAction(MainAction.MoveServerToGroup(prompt.guid, it.id, it.remarks)) },
        onDismiss = dismiss,
        title = stringResource(R.string.tim3_move_to_group_title, prompt.configName),
    )
}
