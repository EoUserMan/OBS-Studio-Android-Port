package com.eouser.obs.capture

internal object NativeBridge {
    init {
        System.loadLibrary("obs_mobile_core")
    }

    external fun nativeStart(): Boolean
    external fun nativeStop()
    external fun nativeTakeLatest(): ByteArray?
    external fun nativeSubmitFrame(
        rgba: ByteArray,
        width: Int,
        height: Int,
        timestampNs: Long
    ): Boolean
}
