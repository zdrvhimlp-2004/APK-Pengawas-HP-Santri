# Perancangan Pengawasan Santri

File ini mencatat **konsep dan alasan di baliknya**. Cara memasang dan memakai ada di [README.md](README.md).
Kalau sebuah keputusan berubah, ubah juga di sini.

Terakhir diperbarui: 1 Januari 2027 (APK 0.10).

## 1. Tujuan

Pondok bisa mengatur dan memantau HP santri dari jauh. Santri dan wali **tahu dan sudah setuju**.

Ada tiga bagian:

| Bagian | Fungsi |
|---|---|
| APK mode **HP Santri** | Menjalankan aturan, mengirim laporan |
| APK mode **Ustadz** | Melihat dan mengatur HP santri dari HP ustadz |
| **Server** + panel web | Menyimpan data, menyampaikan aturan, mengirim peringatan |

APK-nya satu. Modenya dipilih saat pertama dibuka.

## 2. Prinsip yang tidak boleh dilanggar

1. **Tidak ada pengawasan rahasia.** Ikon tidak disembunyikan dan selalu ada notifikasi "HP ini dipantau".
2. **Telepon, SMS, dan panggilan darurat selalu bisa**, termasuk saat jam terkunci dan wajib balas.
3. **Tidak pernah merekam ketikan atau suara santri.**
4. **Situs dicatat namanya saja**, bukan link lengkap.
5. **Screenshot dan video hanya dengan izin santri.** Izin otomatis untuk screenshot bisa dicabut santri tanpa PIN.
6. **Foto kamera depan hanya setelah sandi salah 2 kali**, dan peringatannya tertulis di layar.
7. **Lokasi dikirim tanpa bertanya setiap kali**, tetapi disebutkan di notifikasi dan layar utama santri.

Fitur baru harus lolos ketujuh poin ini dulu.

## 3. Cara kerja

```
HP Santri  --laporan-->  Server  <--lihat dan atur--  Web admin / APK Ustadz
           <--aturan---          ---peringatan----->  Notifikasi HP, Gmail, WhatsApp
```

- **HP santri yang menghubungi server**, bukan sebaliknya. Karena itu perintah tidak langsung sampai:
  sekitar 1 menit saat layar menyala, 15 menit atau lebih saat layar mati.
- Aturan disimpan di HP, jadi blokir, jam terkunci, dan alarm tetap jalan tanpa internet.
- Setiap HP punya token sendiri. HP santri tidak bisa membaca data HP lain.
- HP dikenali dari hash Android ID. Pasang ulang kembali ke kartu lama; reset pabrik dianggap HP baru.

## 4. Konsep tiap fitur

| Fitur | Konsep |
|---|---|
| Blokir aplikasi | Dikenali dari nama paket, tanpa membaca isi layar |
| Penutup layar | Muncul sebelum aplikasi terblokir ditutup, paling lama 4 detik. Tanpa izin tambahan |
| Cara blokir | Bawaan tanpa sandi (langsung ditutup). Pilihan: sandi angka, terbuka 5 menit |
| Jam terkunci | Pada jam tertentu semua aplikasi ditutup, kecuali yang diizinkan |
| Situs | VPN lokal di HP, hanya memeriksa nama situs (DNS) |
| Lokasi | Dikirim berkala. Bisa diminta sekarang, atau dilacak tiap 10 detik selama 10 menit |
| Pelacakan langsung | 10 menit dihitung sejak HP menerima perintah. Perintah menunggu paling lama 24 jam |
| Peta | Satu HP di bagian Lokasi, semua HP di popup. Lokasi ustadz tidak dikirim ke server |
| Pesan | Bel, teks dibacakan, atau rekaman ustadz. Dibuang kalau tidak diambil dalam 1 jam |
| Wajib dibalas | Layar balasan menutupi aplikasi lain. Kalau HP menahan layarnya, aplikasi lain dikembalikan ke layar utama dan santri membalas lewat aplikasi ini. Tanpa internet, balasan disimpan dan HP tetap terbuka |
| Alarm suara | Dibacakan 1-100 kali atau sampai dimatikan, paling lama 30 menit |
| Nonaktif sementara | Data pantauan berhenti dikirim; HP hanya melapor "masih nonaktif". Ustadz diberi peringatan |
| Peringatan | HP tidak ada kabar, perlindungan mati, sandi salah 2 kali, dinonaktifkan, ada balasan, atau ada izin yang mati |
| Perlu dibenahi | Kartu HP menyebut lokasi mati, baterai dibatasi, notifikasi mati, DNS pribadi, atau layar kunci ditahan HP. Santri melihat hal yang sama |
| Blokir Pengaturan | Termasuk aplikasi keamanan bawaan merek HP (Xiaomi, Oppo, Vivo, Samsung, Huawei, Infinix) |
| Pesan dari santri | Santri menulis tanpa PIN; masuk ke web, APK, Gmail, dan WhatsApp. Maksimal 5 per 10 menit, dan disimpan dulu kalau tanpa internet |
| Link di email dan WhatsApp | Membuka HP yang bersangkutan setelah masuk. Tidak berisi token |
| Kelas | Aturan satu HP bisa disalin ke sekelas atau ke semua HP |

