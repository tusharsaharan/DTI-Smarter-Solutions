package app.attune.attunenative.notification

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies Android Keystore AES-GCM encryption, inbox persistence, and data deletion on device. */
@RunWith(AndroidJUnit4::class)
class NotificationKeystoreAndInboxInstrumentedTest {
  @Test
  fun keystoreEncryptedInboxPersistsWithoutPlaintextAndDeletesCleanly() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val dir = File(context.noBackupFilesDir, "test_notify_keystore_${System.nanoTime()}")
    dir.mkdirs()
    val inboxFile = File(dir, "inbox.bin")
    val peopleFile = File(dir, "people.bin")
    try {
      val cipher = NotificationKeystore.cipher()
      val inbox = NotificationInboxStore(EncryptedJsonFile(inboxFile, cipher))
      val people = PersonalizationStore(EncryptedJsonFile(peopleFile, cipher))

      val now = System.currentTimeMillis()
      val secretText = "Exam hall changed to B-204 confidential"
      val entry = InboxEntry(
        id = "entry-1",
        notificationId = "notif-1",
        packageName = "com.whatsapp",
        appLabel = "WhatsApp",
        postedAtMs = now,
        messageAtMs = now,
        chatName = "CSE-A",
        sender = "Prof",
        isGroup = true,
        text = secretText,
        verdict = InboxVerdict.PRIORITY,
        state = InboxState.ACTIVE,
        score = 88,
        confidence = 0.91,
        reasonCodes = listOf("college_current_schedule_change"),
        explanation = listOf(ExplanationLine("college_current_schedule_change", "Schedule change", 30)),
        components = ScoreComponents(0, 30, 0, 0, 0),
        senderKey = "sender-prof",
        conversationKey = "conv-cse",
        signature = "sig-1",
        updatedAtMs = now
      )

      assertTrue(inbox.upsert(entry))
      assertTrue(inboxFile.exists())
      val rawOnDisk = inboxFile.readBytes().toString(Charsets.UTF_8)
      assertFalse("Plaintext must never be written to disk", rawOnDisk.contains(secretText))

      // Re-open with a fresh store instance backed by the same Android Keystore alias.
      val reloaded = NotificationInboxStore(EncryptedJsonFile(inboxFile, NotificationKeystore.cipher()))
      val found = reloaded.find("entry-1")
      assertNotNull(found)
      assertEquals(secretText, found!!.text)
      assertEquals(InboxVerdict.PRIORITY, found.verdict)

      val updatedState = people.update {
        PersonalizationModel.recordFeedback(it, "entry-1", "sender-prof", "conv-cse", FeedbackKind.MARKED_IMPORTANT, now)
      }
      assertEquals(1, updatedState.events.size)

      assertTrue(reloaded.clear())
      assertTrue(people.clear())
      assertNull(reloaded.find("entry-1"))
      assertFalse(inboxFile.exists())
      assertFalse(peopleFile.exists())
    } finally {
      dir.deleteRecursively()
    }
  }
}
