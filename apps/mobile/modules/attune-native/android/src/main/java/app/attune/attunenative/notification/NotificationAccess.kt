package app.attune.attunenative.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

object NotificationAccessChecker {
  fun isEnabled(context: Context): Boolean {
    val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
    val expected = ComponentName(context, AttuneNotificationListenerService::class.java)
    return enabled.split(':').any { value -> value == expected.flattenToString() }
  }
}

/** User-controlled native gate. Android notification access cannot be revoked by the app, so the
 * listener remains connected but preserves source notifications when Priority Inbox is disabled. */
object NotificationAdaptationSettings {
  private const val PREFERENCES = "attune_notification_settings"
  private const val KEY_ENABLED = "adaptation_enabled"

  fun isEnabled(context: Context): Boolean = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    .getBoolean(KEY_ENABLED, true)

  fun setEnabled(context: Context, enabled: Boolean): Boolean = context
    .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    .edit()
    .putBoolean(KEY_ENABLED, enabled)
    .commit()
}

/** Listener lifecycle facts that survive process death, so the UI can say what is really happening. */
object NotificationListenerHealth {
  private const val PREFERENCES = "attune_notification_listener_health"

  @Volatile var connected: Boolean = false

  fun markConnected(context: Context) {
    connected = true
    prefs(context).edit().putLong("lastConnectedAtMs", System.currentTimeMillis()).apply()
  }

  fun markDisconnected(context: Context) {
    connected = false
    prefs(context).edit().putLong("lastDisconnectedAtMs", System.currentTimeMillis()).apply()
  }

  fun markEvent(context: Context) {
    prefs(context).edit().putLong("lastEventAtMs", System.currentTimeMillis()).apply()
  }

  fun snapshot(context: Context): Map<String, Any?> {
    val prefs = prefs(context)
    fun time(key: String): Long? = prefs.getLong(key, 0L).takeIf { it > 0L }
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val accessGranted = NotificationAccessChecker.isEnabled(context)
    val postPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val appNotificationsEnabled = manager?.areNotificationsEnabled() ?: false
    val priorityChannel = AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.PRIORITY)
    val digestChannel = AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.DIGEST)
    val adaptationEnabled = NotificationAdaptationSettings.isEnabled(context)
    val batteryExempt = runCatching {
      (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)
    val issues = buildList {
      if (!accessGranted) add("notification_access_missing")
      if (accessGranted && !connected) add("listener_not_connected")
      if (!postPermission) add("post_permission_missing")
      if (postPermission && !appNotificationsEnabled) add("app_notifications_blocked")
      if (appNotificationsEnabled && !priorityChannel) add("priority_channel_blocked")
      if (appNotificationsEnabled && !digestChannel) add("digest_channel_blocked")
      if (!adaptationEnabled) add("adaptation_paused")
      if (!batteryExempt) add("battery_optimised")
    }
    return mapOf(
      "accessGranted" to accessGranted,
      "listenerConnected" to connected,
      "postPermission" to postPermission,
      "appNotificationsEnabled" to appNotificationsEnabled,
      "priorityChannelEnabled" to priorityChannel,
      "digestChannelEnabled" to digestChannel,
      "adaptationEnabled" to adaptationEnabled,
      "batteryExempt" to batteryExempt,
      "lastConnectedAtMs" to time("lastConnectedAtMs"),
      "lastDisconnectedAtMs" to time("lastDisconnectedAtMs"),
      "lastEventAtMs" to time("lastEventAtMs"),
      "issues" to issues
    )
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}

object AttuneNotificationChannels {
  const val PRIORITY = "attune_priority"
  /** Same messages, no sound: used for updates inside the per-chat alert cooldown. */
  const val PRIORITY_QUIET = "attune_priority_quiet"
  const val DIGEST = "attune_digest"

  fun ensure(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    runCatching {
      manager.createNotificationChannels(
        listOf(
          NotificationChannel(PRIORITY, "Priority messages", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Messages Attune ranked as important, from your existing apps"
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
          },
          NotificationChannel(PRIORITY_QUIET, "Priority updates (silent)", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Follow-up messages in a chat that alerted you less than a minute ago"
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
          },
          NotificationChannel(DIGEST, "Held for later", NotificationManager.IMPORTANCE_LOW).apply {
            description = "A quiet summary of notifications Attune is holding"
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            setShowBadge(true)
          }
        )
      )
    }
  }

  fun isEnabled(context: Context, channelId: String): Boolean {
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
    if (!manager.areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
    ensure(context)
    val channel = manager.getNotificationChannel(channelId) ?: return false
    return channel.importance != NotificationManager.IMPORTANCE_NONE
  }

  fun canPost(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      return false
    }
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
    return manager.areNotificationsEnabled()
  }
}

/** The inbox and learned profiles are encrypted with a key that never leaves the Android Keystore. */
object NotificationKeystore {
  private const val ALIAS = "attune_notification_inbox"

  fun cipher(): PayloadCipher = AesGcmPayloadCipher { key() }

  @Synchronized
  private fun key(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(
      KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setUserAuthenticationRequired(false)
        .build()
    )
    return generator.generateKey()
  }

  fun deleteKey() {
    runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
  }
}

object AppLabels {
  /** Uses the ApplicationInfo the system attaches to every notification, so no package query is needed. */
  fun label(context: Context, packageName: String, appInfo: ApplicationInfo?): String? = runCatching {
    val info = appInfo ?: context.packageManager.getApplicationInfo(packageName, 0)
    context.packageManager.getApplicationLabel(info).toString().takeIf { it.isNotBlank() }
  }.getOrNull()
}
