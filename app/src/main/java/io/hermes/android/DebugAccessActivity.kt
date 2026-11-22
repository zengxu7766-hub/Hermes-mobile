package io.hermes.android

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** 权限设置页：普通权限（位置/文件）、电池白名单、无障碍、设备访问开关。 */
class DebugAccessActivity : LocalizedActivity() {
    private var locationGranted by mutableStateOf(false)
    private val requestLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        locationGranted = granted
    }
    private fun refreshLocation() {
        locationGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ManagerTheme {
            var batteryExempt by remember { mutableStateOf(getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) }
            fun open(intent: Intent) { runCatching { startActivity(intent) } }
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) {
                    batteryExempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
                    refreshLocation()
                } }
                lifecycle.addObserver(observer)
                refreshLocation()
                onDispose { lifecycle.removeObserver(observer) }
            }
            PermissionsPage(
                batteryExempt = batteryExempt,
                onBack = { finish() },
                onBatterySettings = { open(BackgroundGuide.intents(this@DebugAccessActivity, BackgroundTopic.BATTERY).first()) },
                onAccessibilitySettings = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                onStorageSettings = {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= 30) {
                            open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                        } else open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                },
                storageGranted = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager(),
                locationGranted = locationGranted,
                onLocationSettings = {
                    if (locationGranted) {
                        runCatching { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                    } else requestLocation.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
                },
            )
        } }
    }
}
