package com.example.heapmonitor;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.management.ManagementFactory;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import com.sun.management.OperatingSystemMXBean;

public class HeapMonitorApp {
  private static final int ALLOCATION_SIZE = 1024 * 1024; // 1 MB
  private static final List<byte[]> allocations = new ArrayList<>();
  private static long lastCpuUsage = 0;
  private static long lastCheckTime = 0;

  public static void main(String[] args) {
    Runtime runtime = Runtime.getRuntime();
    OperatingSystemMXBean osBean = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);

    // Read CPU target from environment variable (default 0 = disabled)
    String cpuTargetEnv = System.getenv("CPU_TARGET_PERCENT");
    int cpuTargetPercent = (cpuTargetEnv != null) ? Integer.parseInt(cpuTargetEnv) : 0;

    // Read memory allocation interval (default 100ms)
    String memAllocIntervalEnv = System.getenv("MEMORY_ALLOC_INTERVAL_MS");
    int memAllocIntervalMs = (memAllocIntervalEnv != null) ? Integer.parseInt(memAllocIntervalEnv) : 100;

    if (cpuTargetPercent > 0) {
      System.out.println("CPU burn enabled: targeting " + cpuTargetPercent + "% CPU usage");
      startCpuBurnThreads(cpuTargetPercent);
    }

    System.out.println("Memory allocation interval: " + memAllocIntervalMs + "ms");

