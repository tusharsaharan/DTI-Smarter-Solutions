package app.attune.attunenative.notification

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies REPOST_ATTUNE priority notification posting, source cancellation, and
 * NotificationActionReceiver ("Not important") end-to-end on Android 15.
 */
@RunWith(AndroidJUnit4::class)
class NotificationEngineRepostAndActionInstrumentedTest {
  @Test
  fun priorityMessageWithContentIntentRepostsAndNotImportantActionHoldsIt() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val previousEnabled = NotificationAdaptationSettings.isEnabled(context)
    NotificationAdaptationSettings.setEnabled(context, true)
    AttuneNotificationChannels.ensure(context)

    val sourceTag = "test-repost-${System.nanoTime()}"
    val now = System.currentTimeMillis()
    val contentIntent = PendingIntent.getActivity(
      context,
      9911,
      Intent(Intent.ACTION_MAIN).setPackage(context.packageName),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val prof = Person.Builder().setName("Prof").setKey("prof-inst-1").build()
    val me = Person.Builder().setName("Aman").setKey("me-inst-1").build()
    val notification = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentIntent(contentIntent)
      .setStyle(
        Notification.MessagingStyle(me)
          .setConversationTitle("CSE-A Official")
          .setGroupConversation(true)
          .addMessage("Exam hall changed to B-204 tomorrow", now, prof)
      )
      .build()

    @Suppress("DEPRECATION")
    val sbn = StatusBarNotification(
      "com.whatsapp",
      "com.whatsapp",
      4242,
      sourceTag,
      Process.myUid(),
      Process.myPid(),
      0,
      notification,
      Process.myUserHandle(),
      now
    )

    val engine = NotificationEngine.get(context)
    val expectedNotificationId = stableNotificationId(sbn.key)
    var sourceCancelled = false
    try {
      if (NotificationAccessChecker.isEnabled(context) && AttuneNotificationChannels.canPost(context)) {
        NotificationEngine.serial {
          engine.onPosted(
            sbn = sbn,
            source = SourceController { key ->
              sourceCancelled = (key == sbn.key)
              sourceCancelled
            },
            allowAlert = true
          )
        }
        assertTrue("Expected source notification to be cancelled on REPOST_ATTUNE", sourceCancelled)

        val expectedTag = NotificationEngine.TAG_PRIORITY_PREFIX + expectedNotificationId
        val posted = manager.activeNotifications.firstOrNull { it.tag == expectedTag }
        assertNotNull("Expected Attune priority notification $expectedTag to be active", posted)

        val entryId = posted!!.notification.extras.getString(NotificationEngine.EXTRA_ENTRY_ID)
        assertNotNull(entryId)

        val notImportant = NotificationEngine.serial {
          engine.feedback(entryId!!, FeedbackKind.MARKED_NOT_IMPORTANT)
        }
        assertNotNull(notImportant)
        assertEquals("HELD", notImportant!!["verdict"])

        val stillActive = manager.activeNotifications.any { it.tag == expectedTag }
        assertTrue("Priority notification should be cancelled after MARKED_NOT_IMPORTANT", !stillActive)
      }
    } finally {
      NotificationEngine.serial { engine.delete(expectedNotificationId) }
      NotificationAdaptationSettings.setEnabled(context, previousEnabled)
    }
  }
}
