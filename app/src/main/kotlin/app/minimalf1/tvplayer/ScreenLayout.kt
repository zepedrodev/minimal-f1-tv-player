package app.minimalf1.tvplayer

import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

object ScreenLayout {
    fun isTelevision(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    fun sizePanel(panel: View) {
        if (isTelevision(panel.context)) return
        val config = panel.resources.configuration
        val widthDp = config.screenWidthDp
        val heightDp = config.screenHeightDp
        val tablet = minOf(widthDp, heightDp) >= 600
        val landscape = widthDp > heightDp
        val params = panel.layoutParams
        params.width = when {
            !landscape && !tablet -> ViewGroup.LayoutParams.MATCH_PARENT
            tablet && landscape -> px(panel, widthDp * 0.34f)
            tablet -> px(panel, widthDp * 0.42f)
            else -> px(panel, widthDp * 0.46f)
        }
        panel.layoutParams = params
    }

    fun applySystemBars(root: View) {
        if (isTelevision(root.context)) return
        val base = intArrayOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                base[0] + bars.left,
                base[1] + bars.top,
                base[2] + bars.right,
                base[3] + bars.bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun px(view: View, dp: Float): Int =
        (dp * view.resources.displayMetrics.density).toInt().coerceAtLeast(1)
}
