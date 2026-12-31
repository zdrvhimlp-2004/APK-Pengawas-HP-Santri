# Pengawasan Santri

Aplikasi pengawasan HP santri. Santri dan wali **tahu dan sudah setuju**.

Status: server sudah dites, APK berhasil di-build (tes logika dan lint lulus). **Belum dicoba di HP.**

Konsep tampilan dan keputusan rancangan ada di [PERANCANGAN.md](PERANCANGAN.md).

## 1. Menjalankan server (CMD)

Butuh Node.js 22.15 (sudah terpasang). Tidak perlu `npm install`.

    cd pengawasan-santri\server
    node server.js

Lalu buka `http://localhost:8080` **di komputer server**. Saat pertama kali, buat ID dan password admin
(password minimal 8 karakter). Akun yang sama dipakai di aplikasi.

**Di hosting:** akun dibuat dari jauh, jadi diminta kode. Buka file `kode.txt` di folder server
(lewat file manager hosting). File itu dibuat otomatis dan terhapus setelah akun jadi.

Lupa password: hentikan server, jalankan `node server.js --reset-akun`, lalu buat akun baru.
Data HP tidak hilang.

Peringatan "SQLite is an experimental feature" itu normal. Data disimpan di `server\data.db`.

| Variabel | Isi |
|---|---|
| `PORT` | default 8080 |
| `DB_PATH` | default `data.db` di folder server |
| `TLS_CERT`, `TLS_KEY` | file sertifikat dan kunci, supaya server memakai HTTPS |

**Pemakaian sungguhan wajib HTTPS** dengan sertifikat resmi (sertifikat buatan sendiri ditolak Android).
Paling mudah: server dengan domain + Caddy, atau Cloudflare Tunnel.
Alamat `http://` hanya bisa dipakai oleh APK uji coba (debug).

Uji di WiFi yang sama: cari IP komputer dengan `ipconfig`, lalu di HP isi `http://192.168.x.x:8080`.
Kalau tidak tersambung, izinkan Node.js di Windows Firewall (jaringan Private).

### Panel admin web

Buka alamat server di browser, di komputer server: `http://localhost:8080`
(dari HP/laptop lain di WiFi yang sama: `http://192.168.x.x:8080`). Masuk dengan ID dan password admin.

Bisa: lihat daftar HP dan statusnya, atur blokir aplikasi/situs/jadwal, lihat riwayat, hapus HP.
HP baru tetap didaftarkan dari menu ustadz di HP santri.

Di jaringan selain milik sendiri, pakai **HTTPS**: tanpa itu password bisa disadap.

### Notifikasi ke ustadz

Server membuat peringatan kalau: HP tidak memberi kabar lebih dari batas waktu (default 60 menit),
Aksesibilitas dimatikan, atau VPN mati. Aplikasi yang **dihapus** tidak bisa melapor, jadi terdeteksi
lewat "tidak ada kabar". HP mati atau tanpa internet juga memicu peringatan yang sama.

- **Di HP ustadz:** masuk, lalu nyalakan "Notifikasi di HP ini". Dicek tiap 15 menit.
- **Email (opsional):** di web, **Pengaturan > Email**. Perlu Gmail + *Sandi aplikasi*
  (myaccount.google.com/apppasswords, Verifikasi 2 Langkah aktif). Sandi itu disimpan di `data.db`,
  jadi pakai Gmail khusus pondok, jangan Gmail pribadi.
- **Link di pesan:** email dan WhatsApp memuat link ke HP yang bermasalah. Alamatnya terisi otomatis saat admin membuka
  web lewat https, atau diisi di Pengaturan > Link web di pesan. Link tidak berisi token, jadi tetap harus masuk dulu.
- Hosting gratis yang "tidur" saat sepi tidak bisa memeriksa HP, dan sebagian hosting memblokir
  port email 465.

## 2. Build APK (CMD)

Dari folder `pengawasan-santri`:

    set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
    gradlew.bat assembleDebug testDebugUnitTest

Hasil: `app\build\outputs\apk\debug\app-debug.apk`

