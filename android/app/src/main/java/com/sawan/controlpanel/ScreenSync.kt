package com.sawan.controlpanel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager

/** Device admin with only the force-lock policy, used to switch the phone screen off. */
class AdminReceiver : DeviceAdminReceiver()

/** Turns the phone screen off/on to mirror the Mac's lock state. */
class ScreenControl(private val ctx: Context) {
    private val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
    private val pm = ctx.getSystemService(PowerManager::class.java)
    val admin = ComponentName(ctx, AdminReceiver::class.java)

    val isAdmin get() = dpm.isAdminActive(admin)

    fun lock(): Boolean {
        if (!isAdmin) return false
        dpm.lockNow()
        return true
    }

    // MainActivity has showWhenLocked, so waking the screen shows the panel over the keyguard.
    @Suppress("DEPRECATION")
    fun wake() {
        pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "controlpanel:wake",
        ).acquire(3_000)
    }

    /** Gives up device admin so the app can be uninstalled without a trip to Settings. */
    fun removeAdmin() {
        if (isAdmin) dpm.removeActiveAdmin(admin)
    }

    fun adminIntent(): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Lets Control Panel turn the screen off when your Mac locks.")
}

/** Keeps the process, CPU and Wi-Fi alive while the screen is off so the Mac's unlock event arrives. */
class LinkService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Mac connection", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Control Panel")
            .setContentText("Following your Mac's lock state")
            .setOngoing(true)
            .build()
        startForeground(1, n)
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "controlpanel:link").apply { acquire() }
        }
        if (wifi == null) {
            @Suppress("DEPRECATION")
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "controlpanel:link").apply { acquire() }
        }
        Controller.get(this).ensureRunning()
        return START_STICKY
    }

    override fun onDestroy() {
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "link"
    }
}
