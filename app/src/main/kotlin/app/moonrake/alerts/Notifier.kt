package app.moonrake.alerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.text.format.DateFormat
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.moonrake.MainActivity
import app.moonrake.R
import app.moonrake.core.alerts.Alert
import app.moonrake.core.alerts.AlertKind
import app.moonrake.core.alerts.KlippyState
import app.moonrake.core.alerts.Look
import app.moonrake.core.model.PrintState
import app.moonrake.core.obico.ObicoAlert
import app.moonrake.core.text.Format
import java.util.Date

class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    val allowed: Boolean
        get() = manager.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    init {
        fun channel(id: String, name: String, about: String, importance: Int, quiet: Boolean = false) =
            NotificationChannelCompat.Builder(id, importance).setName(name).setDescription(about).setShowBadge(!quiet)
                .apply { if (quiet) { setSound(null, null); setVibrationEnabled(false) } }.build()
        manager.createNotificationChannelsCompat(
            listOf(
                channel(FINISHED, "Print finished", "When a print is done", NotificationManager.IMPORTANCE_DEFAULT),
                channel(ATTENTION, "Needs you", "When a print pauses or runs out of filament", NotificationManager.IMPORTANCE_HIGH),
                channel(FAILED, "Print failed", "When a print fails, is cancelled or Klipper stops", NotificationManager.IMPORTANCE_HIGH),
                channel(PROGRESS, "Progress", "Shown silently while a print is running", NotificationManager.IMPORTANCE_LOW, quiet = true),
                channel(ELSEWHERE, "Print started elsewhere", "Found by the background check", NotificationManager.IMPORTANCE_LOW, quiet = true),
                channel(SUSPECT, "Possible failure", "When Obico thinks a print is going wrong", NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun base(channel: String) = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setContentIntent(open())

    @SuppressLint("MissingPermission") // Checked in [allowed].
    private fun post(id: Int, n: Notification) { if (allowed) manager.notify(id, n) }

    fun alert(a: Alert) {
        val (channel, id) = when (a.kind) {
            AlertKind.Finished -> FINISHED to ID_OUTCOME
            AlertKind.Paused, AlertKind.Runout -> ATTENTION to ID_ATTENTION
            AlertKind.Failed, AlertKind.Cancelled -> FAILED to ID_OUTCOME
            AlertKind.Started -> ELSEWHERE to ID_STARTED
        }
        if (id == ID_OUTCOME) { manager.cancel(ID_ATTENTION); manager.cancel(ID_STARTED); manager.cancel(ID_OBICO) }
        post(
            id,
            base(channel).setContentTitle(a.title).setContentText(a.text).setStyle(NotificationCompat.BigTextStyle().bigText(a.text))
                .setCategory(if (a.kind == AlertKind.Failed) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true).build(),
        )
    }

    /** "Paused" is no longer true once the print goes on. */
    fun clearAttention(look: Look) { if (look.status?.print?.state == PrintState.Printing && look.watching?.runout == false) manager.cancel(ID_ATTENTION) }

    /** Obico's warning, with what it saw and the ways to react. */
    fun suspect(a: ObicoAlert, picture: ByteArray?) {
        fun act(action: String) = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ObicoAction::class.java).setAction(action)
                .putExtra(ObicoAction.ID, a.id).putExtra(ObicoAction.FILE, a.file).putExtra(ObicoAction.TEST, a.test),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Cancelling is for good, so it opens the app and asks first.
        val cancel = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.CANCEL_FILE, a.file),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val bitmap = picture?.let {
            BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 2 })
        }
        val text = (if (a.test) "Test alert. " else "") + "Obico sees a possible failure in " + Format.fileTitle(a.file)
        post(
            ID_OBICO,
            base(SUSPECT).setContentTitle("Possible print failure").setContentText(text)
                .setStyle(
                    if (bitmap == null) NotificationCompat.BigTextStyle().bigText(text)
                    // The small copy is for the closed notice only. Opened, the picture itself is enough.
                    else NotificationCompat.BigPictureStyle().bigPicture(bitmap).bigLargeIcon(null as Bitmap?).setSummaryText(text),
                )
                .setLargeIcon(bitmap).setCategory(NotificationCompat.CATEGORY_ERROR)
                .addAction(0, "Pause", act(ObicoAction.PAUSE))
                .addAction(0, "Cancel", cancel)
                .addAction(0, "Ignore", act(ObicoAction.IGNORE))
                // No auto-cancel: a tap would hide it unanswered, and Obico raises no other until this one is answered.
                .setDeleteIntent(act(ObicoAction.IGNORE)).build(),
        )
    }

    /** What became of a button press that could not do what it said. */
    fun suspectNote(text: String) = post(
        ID_OBICO_NOTE,
        base(SUSPECT).setContentTitle("Possible print failure").setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).build(),
    )

    fun clearSuspect() = manager.cancel(ID_OBICO)

    /** The silent companion of the running monitor. Gives a time of day rather than minutes left, as that stays true while the phone sleeps. */
    fun progress(look: Look?, file: String?, outOfReach: Boolean): Notification {
        val p = look?.progress
        val state = look?.status?.print
        val percent = p?.let { Format.progress(it.fraction, false) }
        val name = Format.fileTitle(state?.filename ?: file ?: "")
        val text = when {
            outOfReach -> "Printer out of reach, still trying"
            look == null -> "Connecting"
            look.klippy != KlippyState.Ready -> "Waiting for Klipper"
            state?.state == PrintState.Paused -> "Paused at $percent%"
            state != null && state.printDuration <= 0 -> "Heating up"
            p?.remaining != null -> "$percent%, done around ${clock(System.currentTimeMillis() + (p.remaining!! * 1000).toLong())}"
            else -> "$percent%"
        }
        return base(PROGRESS).setContentTitle(name.ifEmpty { "Watching the print" }).setContentText(text)
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true).setShowWhen(false).setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .apply { if (percent != null && !outOfReach) setProgress(100, percent, false) }.build()
    }

    fun showProgress(n: Notification) = post(ID_PROGRESS, n)

    /** Says why the watching stopped, without making a sound. */
    fun gaveUp(file: String) = post(
        ID_STARTED,
        base(PROGRESS).setContentTitle("Lost sight of ${Format.fileTitle(file)}").setContentText("The printer has been out of reach for a while. You will hear how the print ended once it is back.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("The printer has been out of reach for a while. You will hear how the print ended once it is back."))
            .setSilent(true).setAutoCancel(true).build(),
    )

    private fun clock(at: Long) = DateFormat.getTimeFormat(context).format(Date(at))

    companion object {
        const val FINISHED = "finished"
        const val ATTENTION = "attention"
        const val FAILED = "failed"
        const val PROGRESS = "progress"
        const val ELSEWHERE = "elsewhere"
        const val SUSPECT = "suspect"
        const val ID_PROGRESS = 1
        const val ID_OUTCOME = 2
        const val ID_ATTENTION = 3
        const val ID_STARTED = 4
        const val ID_OBICO = 5
        const val ID_OBICO_NOTE = 6
    }
}