Lokasi SDK ada di `local.properties`. Versi: Gradle 9.1.0, Android Gradle Plugin 8.13, Kotlin 2.2.20.

## 3. Memasang di HP santri

1. Pasang APK, buka, pilih **HP Santri**, ustadz membuat PIN.
2. Izinkan notifikasi.
3. Menu ustadz > Izin aplikasi > **Aktifkan Aksesibilitas** > aktifkan "Pengawasan Santri".
   Android 13+: kalau sakelarnya abu-abu, buka Info aplikasi > titik tiga > **Izinkan setelan terbatas**.
4. **Izinkan VPN**. Sebaiknya nyalakan juga "VPN selalu aktif" di Pengaturan VPN.
5. **Hemat baterai**: set aplikasi ini ke "Tidak dibatasi". Xiaomi/Oppo/Vivo: izinkan juga "Autostart".
6. Isi alamat server, password, nama HP, lalu **Sambungkan**.

## 4. Cara tes

| Tes | Hasil yang diharapkan |
|---|---|
| Centang satu aplikasi, lalu buka | Langsung kembali ke layar utama |
| Buka Play Store | Ditutup |
| Salah PIN 5 kali | Terkunci 1 menit |
| Buat jadwal mulai 1 menit lagi | Aplikasi yang sedang terbuka ditutup |
| Saat jam terkunci, buka Telepon dan SMS | Tetap bisa |
| Blokir `example.com`, buka di browser | Halaman tidak bisa dibuka |
| HP ustadz: mode Ustadz, masuk | HP santri tampil "Online, terlindungi" |
| Matikan Aksesibilitas di HP santri | Panel menampilkan "PERLINDUNGAN MATI" (bisa sampai 15 menit lebih) |

## Layar dan lokasi

- **Screenshot / video layar (15 detik, tanpa suara):** diminta dari web atau HP ustadz. Santri melihat
  popup dan memilih **Izinkan**, **Izinkan untuk selanjutnya** (hanya screenshot, Android 11+), atau **Tolak**.
  Izin "selanjutnya": screenshot berikutnya tanpa bertanya, tetapi santri diberi tahu setiap kali dan bisa
  mencabutnya di layar utama aplikasi tanpa PIN. Video dan Android 10 ke bawah selalu bertanya.
  File terhapus setelah 24 jam. Aplikasi perbankan dan sejenisnya tampil hitam.
- **Lokasi:** dikirim otomatis, tanpa izin per permintaan, dan disebutkan di notifikasi HP santri.
  Saat memasang: menu ustadz > **Izinkan lokasi**, tekan dua kali, pilih **Izinkan sepanjang waktu**.
- Santri dan wali harus diberi tahu soal kedua fitur ini sebelum dipakai.
- File ada di folder `media` di samping `data.db`; hosting perlu penyimpanan tetap.

## Berjalan di latar belakang

- HP santri menjalankan layanan permanen (notifikasi "HP ini dipantau"), menyala lagi setelah restart,
  dan tidak muncul di daftar aplikasi terbaru. Ikon tetap ada.
- Saat memasang: menu ustadz > **Izinkan jalan di latar belakang**. Xiaomi/Oppo/Vivo/Infinix: aktifkan juga
  **Autostart** di Info aplikasi.
- Tidak bisa dicegah tanpa Device Owner: **Paksa berhenti** dan **uninstall**. Server akan memberi peringatan
  "tidak ada kabar".

## Kelas, salin aturan, dan password

- Halaman detail HP > **Kelas & salin aturan**: salin aturan HP itu ke HP sekelas atau ke semua HP
  (aturan lama mereka tertimpa). HP yang didaftarkan sesudahnya tidak ikut otomatis.
