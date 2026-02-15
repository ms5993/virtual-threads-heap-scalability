# Virtual Threads Heap Scalability Benchmarks

This repository contains the benchmark implementations used in the paper:

**"Memory Constraints and Scalability of Concurrent Java Applications with Virtual Threads"**

The benchmarks evaluate how fixed JVM heap configurations influence throughput, latency, garbage collection behavior, and CPU utilization under high-concurrency Virtual Thread workloads.

---

## Benchmarks

### 1. Allocation–Blocking Benchmark
Simulates allocation-heavy, I/O-style workloads:
- Allocates 64 KB per task
- Performs a blocking sleep (10 ms)
- Designed to stress allocation rate, GC pressure, and scheduler behavior

### 2. Structured Data Retention Benchmark
Simulates compute- and memory-intensive workloads:
- Inflates structured object graphs
- Retains a subset of objects to increase heap pressure
- Designed to stress CPU utilization and old-generation occupancy

---

## Experimental Matrix

Each benchmark was executed across:

- Heap sizes: `1g`, `2g`, `4g`
- Concurrency levels: `2000`, `8000`, `16000`, `32000`, `64000`
- Repetitions: 5 per configuration
- Duration: 10 seconds per run (after warm-up)

---

## Requirements

- OpenJDK 25
- macOS or Linux
- G1 Garbage Collector (default in OpenJDK 25)

Note: The provided scripts use `/usr/bin/time -l` (macOS) to capture memory statistics.

---

## Compilation

```bash
javac -d out src/VtAllocSleepBenchmark.java
javac -d out src/VtJsonInflateRetainBenchmark.java
```

---

## Running the Benchmarks

From the repository root:

```bash
bash scripts/run_alloc_sleep_matrix.sh
bash scripts/run_json_matrix.sh