import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

public class VtAllocSleepBenchmark {

  static final class LongList {
    private long[] a;
    private int n = 0;

    LongList(int initialCapacity) {
      this.a = new long[Math.max(1024, initialCapacity)];
    }

    synchronized void add(long v) {
      if (n == a.length) a = Arrays.copyOf(a, a.length * 2);
      a[n++] = v;
    }

    synchronized long[] toArray() {
      return Arrays.copyOf(a, n);
    }

    synchronized int size() { return n; }
  }

  static long percentileMs(long[] ns, double p) {
    if (ns.length == 0) return 0;
    Arrays.sort(ns);
    int idx = (int) Math.ceil(p * ns.length) - 1;
    if (idx < 0) idx = 0;
    if (idx >= ns.length) idx = ns.length - 1;
    return TimeUnit.NANOSECONDS.toMillis(ns[idx]);
  }

  public static void main(String[] args) throws Exception {
    final int concurrency     = Integer.parseInt(System.getProperty("concurrency", "8000"));
    final int allocKB         = Integer.parseInt(System.getProperty("allocKB", "64"));
    final int taskDurationMs  = Integer.parseInt(System.getProperty("taskDurationMs", "10"));
    final int durationSec     = Integer.parseInt(System.getProperty("durationSec", "10"));
    final int warmupSec       = Integer.parseInt(System.getProperty("warmupSec", "2"));
    final String mode         = System.getProperty("mode", "vt"); 
    final String benchmark    = System.getProperty("benchmark", "alloc_sleep");
    final boolean touch       = Boolean.parseBoolean(System.getProperty("touch", "true"));

    final int sampleEvery     = Integer.parseInt(System.getProperty("sampleEvery", "100"));

    final Semaphore inflight  = new Semaphore(concurrency);
    final AtomicLong completed = new AtomicLong(0);

    final int initialSamples = Math.max(10_000, (durationSec * Math.max(1, concurrency)) / Math.max(1, sampleEvery));
    final LongList latNs = new LongList(initialSamples);

    final ExecutorService exec =
        "platform".equalsIgnoreCase(mode)
            ? Executors.newFixedThreadPool(Math.min(concurrency, Runtime.getRuntime().availableProcessors() * 4))
            : Executors.newVirtualThreadPerTaskExecutor();

    long warmupEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(warmupSec);
    while (System.nanoTime() < warmupEnd) {
      inflight.acquire();
      exec.execute(() -> {
        try {
          byte[] b = new byte[allocKB * 1024];
          if (touch && b.length > 0) b[0] = 1;
          if (taskDurationMs > 0) Thread.sleep(taskDurationMs);
        } catch (Exception ignored) {
        } finally {
          inflight.release();
        }
      });
    }

    inflight.acquire(concurrency);
    inflight.release(concurrency);

    long start = System.nanoTime();
    long end   = start + TimeUnit.SECONDS.toNanos(durationSec);

    while (System.nanoTime() < end) {
      inflight.acquire();
      final long t0 = System.nanoTime();

      exec.execute(() -> {
        try {
          byte[] b = new byte[allocKB * 1024];
          if (touch && b.length > 0) b[0] = 1;
          if (taskDurationMs > 0) Thread.sleep(taskDurationMs);
        } catch (Exception ignored) {
        } finally {
          long t1 = System.nanoTime();
          long n = completed.incrementAndGet();

          if (sampleEvery > 0 && (n % sampleEvery) == 0) {
            latNs.add(t1 - t0);
          }

          inflight.release();
        }
      });
    }

    inflight.acquire(concurrency);
    inflight.release(concurrency);

    long wallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    long done   = completed.get();

    long[] samples = latNs.toArray();
    long p50 = percentileMs(samples, 0.50);
    long p95 = percentileMs(samples, 0.95);

    double throughput = wallMs > 0 ? (done * 1000.0 / wallMs) : 0.0;

    System.out.println("benchmark,mode,concurrency,allocKB,taskDurationMs,durationSec,completed,wallMs,throughputPerSec,p50Ms,p95Ms,latSamples,status");
    System.out.printf(
        "%s,%s,%d,%d,%d,%d,%d,%d,%.2f,%d,%d,%d,%s%n",
        benchmark, mode, concurrency, allocKB, taskDurationMs, durationSec, done, wallMs,
        throughput, p50, p95, samples.length, "OK"
    );

    exec.shutdown();
    exec.awaitTermination(30, TimeUnit.SECONDS);
  }
}
