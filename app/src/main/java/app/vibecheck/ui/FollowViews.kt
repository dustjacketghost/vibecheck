@file:OptIn(ExperimentalMaterial3Api::class)

package app.vibecheck.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vibecheck.MainViewModel
import app.vibecheck.data.ArtistLink
import app.vibecheck.newmusic.NewMusic
import app.vibecheck.session.Command
import app.vibecheck.session.Haptic
import app.vibecheck.session.Session
import app.vibecheck.spotify.Artist
import app.vibecheck.spotify.TRACK_URI
import app.vibecheck.spotify.Track

/** The ids of the artists you follow, as far as VibeCheck knows. */
@Composable
private fun followedIds(): Set<String> {
    val state by NewMusic.state.collectAsStateWithLifecycle()
    return remember(state.artists) { state.artists.mapTo(HashSet()) { it.id } }
}

/**
 * "Follow", or "Following" once you do. The part that takes a tap is taller than the button looks.
 * [name] is who it's about, for screen readers.
 */
@Composable
private fun FollowButton(name: String, following: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val touches = remember { MutableInteractionSource() }
    Box(
        Modifier
            .height(48.dp)
            .clickable(touches, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (following) "Following $name. Tap to unfollow" else "Follow $name" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 28.dp)
                .clip(CircleShape)
                .background(if (following) colors.surfaceVariant else colors.surfaceContainer)
                .then(if (following) Modifier else Modifier.border(BorderStroke(1.5.dp, colors.outline), CircleShape))
                .indication(touches, ripple())
                .padding(start = 10.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                if (following) Lucide.Check else Lucide.Follow,
                contentDescription = null,
                tint = if (following) colors.onSurfaceVariant else colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                if (following) "Following" else "Follow",
                fontSize = 13.sp,
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                color = if (following) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
    }
}

/**
 * The Follow button beside the artist's name on a song card. With one artist, a tap follows or
 * unfollows. With several, [onChoose] opens the list of them. Podcasts don't get one.
 */
@Composable
internal fun FollowOnCard(vm: MainViewModel, track: Track, enabled: Boolean, onChoose: () -> Unit) {
    if (!track.uri.startsWith(TRACK_URI)) return
    val followed = followedIds()
    val artists = vm.follows.artistsOf(track)
    val following = !artists.isNullOrEmpty() && artists.all { it.id in followed }
    fun tapped(found: List<Artist>) {
        when (found.size) {
            0 -> vm.message = "Spotify doesn't say who this song is by."
            1 -> vm.follows.change(found[0], follow = found[0].id !in followed)
            else -> onChoose()
        }
    }
    FollowButton(track.artists, following, enabled && artists.orEmpty().none { it.id in vm.follows.busy }) {
        vm.vibrate(Haptic.TICK)
        if (artists != null) tapped(artists) else vm.follows.lookUp(track.uri) { tapped(it) }
    }
}

/** The Follow button beside an artist in Stats. */
@Composable
internal fun FollowInStats(vm: MainViewModel, name: String, link: ArtistLink) {
    val followed = followedIds()
    fun named(artists: List<Artist>?) = artists?.firstOrNull { it.name.equals(name, ignoreCase = true) }
    val artist = link.id?.let { Artist(it, name) } ?: named(vm.follows.artistsOf(link.songUri))
    FollowButton(name, following = artist != null && artist.id in followed, enabled = artist == null || artist.id !in vm.follows.busy) {
        vm.vibrate(Haptic.TICK)
        if (artist != null) {
            vm.follows.change(artist, follow = artist.id !in followed)
        } else {
            vm.follows.lookUp(link.songUri) { found ->
                val match = named(found)
                if (match == null) vm.message = "Couldn't find $name in Spotify." else vm.follows.change(match, follow = true)
            }
        }
    }
}

/** The artists of a song that has several, to follow the ones you want. The countdown waits while it's open. */
@Composable
internal fun FollowSheet(vm: MainViewModel, song: Track, onDismiss: () -> Unit) {
    val followed = followedIds()
    DisposableEffect(Unit) {
        Session.send(Command.Choosing(true))
        onDispose { Session.send(Command.Choosing(false)) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Text("Follow", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "${song.name} · the countdown is waiting",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            vm.follows.artistsOf(song).orEmpty().forEach { artist ->
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        artist.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    FollowButton(artist.name, artist.id in followed, enabled = artist.id !in vm.follows.busy) {
                        vm.vibrate(Haptic.TICK)
                        vm.follows.change(artist, follow = artist.id !in followed)
                    }
                }
            }
        }
    }
}

/** Shown when Follow is tapped before Spotify has allowed it. */
@Composable
internal fun AskToFollow(vm: MainViewModel) {
    val change = vm.follows.needsOk ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = vm.follows::dontAsk,
        title = { Text("Follow artists from VibeCheck?") },
        text = {
            Text(
                "Spotify needs your OK once before VibeCheck can see who you follow and follow artists for you. " +
                    "A Spotify page opens, and you tap Agree there. ${change.artist.name} is " +
                    "${if (change.follow) "followed" else "unfollowed"} when you come back.\n\n" +
                    "You stay logged in, and your History, Stats and settings stay as they are."
            )
        },
        confirmButton = { TextButton(onClick = { vm.follows.askSpotify(context) }) { Text("Continue in Spotify") } },
        dismissButton = { TextButton(onClick = vm.follows::dontAsk) { Text("Not now") } },
    )
}