## 5. Konsep tampilan

Gaya **neo-brutalism**: garis hitam tebal, bayangan keras, warna cerah. Web dan APK dibuat sama.

- Huruf: Lilita One untuk judul, Poppins untuk isi.
- Saat memuat: kartu bayangan berkilau kalau data belum ada, garis berjalan kalau ganti halaman atau filter, titik memantul di tombol.
- Logo perisai emas mengkilap bercentang; bentuknya sama di web, APK, dan ikon. **Tidak memakai gambar makhluk bernyawa.**
- Semua simbol memakai SVG, bukan karakter biasa.
- Putih hanya untuk tab dan kolom isian. Bagian dan tombol selalu berwarna.
- Isi bagian memakai warna judulnya, tetapi lebih muda.
- Semua isi berada di dalam kotak berjudul. Daftar dan pencariannya satu kotak yang selalu terbuka; pengaturan memakai bagian yang dibuka-tutup.
- Di dalam bagian, filter dan tombol punya kotak sendiri-sendiri, jadi barisnya terpisah. Keduanya berlatar gelap.
- Di atas nomor halaman ada keterangan rata kiri kapan isinya dihapus otomatis.
- Awalnya semua bagian tertutup, dan hanya satu yang bisa terbuka.
- Tombol kembali di kiri atas. Dua tombol sejenis dipasang berdampingan.
- Konfirmasi memakai popup sendiri. Menghapus HP, semua riwayat, dan semua peringatan, dan berhenti jadi HP Santri harus mengetik dulu.
- Daftar bernomor, 10 per halaman, dan halamannya memakai angka.
- Izin yang sudah diberikan berwarna hijau.
- Popup peta memakai 95% layar tanpa digulung. Tombol tutup hanya di judul, dan tombol lain bertingkat dari pojok kiri bawah.
- Link ke luar (misalnya Google Maps) berwarna biru tua dengan simbol rantai, tanpa garis bawah.
- Scrollbar kecil dan hanya terlihat saat digulung.
- Tampilan APK mengikuti web.
- Pemberitahuan di web muncul di kanan atas.

| Warna | Kode | | Warna | Kode |
|---|---|---|---|---|
| Kuning | `#FFD93D` | | Oranye | `#FFA552` |
| Biru | `#7CC6FE` | | Merah | `#FF6B6B` |
| Hijau | `#7EE081` | | Ungu | `#C9A7FF` |
| Pink | `#FF8FB1` | | Krem | `#FFEFB0` |

Hijau umumnya untuk simpan atau aman; merah dan pink untuk hapus atau bahaya.

## 6. Keputusan teknis

| Keputusan | Alasan |
|---|---|
| Tanpa Device Owner | HP tidak perlu di-reset saat dipasang. Akibatnya, aplikasi masih bisa dihapus santri |
| Server satu file (`server.js`) | Mudah diunggah ke hosting |
| Database SQLite (`data.db`) | Tidak perlu server database terpisah |
| Kotlin dan Jetpack Compose, minimal Android 8 | Menjangkau HP lama |
| Leaflet (web), osmdroid (APK), OpenStreetMap | Gratis, tanpa kunci API |
| Baileys untuk WhatsApp | Gratis, tetapi tidak resmi: nomor pengirim bisa diblokir |
| Password, PIN, dan sandi blokir disimpan sebagai hash | Kalau data bocor, isinya tidak langsung terbaca |

## 7. Penyimpanan data

| Data | Lama disimpan |
|---|---|
| Riwayat, lokasi, peringatan, balasan | 30 hari (bisa 7 atau 14 di Pengaturan web) |
| Jumlah riwayat | Bawaan maksimal 2000 catatan per HP |
| Screenshot, video, foto | 24 jam |
| Pesan yang belum diambil HP | 1 jam |

Jangan dibagikan: `data.db`, `kode.txt`, dan folder `media` serta `wa-auth`.

## 8. Batas yang perlu diterima

- "Paksa berhenti" dan hapus aplikasi tidak bisa dicegah. Ustadz hanya mendapat peringatan "tidak ada kabar".
- HP yang mati, tanpa internet, atau sudah di-reset tidak bisa dilacak.
- Android bisa menunda laporan saat layar mati, terutama kalau baterai dibatasi.
- Aplikasi terblokir di layar mengambang atau layar terbagi belum tentu tertutup, dan Mode Aman Android mematikan aplikasi ini.
- VPN lain atau DNS aman di browser bisa melewati blokir situs.

## 9. Status

- Server dan panel web: tes otomatis lulus.
- APK 0.10: berhasil dibuat, tes logika dan lint lulus, **belum dicoba di HP sungguhan**.
- WhatsApp belum dicoba dengan nomor asli, dan Gmail baru dicoba dengan server tiruan.

Yang perlu dicoba pertama di HP: alarm suara, wajib balas, pelacakan langsung, dan tampilan baru.

Ide yang belum dikerjakan: ikon aplikasi yang menyesuaikan bentuk ikon di tiap HP.
