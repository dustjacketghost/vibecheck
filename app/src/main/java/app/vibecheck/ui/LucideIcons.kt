package app.vibecheck.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import app.vibecheck.R

/**
 * The app's icons, from the Lucide and Lucide Extended sets (ISC license), as Hads picked them.
 * The drawings live in res/drawable/lc_*.xml.
 */
object Lucide {
    val AddTime: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_add_time)
    val Back: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_back)
    val Check: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_check)
    val Colors: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_colors)
    val Debug: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_debug)
    val Dropdown: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_dropdown)
    val Headphones: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.ic_notification)
    val History: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_history)
    val Keep: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_keep)
    val LogOut: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_log_out)
    val Pause: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_pause)
    val Play: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_play)
    val Plus: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_plus)
    val PutBack: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_put_back)
    val Reload: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_reload)
    val Search: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_search)
    val Settings: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_settings)
    val Skip: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_skip)
    val Start: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_start)
    val Stop: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_stop)
    val Undo: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_undo)
    val Update: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_update)
}
