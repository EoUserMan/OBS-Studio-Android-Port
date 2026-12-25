package com.eouser.obs.capture

internal object NativeBridge {
    init {
        System.loadLibrary("obs_mobile_core")
    }

    external fun nativeStart(): Boolean
    external fun nativeStop()
    external fun nativeTakeLatest(): ByteArray?
    external fun nativeCreateScene(name: String): Long
    external fun nativeRemoveScene(sceneId: Long): Boolean
    external fun nativeAddSource(sceneId: Long, name: String, kind: String): Long
    external fun nativeRemoveSource(sceneId: Long, sourceId: Long): Boolean
    external fun nativeSetSourceEnabled(sourceId: Long, enabled: Boolean): Boolean
    external fun nativeSetOutputConfig(width: Int, height: Int, fps: Int, bitrate: Int): Boolean
    external fun nativeSceneCount(): Int
    external fun nativeSetActiveScene(sceneId: Long): Boolean
    external fun nativeComposeFrame(rgba: ByteArray, width: Int, height: Int, timestampNs: Long): ByteArray?
    external fun nativeSetSourceVisual(sourceId: Long, rgba: ByteArray, width: Int, height: Int): Boolean
    external fun nativeSetSourcePosition(sourceId: Long, x: Float, y: Float): Boolean
    external fun nativeSetSourceTransform(sourceId: Long, x: Float, y: Float, width: Int, height: Int): Boolean
    external fun nativeSubmitFrame(
        rgba: ByteArray,
        width: Int,
        height: Int,
        timestampNs: Long
    ): Boolean
}
