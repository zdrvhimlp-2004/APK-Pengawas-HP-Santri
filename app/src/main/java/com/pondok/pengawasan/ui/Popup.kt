package com.pondok.pengawasan.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/** Tombol selebar isinya, menempel di kanan. */
fun Modifier.toEnd() = fillMaxWidth().wrapContentWidth(Alignment.End)

/** Popup konfirmasi, sama gayanya dengan web. typed diisi = tombol baru aktif setelah teks itu diketik. */
@Composable
fun NeoDialog(
    title: String,
    message: String,
    ok: String = "Ya",
    okColor: Color = Neo.Red,
    typed: String = "",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        NeoCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(message)
                if (typed.isNotEmpty()) {
                    Text("Untuk melanjutkan, ketik: $typed")
                    OutlinedTextField(input, { input = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    NeoButton(color = Neo.Purple, onClick = onDismiss) { Text("Batal") }
                    NeoButton(
                        color = okColor,
                        enabled = typed.isEmpty() || input.trim().equals(typed.trim(), ignoreCase = true),
                        onClick = onConfirm,
                    ) { Text(ok) }
                }
            }
        }
    }
}
