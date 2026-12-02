package com.github.djbigmuh.minutewatcher.core.data

import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationCompat
import androidx.core.os.LocaleListCompat
import com.github.djbigmuh.minutewatcher.core.common.util.PermissionManager
import com.github.djbigmuh.minutewatcher.core.domain.NavigationProvider
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.resources.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NotificationHelperTest {
    private lateinit var context: Context
    private val navigationProvider: NavigationProvider = mock()
    private val permissionManager: PermissionManager = mock()
    private lateinit var notificationManager: NotificationManager

    private lateinit var helper: NotificationHelper

    @Before
    fun setup() {
        context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext()
        notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        whenever(navigationProvider.mainActivityClassName).thenReturn("MainActivity")

        helper = NotificationHelper(context, navigationProvider, permissionManager)
        helper.ensureChannels()
    }

    private fun setTestAppLocale(locales: LocaleListCompat) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            if (localeManager != null) {
                val targetList =
                    if (locales.isEmpty) {
                        LocaleList.getEmptyLocaleList()
                    } else {
                        val first = locales.get(0)
                        if (first != null) LocaleList(first) else LocaleList.getEmptyLocaleList()
                    }
                localeManager.applicationLocales = targetList
            }
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    private fun createContextWithMockManager(mockManager: NotificationManager): Context =
        object : android.content.ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == NOTIFICATION_SERVICE) {
                    mockManager
                } else {
                    super.getSystemService(name)
                }

            override fun getSystemServiceName(serviceClass: Class<*>): String? =
                if (serviceClass == NotificationManager::class.java) {
                    NOTIFICATION_SERVICE
                } else {
                    super.getSystemServiceName(serviceClass)
                }
        }

    private fun stubNotificationChannels(mockManager: NotificationManager) {
        whenever(mockManager.getNotificationChannel(Constants.Notifications.CHANNEL_ID))
            .thenReturn(
                NotificationChannel(
                    Constants.Notifications.CHANNEL_ID,
                    "Usage",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        whenever(mockManager.getNotificationChannel(Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2))
            .thenReturn(
                NotificationChannel(
                    Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2,
                    "AOD",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
    }

    @Test
    fun `constructor has no side effects and does not create channels until ensureChannels`() {
        notificationManager.deleteNotificationChannel(Constants.Notifications.CHANNEL_ID)
        notificationManager.deleteNotificationChannel(Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2)

        val freshHelper = NotificationHelper(context, navigationProvider, permissionManager)
        org.junit.Assert.assertNull(notificationManager.getNotificationChannel(Constants.Notifications.CHANNEL_ID))

        freshHelper.ensureChannels()
        assertNotNull(notificationManager.getNotificationChannel(Constants.Notifications.CHANNEL_ID))
    }

    @Test
    fun `aod summary channel is created with low importance and quiet attributes`() {
        val channel =
            notificationManager.getNotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2,
            )
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals(
            context.getString(R.string.notification_channel_aod_summary_name),
            channel.name,
        )
        org.junit.Assert.assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertFalse(channel.canShowBadge())
    }

    @Test
    fun `ensureChannels migrates old aod summary channel to v2 channel and deletes old channel`() {
        val oldChannel =
            NotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID,
                "Old AOD",
                NotificationManager.IMPORTANCE_MIN,
            )
        notificationManager.createNotificationChannel(oldChannel)
        assertNotNull(notificationManager.getNotificationChannel(Constants.Notifications.AOD_SUMMARY_CHANNEL_ID))

        val migrationHelper = NotificationHelper(context, navigationProvider, permissionManager)
        migrationHelper.ensureChannels()

        assertNotNull(
            notificationManager.getNotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2,
            ),
        )
        org.junit.Assert.assertNull(
            notificationManager.getNotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID,
            ),
        )
    }

    @Test
    fun `ensureChannels handles missing old channel idempotently`() {
        notificationManager.deleteNotificationChannel(Constants.Notifications.AOD_SUMMARY_CHANNEL_ID)
        notificationManager.deleteNotificationChannel(Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2)

        val freshHelper = NotificationHelper(context, navigationProvider, permissionManager)
        freshHelper.ensureChannels()

        assertNotNull(
            notificationManager.getNotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2,
            ),
        )
    }

    @Test
    fun `sendUsageNotification does nothing if permission is missing`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(false)

        helper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.TRAFFIC)

        val shadowNotificationManager = shadowOf(notificationManager)
        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun `sendUsageNotification notifies if permission is granted`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        helper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.TRAFFIC)

        val shadowNotificationManager = shadowOf(notificationManager)
        // 1 usage notification + 1 group summary notification = 2
        assertEquals(2, shadowNotificationManager.allNotifications.size)
        val usageId =
            NotificationHelper.BASE_NOTIFICATION_ID +
                (0 * NotificationHelper.SLOT_OFFSET) +
                UsageNotificationType.TRAFFIC.idOffset
        val notification = shadowNotificationManager.getNotification(usageId)
        assertNotNull(notification)
        val title =
            notification!!
                .extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString()
        val text =
            notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                .toString()
        assertEquals("Title", title)
        assertEquals("Message", text)
    }

    @Test
    fun `sendUsageNotification reports success when only group summary update fails`() {
        val mockManager: NotificationManager = mock()
        stubNotificationChannels(mockManager)
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)
        whenever(mockManager.areNotificationsEnabled()).thenReturn(true)
        doThrow(RuntimeException("summary unavailable"))
            .whenever(mockManager)
            .notify(eq(NotificationHelper.GROUP_SUMMARY_NOTIFICATION_ID), any<Notification>())
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)

        val success = testHelper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.MINUTES)

        assertTrue(success)
        verify(mockManager).notify(
            eq(NotificationHelper.BASE_NOTIFICATION_ID),
            any<Notification>(),
        )
        verify(mockManager).notify(
            eq(NotificationHelper.GROUP_SUMMARY_NOTIFICATION_ID),
            any<Notification>(),
        )
    }

    @Test
    fun `sendUsageNotification publishes group summary notification with required attributes`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        helper.sendUsageNotification("Child Title", "Message", 0, UsageNotificationType.MINUTES)

        val shadowNotificationManager = shadowOf(notificationManager)
        val summaryNotification =
            shadowNotificationManager.getNotification(
                NotificationHelper.GROUP_SUMMARY_NOTIFICATION_ID,
            )
        assertNotNull(summaryNotification)
        assertTrue(NotificationCompat.isGroupSummary(summaryNotification!!))
        assertEquals("usage_monitor_group", summaryNotification.group)
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, summaryNotification.groupAlertBehavior)

        val title =
            summaryNotification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString()
        val text =
            summaryNotification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                .toString()

        assertEquals(context.getString(R.string.notification_channel_name), title)
        assertEquals(context.getString(R.string.notification_channel_desc), text)
    }

    @Test
    fun `group summary content remains stable across multiple child notifications`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        helper.sendUsageNotification("Slot 0 Minutes", "Msg 1", 0, UsageNotificationType.MINUTES)
        val summary1 = shadowOf(notificationManager).getNotification(NotificationHelper.GROUP_SUMMARY_NOTIFICATION_ID)
        val text1 = summary1!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

        helper.sendUsageNotification("Slot 1 Traffic", "Msg 2", 1, UsageNotificationType.TRAFFIC)
        val summary2 = shadowOf(notificationManager).getNotification(NotificationHelper.GROUP_SUMMARY_NOTIFICATION_ID)
        val text2 = summary2!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

        assertEquals(context.getString(R.string.notification_channel_desc), text1)
        assertEquals(context.getString(R.string.notification_channel_desc), text2)
        assertEquals(text1, text2)
    }

    @Test
    fun `notification IDs and slots are unique without collisions`() {
        val minSlot0 =
            NotificationHelper.BASE_NOTIFICATION_ID +
                (0 * NotificationHelper.SLOT_OFFSET) +
                UsageNotificationType.MINUTES.idOffset
        val trafSlot0 =
            NotificationHelper.BASE_NOTIFICATION_ID +
                (0 * NotificationHelper.SLOT_OFFSET) +
                UsageNotificationType.TRAFFIC.idOffset
        val minSlot1 =
            NotificationHelper.BASE_NOTIFICATION_ID +
                (1 * NotificationHelper.SLOT_OFFSET) +
                UsageNotificationType.MINUTES.idOffset
        val trafSlot1 =
            NotificationHelper.BASE_NOTIFICATION_ID +
                (1 * NotificationHelper.SLOT_OFFSET) +
                UsageNotificationType.TRAFFIC.idOffset

        val ids =
            setOf(
                minSlot0,
                trafSlot0,
                minSlot1,
                trafSlot1,
                NotificationHelper.AOD_SUMMARY_NOTIFICATION_ID,
                NotificationHelper.GROUP_SUMMARY_NOTIFICATION_ID,
            )
        assertEquals(6, ids.size)
    }

    @Test
    fun `sendAodSummaryNotification posts notification when permission granted`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        val success = helper.sendAodSummaryNotification("AOD Title", "AOD Line", "Expanded text")

        assertTrue(success)
        val shadowNotificationManager = shadowOf(notificationManager)
        assertEquals(1, shadowNotificationManager.allNotifications.size)
        val notification = shadowNotificationManager.allNotifications[0]
        val title =
            notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString()
        val text =
            notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                .toString()
        val bigText =
            notification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                .toString()
        assertEquals("AOD Title", title)
        assertEquals("AOD Line", text)
        assertEquals("Expanded text", bigText)
        assertNotEquals(0, notification.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
    }

    @Test
    fun `sendAodSummaryNotification returns false when permission missing`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(false)

        val success = helper.sendAodSummaryNotification("Title", "Line", "Expanded")

        assertFalse(success)
        val shadowNotificationManager = shadowOf(notificationManager)
        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun `sendAodSummaryNotification returns false when channel is blocked`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        val blockedChannel =
            NotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2,
                "AOD Channel",
                NotificationManager.IMPORTANCE_NONE,
            )
        notificationManager.createNotificationChannel(blockedChannel)

        val success = helper.sendAodSummaryNotification("Title", "Line", "Expanded")

        assertFalse(success)
        val shadowNotificationManager = shadowOf(notificationManager)
        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun `cancelAodSummaryNotification removes notification`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)
        helper.sendAodSummaryNotification("Title", "Line", "Expanded")

        val shadowNotificationManager = shadowOf(notificationManager)
        assertEquals(1, shadowNotificationManager.allNotifications.size)

        helper.cancelAodSummaryNotification()

        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun `isAodSummaryAvailable returns true in base scenario`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        assertTrue(helper.isAodSummaryAvailable())
    }

    @Test
    fun `isAodSummaryAvailable remains true when runtime permission is missing`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(false)

        assertTrue(helper.isAodSummaryAvailable())
    }

    @Test
    fun `isAodSummaryAvailable returns false when channel is blocked`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        val blockedChannel =
            NotificationChannel(
                Constants.Notifications.AOD_SUMMARY_CHANNEL_ID_V2,
                "AOD Channel",
                NotificationManager.IMPORTANCE_NONE,
            )
        notificationManager.createNotificationChannel(blockedChannel)

        assertFalse(helper.isAodSummaryAvailable())
    }

    @Test
    fun `sendUsageNotification handles null NotificationManager gracefully without throwing`() {
        val nullServiceContext =
            object : android.content.ContextWrapper(context) {
                override fun getSystemService(name: String): Any? = null

                override fun getSystemServiceName(serviceClass: Class<*>): String? = null
            }

        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        val nullServiceHelper =
            NotificationHelper(nullServiceContext, navigationProvider, permissionManager)

        nullServiceHelper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.TRAFFIC)
        nullServiceHelper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.TRAFFIC)

        val shadowNotificationManager = shadowOf(notificationManager)
        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun `aod summary methods handle null NotificationManager gracefully`() {
        val nullServiceContext =
            object : android.content.ContextWrapper(context) {
                override fun getSystemService(name: String): Any? = null

                override fun getSystemServiceName(serviceClass: Class<*>): String? = null
            }

        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)

        val nullServiceHelper =
            NotificationHelper(nullServiceContext, navigationProvider, permissionManager)

        assertFalse(nullServiceHelper.sendAodSummaryNotification("Title", "Line", "Text"))
        nullServiceHelper.cancelAodSummaryNotification()
        assertFalse(nullServiceHelper.isAodSummaryAvailable())
        assertFalse(nullServiceHelper.isAodSummaryNotificationActive())
    }

    @Test
    fun `isAodSummaryNotificationActive returns true when notification is posted`() {
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)
        helper.sendAodSummaryNotification("Title", "Line", "Expanded")

        assertTrue(helper.isAodSummaryNotificationActive())
    }

    @Test
    fun `isAodSummaryNotificationActive returns false when no notification posted`() {
        assertFalse(helper.isAodSummaryNotificationActive())
    }

    @Test
    fun `isAodSummaryNotificationActive returns false when NotificationManager is null`() {
        val nullServiceContext =
            object : android.content.ContextWrapper(context) {
                override fun getSystemService(name: String): Any? = null

                override fun getSystemServiceName(serviceClass: Class<*>): String? = null
            }
        val nullServiceHelper =
            NotificationHelper(nullServiceContext, navigationProvider, permissionManager)
        assertFalse(nullServiceHelper.isAodSummaryNotificationActive())
    }

    @Test
    fun `sequential calls to ensureChannels result in one createNotificationChannel call per channel`() {
        val mockManager: NotificationManager = mock()
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)
        testHelper.ensureChannels()
        testHelper.ensureChannels()
        testHelper.ensureChannels()

        verify(mockManager, org.mockito.kotlin.times(2)).createNotificationChannel(any())
    }

    @Test
    fun `notification sends do not recreate channels after successful initialization`() {
        val mockManager: NotificationManager = mock()
        stubNotificationChannels(mockManager)
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)
        whenever(mockManager.areNotificationsEnabled()).thenReturn(true)
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)
        testHelper.ensureChannels()

        testHelper.sendUsageNotification("Title", "Msg", 0, UsageNotificationType.MINUTES)
        testHelper.sendAodSummaryNotification("AOD", "Line", "Expanded")

        verify(mockManager, org.mockito.kotlin.times(2)).createNotificationChannel(any())
    }

    @Test
    fun `sendUsageNotification retries channel setup after startup creation failure`() {
        val mockManager: NotificationManager = mock()
        stubNotificationChannels(mockManager)
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)
        whenever(mockManager.areNotificationsEnabled()).thenReturn(true)
        var createAttempts = 0
        doAnswer {
            createAttempts++
            if (createAttempts == 1) throw RuntimeException("temporary platform error")
            null
        }.whenever(mockManager).createNotificationChannel(any())
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)

        testHelper.ensureChannels()
        val sent = testHelper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.MINUTES)

        assertTrue(sent)
        assertEquals(3, createAttempts)
    }

    @Test
    fun `sendUsageNotification does not report success when channel remains unavailable`() {
        val mockManager: NotificationManager = mock()
        whenever(permissionManager.hasNotificationPermission()).thenReturn(true)
        whenever(mockManager.areNotificationsEnabled()).thenReturn(true)
        whenever(mockManager.getNotificationChannel(Constants.Notifications.CHANNEL_ID)).thenReturn(null)
        doThrow(RuntimeException("platform error")).whenever(mockManager).createNotificationChannel(any())
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)

        testHelper.ensureChannels()
        val sent = testHelper.sendUsageNotification("Title", "Message", 0, UsageNotificationType.MINUTES)

        assertFalse(sent)
        verify(mockManager, org.mockito.kotlin.never()).notify(any<Int>(), any<Notification>())
    }

    @Test
    fun `changing app locale between ensureChannels calls recreates notification channels`() {
        val mockManager: NotificationManager = mock()
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)

        setTestAppLocale(LocaleListCompat.forLanguageTags("en"))
        testHelper.ensureChannels()

        setTestAppLocale(LocaleListCompat.forLanguageTags("de"))
        testHelper.ensureChannels()

        verify(mockManager, org.mockito.kotlin.times(4)).createNotificationChannel(any())
    }

    @Test
    fun `RuntimeException from createNotificationChannel is not thrown and does not set initialization flag`() {
        val mockManager: NotificationManager = mock()
        doThrow(RuntimeException("Platform error")).whenever(mockManager).createNotificationChannel(any())
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)

        testHelper.ensureChannels()
        verify(mockManager, org.mockito.kotlin.times(1)).createNotificationChannel(any())

        testHelper.ensureChannels()
        verify(mockManager, org.mockito.kotlin.times(2)).createNotificationChannel(any())
    }

    @Test
    fun `deletion of legacy channel is executed once per process`() {
        val mockManager: NotificationManager = mock()
        val wrappedContext = createContextWithMockManager(mockManager)
        val testHelper = NotificationHelper(wrappedContext, navigationProvider, permissionManager)

        setTestAppLocale(LocaleListCompat.forLanguageTags("en"))
        testHelper.ensureChannels()

        setTestAppLocale(LocaleListCompat.forLanguageTags("fr"))
        testHelper.ensureChannels()

        verify(
            mockManager,
            org.mockito.kotlin.times(1),
        ).deleteNotificationChannel(Constants.Notifications.AOD_SUMMARY_CHANNEL_ID)
    }
}
