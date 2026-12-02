// Glass Panes stand-in (not from Glassworks): the Android-version checks Vitro asks for, each true from the version that added the
// call it guards. Named as Vitro names them so its files stay unchanged; the mirror runs Android 6 (API 23), so most are false there.
package dev.glassworks.platform

import android.os.Build

object Platform {
    val apiLevel: Int get() = Build.VERSION.SDK_INT

    /** `ProgressBar`/`SeekBar` accessibility progress actions (Android 7). */
    val hasSetProgressAction: Boolean get() = apiLevel >= 24
    /** `GradientDrawable.getColor`, `getCornerRadius` and the other getters (Android 7). */
    val hasGradientDrawableGetters: Boolean get() = apiLevel >= 24
    /** `android.icu.text.BreakIterator` (Android 7). */
    val hasIcuBreakIterator: Boolean get() = apiLevel >= 24
    /** `Typeface.Builder` (Android 8). */
    val hasTypefaceBuilder: Boolean get() = apiLevel >= 26
    /** `View.setFocusable(int)` with FOCUSABLE_AUTO (Android 8). */
    val hasFocusableAuto: Boolean get() = apiLevel >= 26
    /** `ViewGroup.onDescendantInvalidated` (Android 8). */
    val hasDescendantInvalidated: Boolean get() = apiLevel >= 26
    /** `TextView.setFallbackLineSpacing` (Android 9). */
    val hasFallbackLineSpacing: Boolean get() = apiLevel >= 28
    /** Shadows the hardware draws from a view's outline, in colour (Android 9). */
    val hasHardwareShapeShadows: Boolean get() = apiLevel >= 28
    /** `View.setAccessibilityPaneTitle` (Android 9). */
    val hasAccessibilityPaneTitle: Boolean get() = apiLevel >= 28
    /** `Font.Builder` (Android 10). */
    val hasFontBuilder: Boolean get() = apiLevel >= 29
    /** `View.setStateDescription` (Android 11). */
    val hasStateDescription: Boolean get() = apiLevel >= 30
    /** `BoringLayout` with fallback line spacing (Android 13). */
    val hasBoringFallbackLineSpacing: Boolean get() = apiLevel >= 33
}
