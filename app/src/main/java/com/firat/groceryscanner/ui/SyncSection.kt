package com.firat.groceryscanner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.firat.groceryscanner.data.SupabaseSync

/**
 * 0.7.0 — Supabase sign-in + sync status, shown on the Stock
 * screen. Email/password sign-in (tap only, no voice input);
 * the session persists across restarts. When sync is not
 * configured in this build, only the status line shows and the
 * app works exactly as before, offline.
 */
@Composable
fun SyncSection(sync: SupabaseSync, modifier: Modifier = Modifier) {
    val state by sync.state.collectAsState()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("Supabase sync", style = MaterialTheme.typography.titleMedium)
            Text(
                state.status,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (state.configured && state.signedInEmail == null) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                Button(
                    onClick = {
                        sync.signIn(email, password)
                        password = ""
                    },
                    enabled = !state.busy && email.isNotBlank() && password.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    Text("Sign in and sync")
                }
            }
            if (state.configured && state.signedInEmail != null) {
                Row(modifier = Modifier.padding(top = 8.dp)) {
                    Button(
                        onClick = { sync.syncNow() },
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (state.busy) "Syncing…" else "Sync now")
                    }
                    OutlinedButton(
                        onClick = { sync.signOut() },
                        enabled = !state.busy,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 8.dp),
                    ) {
                        Text("Sign out")
                    }
                }
            }
        }
    }
}
