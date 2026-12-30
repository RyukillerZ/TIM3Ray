package com.v2ray.ang.ui.routing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.handler.SiteRules
import com.v2ray.ang.ui.compose.FormTextField

/** TIM3Ray: type a website, choose where its traffic goes. The typed text is this dialog's own until saved. */
@Composable
internal fun SiteRuleDialog(
    onSave: (String, SiteRules.Target) -> Unit,
    onDismiss: () -> Unit,
) {
    var sites by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf(SiteRules.Target.VPN) }
    var tried by rememberSaveable { mutableStateOf(false) }
    val parsed = SiteRules.parse(sites)
    val problem = when {
        !tried -> null
        parsed.bad.isNotEmpty() -> stringResource(R.string.tim3_site_rule_bad, parsed.bad.first())
        parsed.isEmpty -> stringResource(R.string.tim3_site_rule_empty)
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tim3_site_rule_title)) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
            ) {
                FormTextField(
                    label = stringResource(R.string.tim3_site_rule_sites),
                    value = sites,
                    onValueChange = { sites = it },
                    keyboardType = KeyboardType.Uri,
                    isError = problem != null,
                    supportingText = problem ?: stringResource(R.string.tim3_site_rule_sites_help),
                )
                Column(Modifier.selectableGroup()) {
                    SiteRules.Target.entries.forEach { option ->
                        TargetRow(option, selected = option == target, onClick = { target = option })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                tried = true
                if (parsed.bad.isEmpty() && !parsed.isEmpty) onSave(sites, target)
            }) { Text(stringResource(R.string.routing_settings_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun TargetRow(option: SiteRules.Target, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(
                stringResource(
                    when (option) {
                        SiteRules.Target.VPN -> R.string.tim3_site_rule_vpn
                        SiteRules.Target.DIRECT -> R.string.tim3_site_rule_direct
                        SiteRules.Target.BLOCK -> R.string.tim3_site_rule_block
                    }
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                stringResource(
                    when (option) {
                        SiteRules.Target.VPN -> R.string.tim3_site_rule_vpn_help
                        SiteRules.Target.DIRECT -> R.string.tim3_site_rule_direct_help
                        SiteRules.Target.BLOCK -> R.string.tim3_site_rule_block_help
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
