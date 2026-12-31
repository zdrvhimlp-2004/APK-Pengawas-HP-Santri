package com.pondok.pengawasan.ustadz

import com.pondok.pengawasan.ui.toEnd
import com.pondok.pengawasan.ui.Neo
import com.pondok.pengawasan.ui.NeoButton
import com.pondok.pengawasan.ui.LoadingDots
import com.pondok.pengawasan.ui.Group
import com.pondok.pengawasan.ui.Mascot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import com.pondok.pengawasan.ui.NeoField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.data.ApiClient
import com.pondok.pengawasan.data.RulesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Password tidak disimpan. Sesi hanya ada di memori. */
@Composable
fun LoginScreen(onLoggedIn: (ApiClient) -> Unit, onChangeMode: () -> Unit) {
    val context = LocalContext.current
    val store = remember { RulesStore(context) }
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(store.serverUrl) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Mascot(120.dp, Modifier.align(Alignment.CenterHorizontally))
        Group("Masuk Ustadz", Neo.Blue) {
            NeoField(url, { url = it }, label = { Text("Alamat server (https://...)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            NeoField(username, { username = it }, label = { Text("ID admin") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            NeoField(password, { password = it }, label = { Text("Password") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            NeoButton(
                enabled = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                onClick = {
                    busy = true
                    message = ""
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { ApiClient(url).apply { login(username, password) } }
                        }
                        busy = false
                        password = ""
                        result.onSuccess {
                            store.serverUrl = it.baseUrl
                            onLoggedIn(it)
                        }.onFailure { message = "Gagal: ${it.message}" }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { if (busy) LoadingDots() else Text("Masuk") }
        }
        NeoButton(modifier = Modifier.toEnd(), color = Neo.Purple, onClick = onChangeMode) { Text("Ganti mode") }
    }
}
