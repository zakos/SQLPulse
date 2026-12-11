package hu.laurel.sqlpulse.data.alerts

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.schema.MetricId
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The alert notification: posted only with the permission, one per rule, and private on the lock screen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class AlertNotifierTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notifier = AlertNotifier(context)
    private val event = AlertEvent(AlertRule(MetricId.THREADS_RUNNING, 8.0, enabled = true), 20.0, "20", 0)

    @Test
    fun `without the notification permission nothing is posted`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(notifier.canNotify())
        notifier.notify(4, "billing", DatabaseEngine.MYSQL, event)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun `an alert names the connection and the numbers, replaces itself, and hides on the lock screen`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(notifier.canNotify())

        notifier.notify(4, "billing", DatabaseEngine.MYSQL, event)
        notifier.notify(4, "billing", DatabaseEngine.MYSQL, event.copy(value = 25.0, display = "25"))
        notifier.notify(5, "reporting", DatabaseEngine.MYSQL, event)

        val posted = shadowOf(manager).allNotifications
        assertEquals("one per connection and rule", 2, posted.size)
        val billing = posted.single { it.extras.getString(Notification.EXTRA_TITLE)!!.contains("billing") }
        val text = billing.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, text.contains("25"))
        assertTrue(text, text.contains("8"))
        assertEquals(Notification.VISIBILITY_PRIVATE, billing.visibility)
        val public = billing.publicVersion.extras.getString(Notification.EXTRA_TITLE)!!
        assertFalse("the lock screen does not name the connection", public.contains("billing"))
        assertEquals(AlertNotifier.CHANNEL_ID, billing.channelId)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(AlertNotifier.CHANNEL_ID).importance)
        assertTrue(shadowOf(billing.contentIntent).savedIntent.getBooleanExtra(AlertNotifier.EXTRA_OPEN_PULSE, false))
    }
}
