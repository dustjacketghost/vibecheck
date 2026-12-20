package app.vibecheck.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

/** Gets Android's answer about an update install and shows the confirm screen when Android asks for it. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // Android restarts the app on the new version.
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // The user tapped Cancel.
            PackageInstaller.STATUS_FAILURE_CONFLICT -> Toast.makeText(
                context,
                "This update is signed with a different key than the installed app. Uninstall VibeCheck once, then install the latest version from GitHub.",
                Toast.LENGTH_LONG,
            ).show()
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Toast.makeText(context, "The update didn't install" + (detail?.let { ": $it" } ?: "."), Toast.LENGTH_LONG).show()
            }
        }
    }
}
