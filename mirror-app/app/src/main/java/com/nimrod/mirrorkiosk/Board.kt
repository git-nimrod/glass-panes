package com.nimrod.mirrorkiosk

/**
 * Mirror 1.1 (NXP i.MX8M Mini, stock Android 10) or not. Mirror 1.1 reports ro.product.device = mirror_v1_1; everything else is treated as
 * Gen 1 (Qualcomm), as before. Pure Kotlin so it is unit-tested.
 */
object Board {
    fun isMirror11(device: String?): Boolean = device.equals("mirror_v1_1", ignoreCase = true)

    /** The board name for /status: "mirror_v1_1" on Mirror 1.1 (so Home Assistant can tell it from Gen 1), else Android's board. */
    fun statusName(device: String?, board: String?): String? = if (isMirror11(device)) "mirror_v1_1" else board

    val mirror11: Boolean by lazy { isMirror11(android.os.Build.DEVICE) }
    val currentStatusName: String? by lazy { statusName(android.os.Build.DEVICE, android.os.Build.BOARD) }
}