- **Boleh saat jam terkunci**: aplikasi yang tetap bisa dibuka (Al-Qur'an, kamus).
- Ganti password: web > **Pengaturan**. Sesi lain keluar, dan notifikasi HP ustadz harus dinyalakan lagi.

## Debugging dan hal kecil

- Menu ustadz di HP santri > Lainnya > **Perbarui saat layar nyala**: matikan lalu nyalakan layar, aturan baru
  langsung diambil.
- **Perbarui lokasi sekarang** (tab Layar & Lokasi): HP menjawab pada sinkron berikutnya.
- **Hapus HP** harus mengetik nama HP.
- Daftar HP, riwayat, peringatan, dan permintaan layar diambil per halaman dari server.

## Cara blokir, foto, dan riwayat

- Bawaan **Tanpa sandi**: aplikasi terblokir (dan jam terkunci) langsung ditutup.
- **Sandi angka** (4-8 angka, diatur ustadz): bisa dibuka 5 menit atau sampai layar mati.
- Sandi blokir atau PIN Menu Ustadz salah 2 kali: kamera depan memotret, ustadz mendapat peringatan, input dikunci 1 menit.
  Izinkan dulu lewat menu ustadz di HP santri. Beri tahu santri dan wali. Foto terhapus setelah 24 jam.
- Jadwal, situs: bisa dinonaktifkan, diedit, dihapus. Hasil screenshot/video/foto bisa dihapus.
- Riwayat bisa dihapus yang dicentang atau semua. Batas catatan per HP diatur di Pengaturan web (bawaan 2000).

## Nonaktifkan sementara

Menu Ustadz (PIN) di HP santri: pilih 30 menit, 1 jam, 3 jam, atau 12 jam. Blokir, VPN, dan pengiriman data
berhenti, lalu aktif lagi otomatis. Ustadz mendapat peringatan saat dinonaktifkan dan saat aktif kembali
(web/Gmail langsung, notifikasi HP ustadz bisa terlambat sampai sekitar 15 menit). HP santri tetap tersambung,
tidak perlu daftar ulang. Kalau saat itu tidak ada internet, peringatan baru terkirim setelah online
(tidak terkirim kalau sudah diaktifkan lagi sebelum online).

## Pesan ke HP santri

Di menu **Layar & Lokasi** (web atau APK ustadz): bunyikan bel (makin keras), kirim teks yang dibacakan,
atau rekam suara maksimal 30 detik. Volume alarm dinaikkan sementara lalu dikembalikan. Pesan yang tidak
diambil HP dalam 1 jam dibuang. Rekam dari web butuh https. Teks dibacakan memakai mesin suara HP santri.

Jeda kirim data (layar menyala 1-5 menit, layar mati 15-60 menit) diatur di Pengaturan web untuk semua HP.

## WhatsApp (opsional)

1. Di folder `server`: `npm install` (memasang pustaka Baileys). Tanpa ini server tetap jalan, hanya tanpa WhatsApp.
2. Web admin > Pengaturan > WhatsApp: isi nomor penerima (boleh lebih dari satu), lalu Simpan di bagian bawah.
3. Isi nomor pengirim, tekan "Ambil kode tautan", lalu di HP pengirim: WhatsApp > Perangkat tertaut >
   Tautkan perangkat > Tautkan dengan nomor telepon.

Baileys BUKAN layanan resmi WhatsApp: nomor pengirim bisa diblokir. Pakai nomor khusus.
Folder `wa-auth` berisi kunci login WhatsApp, jangan dibagikan. Hosting harus membiarkan server menyala terus.

## Balasan, nonaktif dari web, tampilan

- Pesan bisa dikirim ke semua HP, dan bisa ditandai "boleh dibalas" (santri membalas 24 jam, muncul di web/APK ustadz).
- Nonaktif sementara bisa tanpa batas waktu dan bisa diperintahkan dari web/APK ustadz. Selama nonaktif HP hanya
  melapor "masih nonaktif" (tanpa lokasi, riwayat, atau daftar aplikasi) supaya bisa diaktifkan lagi dari jauh.
- Setiap bagian dibuka dengan mengetuk judulnya.

## Identitas HP

Kartu HP menampilkan nama santri, merek, model, versi Android, dan baterai (ubah nama di tab Lainnya).
HP dikenali dari hash Android ID: kalau aplikasi dipasang ulang dan disambungkan lagi, HP kembali ke kartu lamanya
beserta aturan dan riwayatnya. Setelah reset pabrik, HP dianggap baru.

## Alarm suara

Tab Aturan > Alarm suara. HP santri membacakan pesan pada jam dan hari yang dipilih, sekian kali atau berulang sampai
dimatikan (tombol "Matikan" di notifikasi dan layar alarm; paling lama 30 menit). Tetap jalan tanpa internet.

## Wajib dibalas

Centang "Wajib dibalas" saat mengirim pesan. Layar balasan menutupi aplikasi lain sampai santri membalas; telepon, SMS,
dan panggilan darurat tetap bisa. Butuh Aksesibilitas aktif. Tanpa internet, balasan disimpan dulu dan HP langsung terbuka.
Ustadz bisa membuka kuncinya di "Pesan dari santri".

## Pesan dari santri

Santri menulis pesan di layar utama aplikasi (tanpa PIN). Masuk ke web dan APK ustadz ("Pesan dari santri"), Gmail, dan
WhatsApp, dengan link langsung. Maksimal 5 pesan per 10 menit. Tanpa internet, pesan disimpan dan dikirim nanti.
Notifikasi di HP ustadz dicek tiap 15 menit.

## Peta dan pelacakan

Peta memakai Leaflet (web, dimuat dari unpkg.com) dan osmdroid (APK), gambarnya dari OpenStreetMap. Jadi server
OpenStreetMap tahu daerah mana yang sedang dilihat, tetapi tidak tahu HP siapa.
"Lacak langsung" mengirim lokasi tiap 10 detik selama 10 menit, dihitung sejak HP menerima perintahnya. Perintah menunggu
paling lama 24 jam. Notifikasi di HP santri menyebutkan bahwa lokasinya sedang dikirim.
"Tampilkan lokasi saya" hanya dipakai di perangkat ustadz dan tidak dikirim ke server (di web butuh https).

## Sinkronisasi dan baterai

- Layar menyala: sinkron tiap 1 menit.
- Layar mati: WorkManager tiap 15 menit, dan Android bisa menundanya (Doze, hemat baterai).
- Panel menganggap HP offline kalau tidak ada laporan 20 menit. Offline bisa juga berarti
  HP mati atau tidak ada internet, bukan selalu dilanggar.

## Privasi

- Dikirim ke server: lokasi, nama aplikasi, daftar aplikasi terpasang, nama situs, status perlindungan.
- Hanya dengan izin santri per permintaan: screenshot atau video layar (bisa memuat chat yang sedang tampil).
- Kamera depan hanya memotret kalau sandi blokir salah 2 kali, dengan peringatan di layar santri.
- Tidak pernah: ketikan, suara, link lengkap.
- Riwayat, lokasi, peringatan, dan balasan dihapus otomatis setelah 30 hari. Bisa diganti 7 atau 14 hari di
  Pengaturan web > Hapus data lama otomatis. Riwayat bisa lebih cepat terhapus kalau melewati batas jumlah per HP.

## Batasan (tanpa Device Owner)

- Santri yang paham HP masih bisa mematikan Aksesibilitas/VPN, "Paksa berhenti", masuk Safe Mode,
  menghapus data aplikasi, atau menghapus aplikasi.
- Situs: browser dengan "DNS aman" (DoH) buatan sendiri, VPN lain, atau Private DNS bisa melewati
  pencatatan dan blokir. Blokir aplikasi VPN dan browser yang tidak perlu.
- Nama situs yang tercatat termasuk yang dipanggil aplikasi di belakang layar (iklan, server aplikasi),
  jadi belum tentu santri membukanya sendiri.
- Tanpa server, jam terkunci memakai jam HP, yang bisa diubah santri.
- Di Android 8-9, memblokir pemasang APK bisa ikut menutup jendela izin aplikasi.
  Pakai "Jeda blokir 10 menit" saat memasang aplikasi.
- Jendela mengambang / picture-in-picture bisa lolos dari blokir.
