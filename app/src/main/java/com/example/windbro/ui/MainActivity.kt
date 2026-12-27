package com.example.windbro.ui

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.windbro.api.DataCenter
import com.example.windbro.vpn.WindBroVpnService

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()
    private var pendingStart: (() -> Unit)? = null

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) pendingStart?.invoke()
        pendingStart = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { WindBroScreen() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.connected = WindBroVpnService.isRunning
    }

    private fun connect(dc: DataCenter) {
        val creds = vm.proxyCreds() ?: return
        val start = {
            val i = Intent(this, WindBroVpnService::class.java)
                .setAction(WindBroVpnService.ACTION_START)
                .putExtra(WindBroVpnService.EXTRA_HOSTNAMES, dc.tunnelHostnames.toTypedArray())
                .putExtra(WindBroVpnService.EXTRA_USER, creds.username)
                .putExtra(WindBroVpnService.EXTRA_PASS, creds.password)
            startForegroundService(i)
            vm.connected = true
        }
        val prep = VpnService.prepare(this)
        if (prep == null) start() else {
            pendingStart = start
            vpnPermission.launch(prep)
        }
    }

    private fun disconnect() {
        startService(Intent(this, WindBroVpnService::class.java).setAction(WindBroVpnService.ACTION_STOP))
        vm.connected = false
    }

    @Composable
    private fun WindBroScreen() {
        val ui = vm.ui
        val cap = ui.captcha
        if (cap != null) {
            CaptchaDialog(captcha = cap, onDone = { vm.onCaptchaDone(it) }, onCancel = { vm.onCaptchaCancel() })
        }
        when (ui.screen) {
            Screen.BUSY -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            Screen.LOGIN -> LoginScreen(
                ui = ui,
                onSignIn = { u, p, c -> vm.signIn(u, p, c) },
                onRetry = { vm.retryRestore() },
            )
            Screen.MAIN -> MainScreen(ui)
        }
    }

    @Composable
    private fun LoginScreen(ui: UiState, onSignIn: (String, String, String?) -> Unit, onRetry: () -> Unit) {
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("WindBro", style = MaterialTheme.typography.headlineMedium)
            Text("Sign in with your Windscribe account", style = MaterialTheme.typography.bodyMedium)

            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("Password (never saved)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("2FA code (if enabled)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onSignIn(user.trim(), pass, code.trim().ifEmpty { null }) },
                enabled = !ui.busy && user.isNotBlank() && pass.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text(if (ui.busy) "Signing in…" else "Sign in") }

            ui.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
            if (ui.retryVisible) {
                OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text("Try saved sign-in again")
                }
            }
        }
    }

    @Composable
    private fun MainScreen(ui: UiState) {
        val sel = vm.selected
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ui.username, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${if (ui.isPremium) "Pro" else "Free"} · ${ui.trafficLine}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = { vm.signOut { disconnect() } }) { Text("Sign out") }
            }

            Text(
                if (vm.connected) "Protected" else "Not protected",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text("Selected: ${sel?.displayName ?: "none"}")

            Button(
                onClick = { if (vm.connected) disconnect() else sel?.let { connect(it) } },
                enabled = vm.connected || sel != null,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text(if (vm.connected) "Disconnect" else "Connect") }

            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Text(
                "TCP only: games and calls (UDP) are blocked while connected.",
                style = MaterialTheme.typography.labelSmall,
            )

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ui.usable.forEach { (country, dcs) ->
                    item(key = "c-$country") {
                        Text(country, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(dcs, key = { "d-${it.id}" }) { dc ->
                        Card(
                            onClick = { if (!vm.connected) vm.selected = dc },
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (sel?.id == dc.id) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                        ) {
                            Text(
                                dc.displayName + if (dc.proOnly) "  · Pro" else "",
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
