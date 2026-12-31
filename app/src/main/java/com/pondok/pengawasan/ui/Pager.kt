package com.pondok.pengawasan.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.R

/** Nomor halaman saja (tanpa maju/mundur). Selalu tampil, walau hanya 1 halaman. */
@Composable
fun Pager(page: Int, pages: Int, onPick: (Int) -> Unit) {
    val span = 5
    val start = maxOf(1, minOf(page - span / 2, pages - span + 1))
    val numbers = (listOf(1) + (start..minOf(pages, start + span - 1)) + pages).distinct()
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        numbers.forEachIndexed { index, number ->
            if (index > 0 && number - numbers[index - 1] > 1) Symbol(R.drawable.ic_dots)
            NeoButton(
                compact = true,
                color = if (number == page) Neo.Ink else Neo.Yellow,
                onClick = { if (number != page) onPick(number) },
            ) { Text("$number") }
        }
    }
}
