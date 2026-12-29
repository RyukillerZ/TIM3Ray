package com.v2ray.ang.hotspot

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What [TetherService] knows, for the screens of the same process. The helper is the authority: this
 * only repeats its last report, and is OFF whenever no service holds a helper.
 */
object TetherCenter {

    data class Sharing(val mode: TetherMode? = null, val status: TetherStatus = TetherStatus())

    private val _sharing = MutableStateFlow(Sharing())
    val sharing: StateFlow<Sharing> = _sharing.asStateFlow()

    /** Set by the service while it holds a helper. */
    @Volatile
    private var helper: ITetherHelper? = null

    internal fun publish(sharing: Sharing) {
        _sharing.value = sharing
    }

    internal fun attach(helper: ITetherHelper?) {
        this.helper = helper
    }

    /** Bytes from and to the devices, or null when nothing is shared. Blocks: call it off the main thread. */
    fun traffic(): LongArray? = runCatching { helper?.traffic() }.getOrNull()
}
