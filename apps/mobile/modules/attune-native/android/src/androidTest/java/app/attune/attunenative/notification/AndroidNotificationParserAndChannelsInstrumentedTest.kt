package app.attune.attunenative.notification

import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies real Android notification channels, MessagingStyle parsing, and adaptation settings. */
@RunWith(AndroidJUnit4::class)
class AndroidNotificationParserAndChannelsInstrumentedTest {
  @Test
  fun createsChannelsAndParsesMessagingStyleNotifications() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    AttuneNotificationChannels.ensure(context)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      val priority = manager.getNotificationChannel(AttuneNotificationChannels.PRIORITY)
      val quiet = manager.getNotificationChannel(AttuneNotificationChannels.PRIORITY_QUIET)
      val digest = manager.getNotificationChannel(AttuneNotificationChannels.DIGEST)
      assertEquals(NotificationManager.IMPORTANCE_HIGH, priority?.importance)
      assertEquals(NotificationManager.IMPORTANCE_LOW, quiet?.importance)
      assertEquals(NotificationManager.IMPORTANCE_LOW, digest?.importance)
    }

    val me = Person.Builder().setName("Aman").setKey("self-1").build()
    val prof = Person.Builder().setName("Prof Sharma").setKey("prof-1").build()
    val notification = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setStyle(
        Notification.MessagingStyle(me)
          .setConversationTitle("CSE-A Official")
          .setGroupConversation(true)
          .addMessage("Exam hall changed to B-204 tomorrow", 1_800_000_000_000L, prof)
      )
      .build()

    val parsed = AndroidNotificationParser.parse(notification, "com.whatsapp", 1_800_000_000_000L)
    assertTrue(parsed.isMessage)
    assertEquals(true, parsed.isGroupConversation)
    assertEquals("CSE-A Official", parsed.chatName)
    assertEquals("Exam hall changed to B-204 tomorrow", parsed.latestTextForScoring)
    assertFalse(parsed.latestIsFromUser)

    val previousEnabled = NotificationAdaptationSettings.isEnabled(context)
    try {
      assertTrue(NotificationAdaptationSettings.setEnabled(context, true))
      assertTrue(NotificationAdaptationSettings.isEnabled(context))
      assertTrue(NotificationAdaptationSettings.setEnabled(context, false))
      assertFalse(NotificationAdaptationSettings.isEnabled(context))
    } finally {
      NotificationAdaptationSettings.setEnabled(context, previousEnabled)
    }
  }
}
