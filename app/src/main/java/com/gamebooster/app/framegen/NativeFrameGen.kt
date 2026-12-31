package com.gamebooster.app.framegen

import android.view.Surface
import java.nio.ByteBuffer

/**
 * JNI bridge to native/framegen (Rust + Vulkan).
 * Every method maps 1:1 to the exported symbols in libframegen.so.
 */
object NativeFrameGen {
    init {
        System.loadLibrary("framegen")
    }

    external fun nativeInit(
        surface: Surface,
        width: Int,
        height: Int,
        texWidth: Int,
        texHeight: Int
    ): Int

    external fun nativePushFrame(buffer: ByteBuffer): Int

    external fun nativeRender(blend: Float, strength: Float): Int

    external fun nativeDestroy(): Int

    external fun nativeStats(): LongArray?

    external fun nativeLastError(): String?

    external fun nativeVersion(): String?
}
