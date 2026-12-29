package app.vibecheck.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import app.vibecheck.R

/**
 * The app's icons, as Hads picked them on the icon picks page. Most come from Lucide and Lucide
 * Extended; others come from Solar, Font Awesome, Radix, UIX, coolicons, Material Symbols, Material Design Icons, Ionicons, Majesticons, Typicons and Mage Icons. Each drawing in
 * res/drawable/lc_*.xml names its icon set and license at the top. See README, Credits.
 */
object Lucide {
    val AddTime: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_add_time)
    val Back: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_back)
    /** The playlist list: this playlist is watched for missing songs. */
    val Bell: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_bell)
    /** The playlist list: this playlist isn't watched. */
    val BellOff: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_bell_off)
    /** Home: songs went missing from a playlist. */
    val Missing: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_missing)
    val Check: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_check)
    val Colors: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_colors)
    val Debug: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_debug)
    val Dropdown: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_dropdown)
    /** Song card and Stats: follow an artist. */
    val Follow: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_follow)
    /** Song card and Stats: unfollow an artist. */
    val Unfollow: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_unfollow)
    /** Song card: open the list of a song's artists. */
    val Artists: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_artists)
    val Headphones: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.ic_notification)
    val History: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_history)
    /** The tick inside the countdown circle once a song is kept. */
    val Kept: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_kept)
    /** History: keep a skipped song after all. */
    val KeepAfterAll: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_keep_after_all)
    /** History: take a kept song back out of where it was kept. */
    val UndoKeep: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_undo_keep)
    /** History: play a song again, shown on its cover. */
    val PlayAgain: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_play_again)
    val Keep: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_keep)
    /** Settings: delete everything in History. */
    val ClearHistory: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_clear_history)
    /** History: switch to the song list. */
    val ViewList: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_view_list)
    /** History: switch to the wall of covers. */
    val ViewWall: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_view_wall)
    /** History: switch to the timeline. */
    val ViewTimeline: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_view_timeline)
    /** Listening page, Listen button and playlist list: voice commands are on. */
    val Mic: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_mic)
    /** The playlist list: voice commands are off. */
    val MicOff: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_mic_off)
    /** Listen button and playlist list: hands-on mode is on. */
    val HandsOn: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_hands_on)
    /** The playlist list: hands-on mode is off. */
    val HandsOnOff: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_hands_on_off)
    /** Listening page: open the menu of other pages. */
    val Menu: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_menu)
    /** The menu's Home row. */
    val Home: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_home)
    /** Home: open New music. */
    val NewMusic: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_new_music)
    /** Home: open Stats. */
    val Stats: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_stats)
    /** Stats: choose which stats show. */
    val ChooseStats: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_choose_stats)
    /** Stats: the listening time tile. */
    val StatsTime: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_stats_time)
    /** Stats: the songs heard tile. */
    val StatsSongs: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_stats_songs)
    /** Stats: the streak tile. */
    val StatsStreak: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_stats_streak)
    val LogOut: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_log_out)
    val Pause: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_pause)
    val Play: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_play)
    val Plus: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_plus)
    val PutBack: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_put_back)
    val RestoreBackup: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_restore_backup)
    val SaveBackup: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_save_backup)
    val Reload: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_reload)
    val Search: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_search)
    val Settings: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_settings)
    val Skip: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_skip)
    val Start: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_start)
    val Stop: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_stop)
    val Undo: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_undo)
    val Update: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.lc_update)
}
