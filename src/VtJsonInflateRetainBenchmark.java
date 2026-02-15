import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Arrays;

public class VtJsonInflateRetainBenchmark {

  static final class RecordObj {
    final String id;
    final String[] fields;
    final int[] numbers;
    final byte[] blob;

    RecordObj(String id, String[] fields, int[] numbers, byte[] blob) {
      this.id = id;
      this.fields = fields;
      this.numbers = numbers;
      this.blob = blob;
    }
  }

  static final class RetainRing {
    private final RecordObj[] ring;
    private int idx = 0;

    RetainRing(int capacity) {
      this.ring = new RecordObj[Math.max(1, capacity)];
    }

    synchronized void put(RecordObj obj) {
      ring[idx] = obj;
      idx++;
      if (idx == ring.length) idx = 0;
    }

    int capacity() { return ring.length; }
  }

  static final class LongList {
    private long[] a;
    private int n = 0;

    LongList(int cap) { a = new long[Math.max(1024, cap)]; }

    synchronized void add(long v) {
      if (n == a.length) a = Arrays.copyOf(a, a.length * 2);
      a[n++] = v;
    }

    synchronized long[] toArray() { return Arrays.copyOf(a, n); }
  }

  static long percentileMs(long[] ns, double p) {
    if (ns.length == 0) return 0;
    Arrays.sort(ns);
    int idx = (int) Math.ceil(p * ns.length) - 1;
    idx = Math.max(0, Math.min(idx, ns.length - 1));
    return TimeUnit.NANOSECONDS.toMillis(ns[idx]);
  }

  static RecordObj inflate(byte[] decoded, int fanoutFields, int numbersCount, int blobKB) {
    String s = new String(decoded, StandardCharsets.UTF_8);
    String[] parts = s.split("\\|", -1);

    String id = parts.length > 0 ? parts[0] : "id";
    String[] fields = new String[fanoutFields];
    for (int i = 0; i < fanoutFields; i++) {
      fields[i] = (i < parts.length) ? parts[i] : (id + "_" + i);
    }

    int[] nums = new int[numbersCount];
    int acc = 0;
    for (int i = 0; i < numbersCount; i++) {
      acc = acc * 31 + (i < s.length() ? s.charAt(i) : i);
      nums[i] = acc;
    }

    byte[] blob = new byte[blobKB * 1024];
    if (blob.length > 0) blob[0] = (byte) (decoded.length & 0xFF); 

    return new RecordObj(id, fields, nums, blob);
  }

  static byte[][] generateBase64Payloads(int payloadCount, int payloadKB) {
    byte[][] b64 = new byte[payloadCount][];
    String base = "id|name|city|email|role|dept|country|note|";

    StringBuilder sb = new StringBuilder(payloadKB * 1024);
    while (sb.length() < payloadKB * 1024) sb.append(base);
    String payload = sb.substring(0, payloadKB * 1024);

    Base64.Encoder enc = Base64.getEncoder();
    for (int i = 0; i < payloadCount; i++) {
      String s = "id_" + i + "|" + payload;
      b64[i] = enc.encode(s.getBytes(StandardCharsets.UTF_8));
    }
    return b64;
  }

  public static void main(String[] args) throws Exception {
    final int concurrency   = Integer.parseInt(System.getProperty("concurrency", "8000"));
    final int durationSec   = Integer.parseInt(System.getProperty("durationSec", "10"));
    final int warmupSec     = Integer.parseInt(System.getProperty("warmupSec", "3"));
    final int sampleEvery   = Integer.parseInt(System.getProperty("sampleEvery", "200"));
    final String mode       = System.getProperty("mode", "vt"); 

    final int payloadCount  = Integer.parseInt(System.getProperty("payloadCount", "2000"));
    final int payloadKB     = Integer.parseInt(System.getProperty("payloadKB", "8"));  
    final int fanoutFields  = Integer.parseInt(System.getProperty("fanoutFields", "24"));
    final int numbersCount  = Integer.parseInt(System.getProperty("numbersCount", "256"));
    final int blobKB        = Integer.parseInt(System.getProperty("blobKB", "8"));     
    final int retainN       = Integer.parseInt(System.getProperty("retainN", "10000"));

    final byte[][] payloadsB64 = generateBase64Payloads(payloadCount, payloadKB);
    final Base64.Decoder dec = Base64.getDecoder();
    final RetainRing retain = new RetainRing(retainN);

    final Semaphore inflight = new Semaphore(concurrency);
    final AtomicLong completed = new AtomicLong(0);
    final LongList lat = new LongList(Math.max(10_000, (durationSec * concurrency) / Math.max(1, sampleEvery)));

    final ExecutorService exec =
        "platform".equalsIgnoreCase(mode)
            ? Executors.newFixedThreadPool(Math.min(concurrency, Runtime.getRuntime().availableProcessors() * 4))
            : Executors.newVirtualThreadPerTaskExecutor();

    long warmupEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(warmupSec);
    int wi = 0;
    while (System.nanoTime() < warmupEnd) {
      inflight.acquire();
      final byte[] b64 = payloadsB64[wi++ % payloadsB64.length];
      exec.execute(() -> {
        try {
          byte[] decoded = dec.decode(b64);
          RecordObj obj = inflate(decoded, fanoutFields, numbersCount, blobKB);
          retain.put(obj);
        } finally {
          inflight.release();
        }
      });
    }

    inflight.acquire(concurrency);
    inflight.release(concurrency);

    long start = System.nanoTime();
    long end   = start + TimeUnit.SECONDS.toNanos(durationSec);
    int i = 0;

    while (System.nanoTime() < end) {
      inflight.acquire();
      final long t0 = System.nanoTime();
      final byte[] b64 = payloadsB64[i++ % payloadsB64.length];

      exec.execute(() -> {
        try {
          byte[] decoded = dec.decode(b64);
          RecordObj obj = inflate(decoded, fanoutFields, numbersCount, blobKB);
          retain.put(obj);
        } finally {
          long t1 = System.nanoTime();
          long n = completed.incrementAndGet();
          if (sampleEvery > 0 && (n % sampleEvery) == 0) lat.add(t1 - t0);
          inflight.release();
        }
      });
    }

    inflight.acquire(concurrency);
    inflight.release(concurrency);

    long wallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    long done   = completed.get();
    double thr  = wallMs > 0 ? (done * 1000.0 / wallMs) : 0.0;

    long[] samples = lat.toArray();
    long p50 = percentileMs(samples, 0.50);
    long p95 = percentileMs(samples, 0.95);

    System.out.println("benchmark,mode,concurrency,durationSec,completed,wallMs,throughputPerSec,p50Ms,p95Ms,latSamples,payloadCount,payloadKB,fanoutFields,numbersCount,blobKB,retainN,status");
    System.out.printf(
        "json_inflate_retain,%s,%d,%d,%d,%d,%.2f,%d,%d,%d,%d,%d,%d,%d,%d,%s%n",
        mode, concurrency, durationSec, done, wallMs, thr, p50, p95, samples.length,
        payloadCount, payloadKB, fanoutFields, numbersCount, blobKB, retainN, "OK"
    );

    exec.shutdown();
    exec.awaitTermination(30, TimeUnit.SECONDS);
  }
}
