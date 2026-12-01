# Soka-Hybrid_Task_Scheduling_Simulator

## Anggota Tim

| No | Nama                   | NRP        |
| -- | ---------------------- | ---------- |
| 1  | Kanafira Vanesha Putri | 5027241010 |
| 2  | Tiara Putri Prasetya   | 5027241013 |
| 3  | Dina Rahmadani         | 5027241065 |
| 4  | Zahra Khaalishah       | 5027241070 |
| 5  | S. Farhan Baig         | 5027241097 |

## Simulator Perbandingan Hybrid

Runner Java di folder `cloudsim-plus-sa-ts-ga-gwo/` menggunakan CloudSim Plus 8.0.0 untuk membandingkan Hybrid SA-TS, Hybrid GA-GWO, dan baseline FCFS menggunakan sampel 1.000 task dari Google Borg ClusterData 2011-2.

### Menjalankan simulasi

Persyaratan: JDK 21 dan Maven 3.8 atau lebih baru.

```bash
./run.sh
```

Satu perintah tersebut menjalankan project Maven di dalam folder `cloudsim-plus-sa-ts-ga-gwo/`, membangun project, mengunduh shard trace resmi jika belum tersimpan, lalu menjalankan simulasi. Koneksi internet diperlukan saat unduhan pertama. Shard terkompresi sekitar 4 MB disimpan di `cloudsim-plus-sa-ts-ga-gwo/data/raw/` dan tidak dimasukkan ke Git. Laporan web mandiri dibuat di `cloudsim-plus-sa-ts-ga-gwo/results/simulasi-hybrid.html`; CSV tersedia di folder yang sama.

Berkas `dataset-1000.csv`, `comparison-1000.csv`, dan `task-mapping-1000.csv` di `cloudsim-plus-sa-ts-ga-gwo/results/` berisi workload serta hasil yang sama dengan laporan.

### Sumber dan konversi dataset

- Sumber: [Google Borg ClusterData 2011-2](https://github.com/google/cluster-data/blob/master/ClusterData2011_2.md), file `task_events/part-00000-of-00500.csv.gz` dari [Google Cloud Storage](https://storage.googleapis.com/clusterdata-2011-2/task_events/part-00000-of-00500.csv.gz). Dataset penuh berukuran sekitar 41 GB terkompresi; simulasi hanya mengunduh satu shard, bukan seluruh trace.
- Sampel 1.000 task diambil deterministik (seed tetap) dari task shard yang mempunyai event selesai, CPU request, dan durasi schedule yang valid. Durasi aktif dijumlahkan dari interval schedule hingga evict/finish.
- Trace menyediakan CPU request dan event runtime, bukan panjang instruksi MI CloudSim. Panjang cloudlet dikonversi dengan rumus `runtime aktif (detik) × CPU request (core) × 1.000 MIPS`; karena itu MI adalah estimasi workload yang berlandaskan trace, bukan nilai MI asli dalam dataset.
- Google menyediakan trace ini di bawah [lisensi CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Berikan atribusi kepada Google ClusterData 2011-2 bila data atau hasilnya digunakan kembali.

### Definisi evaluasi

- Semua metode memakai sampel task trace yang sama (pemilihan deterministik dengan seed tetap), 4 host, dan 8 VM heterogen.
- CloudSim Plus menyediakan engine simulasi dan broker, bukan algoritma task scheduler bernama FCFS siap pakai. Baseline FCFS pada proyek ini didefinisikan secara eksplisit: task ID berurutan diikat bergiliran ke VM dan antrean VM menggunakan `CloudletSchedulerSpaceShared`.
- SA-TS menjalankan Simulated Annealing dengan Tabu List dan aspiration. GA-GWO memakai pemimpin alpha/beta/delta, crossover, mutasi, dan elitism.
- Makespan, throughput, serta CPU time diukur dari hasil CloudSim Plus. Energi merupakan estimasi model linear per PE (200 W aktif, 50 W idle), bukan keluaran energy model bawaan CloudSim Plus.
- Dataset hasil CSV mempertahankan job ID/task index, CPU request, runtime teramati, dan nilai MI hasil konversi agar pemilihan sampel dapat ditelusuri kembali ke trace.
