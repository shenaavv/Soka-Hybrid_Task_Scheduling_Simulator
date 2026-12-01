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

Runner Java di folder `cloudsim-plus-sa-ts-ga-gwo/` menggunakan CloudSim Plus 8.0.0 untuk membandingkan Hybrid SA-TS, Hybrid GA-GWO, dan baseline FCFS dengan workload sintetis deterministik sebanyak 1.000 task.

### Menjalankan simulasi

Persyaratan: JDK 21 dan Maven 3.8 atau lebih baru.

```bash
./run.sh
```

Satu perintah tersebut menjalankan project Maven di dalam folder `cloudsim-plus-sa-ts-ga-gwo/`, membangun project, lalu menjalankan simulasi. Laporan web mandiri dibuat di `cloudsim-plus-sa-ts-ga-gwo/results/simulasi-hybrid.html` dan bisa dibuka langsung di browser; CSV tersedia di folder yang sama untuk diunduh.

Berkas `dataset-1000.csv`, `comparison-1000.csv`, dan `task-mapping-1000.csv` di `cloudsim-plus-sa-ts-ga-gwo/results/` berisi workload serta hasil yang sama dengan laporan.

### Definisi evaluasi

- Semua metode memakai seed workload, 4 host, 8 VM heterogen, dan daftar task yang sama.
- CloudSim Plus menyediakan engine simulasi dan broker, bukan algoritma task scheduler bernama FCFS siap pakai. Baseline FCFS pada proyek ini didefinisikan secara eksplisit: task ID berurutan diikat bergiliran ke VM dan antrean VM menggunakan `CloudletSchedulerSpaceShared`.
- SA-TS menjalankan Simulated Annealing dengan Tabu List dan aspiration. GA-GWO memakai pemimpin alpha/beta/delta, crossover, mutasi, dan elitism.
- Makespan, throughput, serta CPU time diukur dari hasil CloudSim Plus. Energi merupakan estimasi model linear per PE (200 W aktif, 50 W idle), bukan keluaran energy model bawaan CloudSim Plus.
- Dataset yang dibuat runner adalah workload sintetis dan tidak diklaim sebagai dataset Google Cluster Trace.
