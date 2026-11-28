package com.openmind.harness

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI

/** Colors for the settings text fields (theme only, no other colors). */
@Composable
fun settingsFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = OmhText,
    unfocusedTextColor = OmhText,
    focusedBorderColor = OmhAccent,
    unfocusedBorderColor = OmhBorder,
    focusedLabelColor = OmhAccentLight,
    unfocusedLabelColor = OmhMuted,
    cursorColor = OmhAccent
)

/** Settings: provider configuration (functional), connectors, plugins. */
@Composable
fun SettingsScreen(activity: MainActivity) {
    val p = activity.prefix()
    var url by remember(p) { mutableStateOf(activity.prefs.getString(p + "url", activity.defaultUrl(p)) ?: activity.defaultUrl(p)) }
    var model by remember(p) { mutableStateOf(activity.prefs.getString(p + "model", "") ?: "") }
    var token by remember(p) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val keySaved = activity.prefs.contains(p + "key")

    Column(
        modifier = Modifier.fillMaxSize().background(OmhBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { activity.screen = "chat" }) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = OmhAccent)
            }
            Text(
                text = "Settings",
                color = OmhAccent,
                fontSize = 22.sp,
                modifier = Modifier.weight(1f)
            )
        }
        ProviderSelector(activity = activity)
        Text(
            text = "Provider settings",
            color = OmhText,
            fontSize = 18.sp,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it; error = null },
            label = { Text("HTTPS base URL", color = OmhMuted) },
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
            singleLine = true
        )
        OutlinedTextField(
            value = model,
            onValueChange = { model = it; error = null },
            label = { Text("Model ID", color = OmhMuted) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            colors = settingsFieldColors(),
            singleLine = true
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it; error = null },
            label = { Text(if (keySaved) "API key (saved)" else "API key", color = OmhMuted) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            colors = settingsFieldColors(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        error?.let {
            Text(it, color = OmhAccentLight, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Row(modifier = Modifier.padding(top = 16.dp)) {
            Button(
                onClick = {
                    // Same validation + storage rules as the old dialog.
                    try {
                        val u = URI.create(url.trim())
                        val isHttps = "https".equals(u.scheme, ignoreCase = true)
                        val isDebugMockHttp = BuildConfig.DEBUG &&
                            "http".equals(u.scheme, ignoreCase = true) &&
                            (u.host == "10.0.2.2" || u.host == "localhost")
                        if ((!isHttps && !isDebugMockHttp) || u.host == null ||
                            u.userInfo != null || u.query != null || u.fragment != null ||
                            model.trim().isEmpty()
                        ) throw Exception()
                        val ed = activity.prefs.edit()
                            .putString(p + "url", u.toString())
                            .putString(p + "model", model.trim())
                        if (token.isNotEmpty()) ed.putString(p + "key", activity.encrypt(token))
                        if (!ed.commit()) throw Exception()
                        activity.screen = "chat"
                    } catch (e: Exception) {
                        error = "Valid HTTPS URL and model required; storage must be available"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = OmhAccent, contentColor = OmhBackground)
            ) {
                Text("Save")
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(onClick = {
                activity.prefs.edit().remove(p + "url").remove(p + "model").remove(p + "key").apply()
                url = activity.defaultUrl(p)
                model = ""
                token = ""
                error = null
            }) {
                Text("Remove", color = OmhAccentLight)
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = { activity.screen = "chat" }) {
                Text("Cancel", color = OmhMuted)
            }
        }
        Text(
            text = "Connectors",
            color = OmhText,
            fontSize = 18.sp,
            modifier = Modifier.padding(top = 24.dp, bottom = 8.dp)
        )
        ConnectorRow("OpenAI-compatible", "Chat completions over HTTPS")
        ConnectorRow("Anthropic", "Messages API over HTTPS")
        ConnectorRow("Mock provider", "Local test server (debug builds)")
        Text(
            text = "Plugins",
            color = OmhText,
            fontSize = 18.sp,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
        )
        ConnectorRow("OMH evidence (OMJB)", "Not installed in this prototype")
    }
}

@Composable
fun ConnectorRow(name: String, desc: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, color = OmhText, fontSize = 15.sp)
            Text(desc, color = OmhMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Runtime status (reference sidebar item; no local runtime in this prototype). */
@Composable
fun RuntimeScreen(activity: MainActivity) {
    val p = activity.prefix()
    val model = activity.prefs.getString(p + "model", "") ?: ""
    Column(
        modifier = Modifier.fillMaxSize().background(OmhBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { activity.screen = "chat" }) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = OmhAccent)
            }
            Text(
                text = "Runtime",
                color = OmhAccent,
                fontSize = 22.sp,
                modifier = Modifier.weight(1f)
            )
        }
        RuntimeRow("App version", "0.1.0-alpha.1")
        RuntimeRow("Provider", activity.providerNames[activity.selectedProvider])
        RuntimeRow("Model", if (model.isEmpty()) "Not configured" else model)
        RuntimeRow("API key", if (activity.prefs.contains(p + "key")) "Saved (encrypted)" else "Not saved")
        RuntimeRow("Messages", "${activity.messages.size} in history")
        Text(
            text = "This prototype is a native chat client. It does not run a local agent, terminal, or sandbox.",
            color = OmhMuted,
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 24.dp)
        )
    }
}

@Composable
fun RuntimeRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, color = OmhMuted, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = OmhText, fontSize = 15.sp)
    }
}