    // Start a thread to log heap metrics every second
    new Thread(() -> {
      while (true) {
        logHeapMetrics(runtime, osBean);
        try {
          Thread.sleep(1000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }).start();

    // Simulate heap utilization - continuously fill until OOM or GC kicks in
    while (true) {
      allocations.add(new byte[ALLOCATION_SIZE]);

      try {
        Thread.sleep(memAllocIntervalMs);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }
  }

  private static void startCpuBurnThreads(int targetPercent) {
    int availableProcessors = Runtime.getRuntime().availableProcessors();

    // Calculate how many threads to burn at 100% based on target percentage
    // For 90% on 2 cores = 1.8 cores worth of work
    double targetLoad = (targetPercent / 100.0) * availableProcessors;
    int fullBurnThreads = (int) targetLoad;
    double partialBurnPercent = (targetLoad - fullBurnThreads) * 100;

    System.out.println("Starting " + fullBurnThreads + " full burn threads + 1 partial (" +
        String.format("%.1f", partialBurnPercent) + "%) on " + availableProcessors + " cores");

    // Start full burn threads
    for (int i = 0; i < fullBurnThreads; i++) {
      startCpuBurnThread(100);
    }

    // Start one partial burn thread if needed
    if (partialBurnPercent > 0) {
      startCpuBurnThread((int) partialBurnPercent);
    }
  }

  private static void startCpuBurnThread(int burnPercent) {
    new Thread(() -> {
      long burnTime = burnPercent * 10; // Scale to 1 second window
      long sleepTime = (100 - burnPercent) * 10;

      while (true) {
        long startTime = System.currentTimeMillis();

        // Burn CPU with lighter computation
        while (System.currentTimeMillis() - startTime < burnTime) {
          // Lighter busy loop
          double x = 0;
          for (int i = 0; i < 10000; i++) { // Reduced from 1000000
            x += i * 0.5;
          }
        }

        // Sleep to achieve target percentage
        if (sleepTime > 0) {
          try {
            Thread.sleep(sleepTime);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            break;
          }
        }
      }
    }).start();
  }

  private static void logHeapMetrics(Runtime runtime, OperatingSystemMXBean osBean) {
    long maxHeapSize = runtime.maxMemory();
    long totalHeapSize = runtime.totalMemory();
    long freeHeapSize = runtime.freeMemory();
    long usedHeapSize = totalHeapSize - freeHeapSize;

    double maxHeapMB = maxHeapSize / (1024.0 * 1024.0);
    double totalHeapMB = totalHeapSize / (1024.0 * 1024.0);
    double freeHeapMB = freeHeapSize / (1024.0 * 1024.0);
    double usedHeapMB = usedHeapSize / (1024.0 * 1024.0);

    // System memory metrics
    long totalSystemMemory = osBean.getTotalPhysicalMemorySize();
    long freeSystemMemory = osBean.getFreePhysicalMemorySize();
    long usedSystemMemory = totalSystemMemory - freeSystemMemory;

    double totalSystemMemoryMB = totalSystemMemory / (1024.0 * 1024.0);
    double freeSystemMemoryMB = freeSystemMemory / (1024.0 * 1024.0);
    double usedSystemMemoryMB = usedSystemMemory / (1024.0 * 1024.0);

    // Container CPU utilization from cgroups
    double containerCpuPercent = getContainerCpuPercent();

    String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    System.out.printf(
        "%s - JVM Heap: %.2f/%.2f MB (%.2f used, %.2f free) | System Memory: %.2f/%.2f MB (%.2f used, %.2f free) | CPU: %.2f%%%n",
        timestamp, totalHeapMB, maxHeapMB, usedHeapMB, freeHeapMB,
        usedSystemMemoryMB, totalSystemMemoryMB, usedSystemMemoryMB, freeSystemMemoryMB, containerCpuPercent);
  }

  private static double getContainerCpuPercent() {
    try {
      // Read current CPU usage from cgroup (in microseconds)
      long currentCpuUsage = readCgroupCpuUsage();
      long currentTime = System.currentTimeMillis();

      if (lastCpuUsage == 0) {
        lastCpuUsage = currentCpuUsage;
        lastCheckTime = currentTime;
        return 0.0;
      }

      // Calculate CPU usage over the time period
      long cpuDelta = currentCpuUsage - lastCpuUsage; // microseconds
      long timeDelta = currentTime - lastCheckTime; // milliseconds

      // Update for next call
      lastCpuUsage = currentCpuUsage;
      lastCheckTime = currentTime;

      if (timeDelta == 0)
        return 0.0;

      // Read CPU quota to calculate percentage relative to container limit
      double cpuQuotaCores = readCpuQuota();

      // Calculate CPU usage as percentage of quota
      // cpuDelta (μs) used in timeDelta (ms)
      // Convert to percentage of 1 core first
      double coresUsed = cpuDelta / (timeDelta * 1000.0);

      // Then calculate as percentage of quota
      if (cpuQuotaCores > 0) {
        return (coresUsed / cpuQuotaCores) * 100.0;
      } else {
        // No quota limit, show as percentage of 1 core
        return coresUsed * 100.0;
      }
    } catch (Exception e) {
      return -1.0; // Error reading
    }
  }

  private static double readCpuQuota() {
    try {
      // Try cgroup v2 first - read from cpu.max
      try (BufferedReader br = new BufferedReader(new FileReader("/sys/fs/cgroup/cpu.max"))) {
        String line = br.readLine();
        if (line != null && !line.startsWith("max")) {
          String[] parts = line.split("\\s+");
          long quota = Long.parseLong(parts[0]);
          long period = Long.parseLong(parts[1]);
          return (double) quota / period; // Returns cores (e.g., 1.5 for 1500m)
        }
      } catch (Exception e) {
        // Try cgroup v1
        try (BufferedReader quotaBr = new BufferedReader(new FileReader("/sys/fs/cgroup/cpu/cpu.cfs_quota_us"));
            BufferedReader periodBr = new BufferedReader(new FileReader("/sys/fs/cgroup/cpu/cpu.cfs_period_us"))) {
          long quota = Long.parseLong(quotaBr.readLine().trim());
          long period = Long.parseLong(periodBr.readLine().trim());
          if (quota > 0) {
            return (double) quota / period;
          }
        }
      }
    } catch (Exception e) {
      // Ignore errors
    }
    return -1.0; // No quota or error
  }

  private static long readCgroupCpuUsage() throws Exception {
    // Try cgroup v2 first
    try (BufferedReader br = new BufferedReader(new FileReader("/sys/fs/cgroup/cpu.stat"))) {
      String line;
      while ((line = br.readLine()) != null) {
        if (line.startsWith("usage_usec")) {
          return Long.parseLong(line.split("\\s+")[1]);
        }
      }
    } catch (Exception e) {
      // Try cgroup v1
      try (BufferedReader br = new BufferedReader(new FileReader("/sys/fs/cgroup/cpu/cpuacct.usage"))) {
        // cpuacct.usage is in nanoseconds, convert to microseconds
        return Long.parseLong(br.readLine()) / 1000;
      }
    }
    throw new Exception("Could not read CPU usage from cgroups");
  }
}