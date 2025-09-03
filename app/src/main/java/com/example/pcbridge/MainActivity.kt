package com.example.pcbridge

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MainScreen() }
    }
}

@OptIn(ExperimentalMaterial3Api::class) // 일부 Material3 컴포넌트 경고 억제용
@Composable
private fun MainScreen() {
    val ctx = LocalContext.current

    // 알림 권한 요청 런처 (Android 13+)
    val reqNotifPerm = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _: Boolean ->  /* granted/denied 필요시 처리 */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            reqNotifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var url by remember {
        mutableStateOf(TextFieldValue("ws://192.168.0.10:8000/ws?deviceId=tab1"))
    }
    var log by remember { mutableStateOf("") }
    val appendLog: (String) -> Unit = { msg ->
        log = if (log.isEmpty()) msg else "$log\n$msg"
    }

    // WS_EVENT 브로드캐스트 수신 → 로그에 표시
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val msg = intent.getStringExtra("msg") ?: return
                appendLog(msg)
            }
        }
        val filter = IntentFilter("WS_EVENT")
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            ctx.registerReceiver(receiver, filter)
        }
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }

    fun startWs() {
        val u = url.text.trim()
        if (u.isBlank()) {
            appendLog("URL이 비어있어요.")
            return
        }
        val i = Intent(ctx, WsService::class.java).apply {
            action = WsService.ACTION_START
            putExtra(WsService.EXTRA_WSURL, u)
        }
        ContextCompat.startForegroundService(ctx, i)
        appendLog("서비스 시작 요청: $u")
    }

    fun stopWs() {
        val i = Intent(ctx, WsService::class.java).apply { action = WsService.ACTION_STOP }
        ctx.startService(i)
        appendLog("서비스 중지 요청")
    }

    // ---- UI ----
    Scaffold(
        topBar = { TopAppBar(title = { Text("PCBridge") }) }
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .padding(16.dp)
                .fillMaxSize()
        ) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("WebSocket URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { startWs() }) { Text("Start") }
                OutlinedButton(onClick = { stopWs() }) { Text("Stop") }
            }
            Spacer(Modifier.height(12.dp))
            Text("Logs", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                text = log,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            )
        }
    }
}
