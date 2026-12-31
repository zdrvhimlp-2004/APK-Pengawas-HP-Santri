package com.pondok.pengawasan.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pondok.pengawasan.R
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Marker
import java.io.File

/** Satu tanda di peta. detail = tanggal dan jam datanya. */
data class MapPoint(val title: String, val detail: String, val lat: Double, val lng: Double, val me: Boolean = false,
    val online: Boolean = true)

/**
 * Peta OpenStreetMap (pustaka osmdroid) dengan tanda semua titik. Tombolnya bertingkat dari satu tombol kecil
 * di pojok kiri bawah, sama dengan di web. many = peta semua HP (ada daftar HP).
 * Lokasi sendiri hanya dipakai di layar ini, tidak dikirim ke server.
 */
@Composable
fun PhoneMap(points: List<MapPoint>, modifier: Modifier, many: Boolean = false, onOpen: (MapPoint) -> Unit) {
    var me by remember { mutableStateOf<Location?>(null) }
    var showMe by remember { mutableStateOf(false) }
    var wantMe by remember { mutableStateOf(false) } // pindah ke lokasi sendiri begitu ditemukan
    var message by remember { mutableStateOf("") }
    var map by remember { mutableStateOf<MapView?>(null) }
    val all = points + listOfNotNull(me?.let { MapPoint("Kamu", "", it.latitude, it.longitude, me = true) })

    fun goTo(lat: Double, lng: Double) {
        val view = map ?: return
        view.tag = "digeser"
        view.controller.setZoom(17.0)
        view.controller.setCenter(GeoPoint(lat, lng))
    }

    val askMe = rememberMyPlace(showMe, onDenied = {
        wantMe = false
        message = "Izin lokasi ditolak."
    }, onAllowed = { showMe = true }) { place ->
        me = place
        if (place != null) {
            message = ""
            if (wantMe) {
                wantMe = false
                goTo(place.latitude, place.longitude)
            }
        }
    }
    fun find() {
        message = "Mencari lokasimu..."
        askMe()
    }

    Box(modifier) {
        AndroidView(
            factory = { context -> createMap(context).also { map = it } },
            update = { draw(it, all) },
            onRelease = { it.onDetach() },
            modifier = Modifier.fillMaxSize(),
        )
        val here = me
        val note = if (here != null && points.size == 1) {
            val result = FloatArray(1)
            Location.distanceBetween(here.latitude, here.longitude, points[0].lat, points[0].lng, result)
            "Jarak ke HP: " + if (result[0] < 1000) "${result[0].toInt()} m" else "%.1f km".format(result[0] / 1000)
        } else message
        if (note.isNotEmpty()) {
            NeoCard(Modifier.align(Alignment.TopEnd).padding(10.dp), color = Neo.Green) {
                Text(note, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        MapMenu(
            points, many, showMe, Modifier.align(Alignment.BottomStart).padding(10.dp),
            onAll = {
                wantMe = false
                map?.let {
                    it.tag = null
                    draw(it, all)
                }
            },
            onToggleMe = {
                if (showMe) {
                    showMe = false
                    wantMe = false
                    message = ""
                } else find()
            },
            onGoMe = {
                val place = me
                if (place != null) goTo(place.latitude, place.longitude)
                else {
                    wantMe = true
                    if (!showMe) find()
                }
            },
            onPick = { goTo(it.lat, it.lng) },
            onOpen = onOpen,
        )
    }
}

private const val LIST_SIZE = 3 // per halaman, supaya tidak perlu digulung

@Composable
private fun MapMenu(
    points: List<MapPoint>,
    many: Boolean,
    showMe: Boolean,
    modifier: Modifier,
    onAll: () -> Unit,
    onToggleMe: () -> Unit,
    onGoMe: () -> Unit,
    onPick: (MapPoint) -> Unit,
    onOpen: (MapPoint) -> Unit,
) {
    var level by remember { mutableStateOf("") } // "" (tertutup), main, me, atau list
    var page by remember { mutableStateOf(1) }

    @Composable
    fun item(label: String, color: Color, onClick: () -> Unit) =
        NeoButton(compact = true, color = color, onClick = onClick) { Text(label) }

    @Composable
    fun back() = NeoButton(compact = true, color = Neo.Orange, onClick = { level = "main" }) {
        Symbol(R.drawable.ic_back)
        Text("Kembali")
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (level) {
            "main" -> {
                if (many) item("Daftar HP", Neo.Yellow) { level = "list" }
                else NeoLink("Buka di Google Maps", boxed = true) { points.firstOrNull()?.let(onOpen) }
                item(if (many) "Semua HP" else "Ke lokasi HP", Neo.Green, onAll)
                item("Lokasi saya", Neo.Blue) { level = "me" }
            }

            "me" -> {
                item(if (showMe) "Sembunyikan lokasi saya" else "Tampilkan lokasi saya", Neo.Purple, onToggleMe)
                item("Ke lokasi saya", Neo.Green, onGoMe)
                back()
            }

            "list" -> {
                val pages = maxOf(1, (points.size + LIST_SIZE - 1) / LIST_SIZE)
                val current = page.coerceAtMost(pages)
                val from = (current - 1) * LIST_SIZE
                points.drop(from).take(LIST_SIZE).forEachIndexed { index, point ->
                    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NeoButton(compact = true, onClick = { onPick(point) }) {
                            Column {
                                Text("${from + index + 1}. ${point.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(point.detail + if (point.online) "" else ", offline",
                                    style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                        }
                        NeoLink("Buka di Google Maps", boxed = true) { onOpen(point) }
                    }
                }
                if (points.isEmpty()) item("Belum ada HP yang mengirim lokasi", Neo.Yellow) { level = "main" }
                else Pager(current, pages) { page = it }
                back()
            }
        }
        NeoButton(compact = true, color = if (level.isEmpty()) Neo.Yellow else Neo.Pink,
            onClick = { level = if (level.isEmpty()) "main" else "" }) {
            Symbol(if (level.isEmpty()) R.drawable.ic_menu else R.drawable.ic_close, Modifier)
        }
    }
}

private fun createMap(context: Context): MapView {
    Configuration.getInstance().apply {
        userAgentValue = context.packageName
        osmdroidBasePath = File(context.cacheDir, "peta")
        osmdroidTileCache = File(context.cacheDir, "peta/gambar")
    }
    return MapView(context).apply {
        setTileSource(TileSourceFactory.MAPNIK)
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER) // cukup dicubit
        controller.setZoom(5.0)
        controller.setCenter(GeoPoint(-2.5, 118.0))
        // Geser peta, bukan menggulung halaman.
        @SuppressLint("ClickableViewAccessibility")
        fun hold() = setOnTouchListener { view, _ ->
            view.parent?.requestDisallowInterceptTouchEvent(true)
            view.tag = "digeser" // setelah digeser sendiri, peta berhenti mengikuti HP
            false
        }
        hold()
        onResume()
    }
}

private fun draw(map: MapView, points: List<MapPoint>) {
    map.overlays.clear()
    map.overlays.add(CopyrightOverlay(map.context))
    // Kalau HP-nya banyak, namanya baru muncul saat tandanya diketuk supaya tidak bertumpuk.
    val labels = points.size <= 15
    points.forEach { point ->
        map.overlays.add(Marker(map).apply {
            position = GeoPoint(point.lat, point.lng)
            icon = BitmapDrawable(map.resources, pin(map.context, point, labels))
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = point.title
            snippet = point.detail
        })
    }
    if (points.isNotEmpty() && map.tag == null) {
        val show = Runnable {
            if (points.size == 1) {
                map.controller.setZoom(16.0)
                map.controller.setCenter(GeoPoint(points[0].lat, points[0].lng))
            } else {
                val box = BoundingBox.fromGeoPoints(points.map { GeoPoint(it.lat, it.lng) })
                map.zoomToBoundingBox(box, false, 110, 16.0, null)
            }
        }
        if (map.width > 0) show.run() else map.addOnFirstLayoutListener { _, _, _, _, _ -> show.run() }
    }
    map.invalidate()
}

/** Tanda berbentuk pin, dengan nama dan waktu di atasnya. */
private fun pin(context: Context, point: MapPoint, label: Boolean): Bitmap {
    val d = context.resources.displayMetrics.density
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12 * d
        color = Neo.Ink.toArgb()
        textAlign = Paint.Align.CENTER
    }
    val lines = if (label) listOf(point.title.take(28), point.detail).filter { it.isNotEmpty() } else emptyList()
    val boxHeight = if (lines.isEmpty()) 0f else lines.size * 15 * d + 8 * d
    val width = maxOf(34 * d, (lines.maxOfOrNull { text.measureText(it) } ?: 0f) + 18 * d)
    val height = boxHeight + 38 * d
    val bitmap = Bitmap.createBitmap(width.toInt() + 1, height.toInt() + 1, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * d
        color = Neo.Ink.toArgb()
    }
    if (lines.isNotEmpty()) {
        val box = RectF(d, d, width - d, boxHeight - d)
        fill.color = Neo.Yellow.toArgb()
        canvas.drawRoundRect(box, 7 * d, 7 * d, fill)
        canvas.drawRoundRect(box, 7 * d, 7 * d, line)
        lines.forEachIndexed { i, value -> canvas.drawText(value, width / 2, (i + 1) * 15 * d + d, text) }
    }
    val x = width / 2
    val y = boxHeight + 15 * d
    val r = 12 * d
    val drop = Path().apply {
        moveTo(x, height - d)
        cubicTo(x - r * 0.4f, y + r * 1.3f, x - r, y + r * 0.8f, x - r, y)
        arcTo(RectF(x - r, y - r, x + r, y + r), 180f, 180f)
        cubicTo(x + r, y + r * 0.8f, x + r * 0.4f, y + r * 1.3f, x, height - d)
        close()
    }
    fill.color = (if (point.me) Neo.Blue else Neo.Red).toArgb()
    canvas.drawPath(drop, fill)
    canvas.drawPath(drop, line)
    fill.color = Neo.Ink.toArgb()
    canvas.drawCircle(x, y, 4 * d, fill)
    return bitmap
}

/** Ikuti lokasi HP yang sedang mencari selama on. Hasilnya fungsi untuk meminta izin lalu menyalakannya. */
@Composable
private fun rememberMyPlace(
    on: Boolean,
    onDenied: () -> Unit,
    onAllowed: () -> Unit,
    onChange: (Location?) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val changed by rememberUpdatedState(onChange)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) onAllowed() else onDenied()
    }
    if (on) {
        DisposableEffect(Unit) {
            val manager = context.getSystemService(LocationManager::class.java)
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) = changed(location)

                // Wajib ada di Android 10 ke bawah.
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                @SuppressLint("MissingPermission")
                fun listen() = manager.requestLocationUpdates(provider, 3000L, 0f, listener, Looper.getMainLooper())
                runCatching { listen() }
            }
            onDispose {
                manager.removeUpdates(listener)
                changed(null)
            }
        }
    }
    return {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) onAllowed()
        else ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
}
