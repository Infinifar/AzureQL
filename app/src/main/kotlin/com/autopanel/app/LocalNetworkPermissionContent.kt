package com.autopanel.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopanel.core.data.remote.LocalNetworkAccess
import com.autopanel.core.ui.i18n.localizedText

@Composable
internal fun LocalNetworkPermissionContent(
    activity: ComponentActivity,
    access: LocalNetworkAccess,
    unlocked: Boolean,
    content: @Composable () -> Unit
) {
    if (Build.VERSION.SDK_INT < 37) {
        content()
        return
    }
    val needsPermission by access.permissionNeeded.collectAsStateWithLifecycle()
    val showNotice = unlocked && needsPermission
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    var offerSettings by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        offerSettings = !granted && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        if (granted) access.dismissNotice()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (access.hasPermission()) {
            offerSettings = false
            access.dismissNotice()
        }
    }

    Column(Modifier.fillMaxSize().then(if (showNotice) Modifier.statusBarsPadding() else Modifier)) {
        if (showNotice) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(
                        localizedText(
                            "此操作需要访问局域网。授权后请重试。",
                            "This action needs local network access. Allow access, then try again."
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = access::dismissNotice) {
                            Text(localizedText("稍后", "Not now"))
                        }
                        if (offerSettings) {
                            TextButton(onClick = {
                                activity.startActivity(Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", activity.packageName, null)
                                ))
                            }) {
                                Text(localizedText("应用设置", "App settings"))
                            }
                        }
                        TextButton(onClick = {
                            if (access.hasPermission()) access.dismissNotice()
                            else request.launch(permission)
                        }) {
                            Text(localizedText("允许访问", "Allow access"))
                        }
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) { content() }
    }
}
