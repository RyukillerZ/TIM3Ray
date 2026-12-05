package com.v2ray.ang.ui.server

import androidx.lifecycle.ViewModel
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager

/** TIM3Ray: stores an SSH profile from the SSH editor (the editor keeps only typed input). */
class ServerSshViewModel : ViewModel() {

    /** Saves [form] over [initial] (or as a new profile) and returns the profile's GUID. */
    fun save(editGuid: String, subscriptionId: String?, initial: ProfileItem, form: SshEditorForm): String {
        val config = form.toProfile(initial)
        config.description = AngConfigManager.generateDescription(config)
        if (config.subscriptionId.isEmpty() && !subscriptionId.isNullOrEmpty()) {
            config.subscriptionId = subscriptionId
        }
        return MmkvManager.encodeServerConfig(editGuid, config)
    }
}
