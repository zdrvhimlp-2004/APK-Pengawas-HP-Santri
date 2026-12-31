package com.pondok.pengawasan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.R
import kotlinx.coroutines.delay

/** Hanya satu bagian yang terbuka: membuka yang lain menutup yang ini. */
object OpenSection {
    var title by mutableStateOf("")
}

/** Kotak pembungkus berjudul yang selalu terbuka, gayanya sama dengan Section. */
@Composable
fun Group(title: String, color: Color, content: @Composable ColumnScope.() -> Unit) {
    NeoCard(Modifier.fillMaxWidth().padding(top = 8.dp), color = lerp(color, Color.White, 0.72f)) {
        Text(title, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth().background(color).padding(horizontal = 16.dp, vertical = 12.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).background(Neo.Ink))
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** Tombol berdampingan kiri dan kanan (beri weight(1f) pada tiap tombol). */
@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** Kotak kecil di dalam bagian: satu untuk filter, satu untuk tombol, jadi barisnya terpisah. Sama dengan web. */
@Composable
fun ToolBox(title: String, color: Color = Color(0xFFFFFAF0), content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().background(color, shape).border(2.dp, Neo.Ink, shape)
            .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = Neo.Ink.copy(alpha = 0.7f))
        content()
    }
}

@Composable
fun FilterBox(content: @Composable ColumnScope.() -> Unit) = ToolBox("Cari & filter", content = content)

@Composable
fun ButtonBox(content: @Composable RowScope.() -> Unit) = ToolBox("Tombol", Color(0xFFF0E6FF)) { ButtonRow(content) }

/** Kapan isi daftar dihapus otomatis. Ditaruh di atas nomor halaman, rata kiri. */
@Composable
fun KeepNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
}

/** Bagian yang dibuka-tutup dengan mengetuk judulnya. Awalnya tertutup, dan isinya berwarna lebih muda dari judulnya. */
@Composable
fun Section(title: String, color: Color, content: @Composable ColumnScope.() -> Unit) {
    val open = OpenSection.title == title
    val head = remember { BringIntoViewRequester() }
    // Bagian di atasnya baru tertutup: gulung supaya judul ini tetap terlihat.
    LaunchedEffect(open) {
        if (open) {
            delay(50)
            head.bringIntoView()
        }
    }
    NeoCard(Modifier.fillMaxWidth().padding(top = 8.dp), color = lerp(color, Color.White, 0.72f)) {
        Row(
            Modifier.bringIntoViewRequester(head).fillMaxWidth().background(color)
                .clickable { OpenSection.title = if (open) "" else title }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Symbol(if (open) R.drawable.ic_minus else R.drawable.ic_plus)
        }
        if (open) {
            Box(Modifier.fillMaxWidth().height(3.dp).background(Neo.Ink))
            Column(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}
