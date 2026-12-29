package app.aaps.plugins.source.sibionics

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalPreferences

/**
 * A small window over any screen where the user picks how long to snooze one glucose alarm. The
 * button on the alarm card opens it: that button cannot show a dialog by itself.
 */
class SibionicsSnoozeActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = alarms
        val preferences = prefs
        val kind = intent.getStringExtra(EXTRA_KIND)?.let { name -> SibionicsGlucoseAlarmKind.entries.firstOrNull { it.name == name } }
        if (target == null || preferences == null || kind == null) {
            finish()
            return
        }
        setContent {
            CompositionLocalProvider(LocalPreferences provides preferences) {
                AapsTheme {
                    AlertDialog(
                        onDismissRequest = { finish() },
                        title = { Text(stringResource(R.string.sibionics_glucose_alarm_snooze_title)) },
                        text = {
                            Column {
                                SNOOZE_CHOICES.forEach { minutes ->
                                    Text(
                                        text = snoozeLabel(minutes),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                target.snooze(kind, minutes)
                                                finish()
                                            }
                                            .padding(vertical = AapsSpacing.large),
                                    )
                                }
                            }
                        },
                        confirmButton = {},
                        dismissButton = {
                            TextButton(onClick = { finish() }) { Text(stringResource(android.R.string.cancel)) }
                        },
                    )
                }
            }
        }
    }

    companion object {

        private const val EXTRA_KIND = "kind"

        /** Snooze times offered in the window, in minutes. */
        val SNOOZE_CHOICES = listOf(15, 30, 60, 120, 240)

        /** Set by the plugin while it runs. The window has nothing to snooze without it and closes. */
        @Volatile
        internal var alarms: SibionicsGlucoseAlarms? = null

        @Volatile
        internal var prefs: Preferences? = null

        internal fun open(context: Context, kind: SibionicsGlucoseAlarmKind) {
            context.startActivity(
                Intent(context, SibionicsSnoozeActivity::class.java)
                    .putExtra(EXTRA_KIND, kind.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
