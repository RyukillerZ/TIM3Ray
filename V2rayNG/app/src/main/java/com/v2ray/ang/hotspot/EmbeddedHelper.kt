package com.v2ray.ang.hotspot

import android.os.IBinder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Where [TetherProvider] drops the helper binder that the shell process hands over. */
internal object EmbeddedHelper {

    private val _binders = MutableSharedFlow<IBinder>(replay = 1, extraBufferCapacity = 1)
    val binders: SharedFlow<IBinder> = _binders

    fun deliver(binder: IBinder) {
        _binders.tryEmit(binder)
    }

    /** Dropped once consumed so a later session does not pick up a stale binder. */
    fun clear() {
        _binders.resetReplayCache()
    }
}
