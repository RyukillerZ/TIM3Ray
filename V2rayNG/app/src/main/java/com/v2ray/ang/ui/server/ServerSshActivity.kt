package com.v2ray.ang.ui.server

import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.core.ssh.SshTlsMode
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.ui.compose.FormDropdownField
import com.v2ray.ang.ui.compose.FormTextField
import com.v2ray.ang.util.JsonUtil

/** TIM3Ray: editor for an SSH account (HTTP Injector style), stored as an SSH profile. */
class ServerSshActivity : BaseServerActivity() {

    override val serverConfigType: EConfigType = EConfigType.SSH

    private val viewModel: ServerSshViewModel by viewModels()

    private val formSaver: Saver<SshEditorForm, String> = Saver(
        save = { JsonUtil.toJson(it) },
        restore = { JsonUtil.fromJsonSafe(it, SshEditorForm::class.java) },
    )

    @Composable
    override fun ScreenContent() {
        var form by rememberSaveable(stateSaver = formSaver) { mutableStateOf(SshEditorForm.from(initialConfig)) }
        var errors by remember { mutableStateOf(emptySet<SshEditorForm.Field>()) }
        var pasted by rememberSaveable { mutableStateOf("") }
        val tlsValues = listOf(SshTlsMode.OFF.value, SshTlsMode.BEFORE_PAYLOAD.value, SshTlsMode.AFTER_PAYLOAD.value)
        val tlsLabels = stringArrayResource(R.array.tim3_ssh_tls_options).toList()
        val notRecognised = stringResource(R.string.tim3_ssh_account_not_recognised)
        val required = stringResource(R.string.tim3_ssh_field_required)

        fun err(f: SshEditorForm.Field) = f in errors

        ServerEditorScaffold(
            title = stringResource(R.string.tim3_ssh_title),
            onSaveClick = {
                errors = form.errors()
                if (errors.isEmpty()) save(form)
            },
        ) {
            FormTextField(
                label = stringResource(R.string.tim3_ssh_account_paste),
                value = pasted,
                onValueChange = { pasted = it },
                maxLines = 3,
                supportingText = stringResource(R.string.tim3_ssh_account_paste_help),
            )
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                TextButton(onClick = {
                    val filled = form.fill(pasted)
                    if (filled == null) {
                        toast(notRecognised)
                    } else {
                        form = filled
                        pasted = ""
                        errors = emptySet()
                    }
                }) { Text(stringResource(R.string.tim3_ssh_account_fill)) }
            }
            FormTextField(
                label = stringResource(R.string.server_lab_remarks),
                value = form.remarks,
                onValueChange = { form = form.copy(remarks = it) },
                isError = err(SshEditorForm.Field.REMARKS),
                supportingText = if (err(SshEditorForm.Field.REMARKS)) required else null,
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_host),
                value = form.host,
                onValueChange = { form = form.copy(host = it.trim()) },
                keyboardType = KeyboardType.Uri,
                isError = err(SshEditorForm.Field.HOST),
                supportingText = if (err(SshEditorForm.Field.HOST)) required else null,
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_port),
                value = form.port,
                onValueChange = { form = form.copy(port = it.trim()) },
                keyboardType = KeyboardType.Number,
                isError = err(SshEditorForm.Field.PORT),
                supportingText = if (err(SshEditorForm.Field.PORT)) stringResource(R.string.tim3_ssh_port_invalid) else null,
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_username),
                value = form.username,
                onValueChange = { form = form.copy(username = it) },
                isError = err(SshEditorForm.Field.USERNAME),
                supportingText = if (err(SshEditorForm.Field.USERNAME)) required else null,
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_password),
                value = form.password,
                onValueChange = { form = form.copy(password = it) },
                keyboardType = KeyboardType.Password,
                isError = err(SshEditorForm.Field.PASSWORD),
                supportingText = if (err(SshEditorForm.Field.PASSWORD)) stringResource(R.string.tim3_ssh_password_or_key) else null,
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_payload),
                value = form.payload,
                onValueChange = { form = form.copy(payload = it) },
                maxLines = 8,
                supportingText = stringResource(R.string.tim3_ssh_payload_help),
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_proxy),
                value = form.proxy,
                onValueChange = { form = form.copy(proxy = it.trim()) },
                keyboardType = KeyboardType.Uri,
                isError = err(SshEditorForm.Field.PROXY),
                supportingText = stringResource(
                    if (err(SshEditorForm.Field.PROXY)) R.string.tim3_ssh_proxy_invalid else R.string.tim3_ssh_proxy_help,
                ),
            )
            FormDropdownField(
                label = stringResource(R.string.tim3_ssh_tls),
                value = tlsLabels.getOrElse(tlsValues.indexOf(form.tls).coerceAtLeast(0)) { "" },
                options = tlsLabels,
                onValueChange = { label ->
                    val index = tlsLabels.indexOf(label)
                    if (index >= 0) form = form.copy(tls = tlsValues[index])
                },
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_sni),
                value = form.sni,
                onValueChange = { form = form.copy(sni = it.trim()) },
                keyboardType = KeyboardType.Uri,
                supportingText = stringResource(R.string.tim3_ssh_sni_help),
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_udpgw),
                value = form.udpgw,
                onValueChange = { form = form.copy(udpgw = it.trim()) },
                keyboardType = KeyboardType.Number,
                isError = err(SshEditorForm.Field.UDPGW),
                supportingText = stringResource(
                    if (err(SshEditorForm.Field.UDPGW)) R.string.tim3_ssh_port_invalid else R.string.tim3_ssh_udpgw_help,
                ),
            )
            FormTextField(
                label = stringResource(R.string.tim3_ssh_private_key),
                value = form.privateKey,
                onValueChange = { form = form.copy(privateKey = it) },
                maxLines = 4,
                isError = err(SshEditorForm.Field.PRIVATE_KEY),
                supportingText = stringResource(
                    if (err(SshEditorForm.Field.PRIVATE_KEY)) R.string.tim3_ssh_private_key_invalid
                    else R.string.tim3_ssh_private_key_help,
                ),
            )
            if (form.privateKey.isNotBlank()) {
                FormTextField(
                    label = stringResource(R.string.tim3_ssh_key_passphrase),
                    value = form.keyPassphrase,
                    onValueChange = { form = form.copy(keyPassphrase = it) },
                    keyboardType = KeyboardType.Password,
                )
            }
            FormTextField(
                label = stringResource(R.string.tim3_ssh_host_key),
                value = form.hostKey,
                onValueChange = { form = form.copy(hostKey = it) },
                isError = err(SshEditorForm.Field.HOST_KEY),
                supportingText = stringResource(
                    if (err(SshEditorForm.Field.HOST_KEY)) R.string.tim3_ssh_host_key_invalid
                    else R.string.tim3_ssh_host_key_help,
                ),
            )
        }
    }

    private fun save(form: SshEditorForm) {
        val savedGuid = viewModel.save(editGuid, subscriptionId, initialConfig, form)
        toastSuccess(R.string.toast_success)
        ProfileEditorResult.run {
            finishSaved(savedGuid, isRunning)
        }
    }
}
