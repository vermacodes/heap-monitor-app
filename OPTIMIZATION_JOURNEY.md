# Heap Monitor App - Optimization Journey

## Overview
This document chronicles the development and optimization journey of a Java-based heap monitoring application designed to simulate memory pressure and CPU load in Kubernetes environments.

## Initial Setup

### 1. Security: CVE Vulnerability Fix
**Problem**: The project had a high-severity CVE vulnerability in logback-classic.

**Solution**: 
- Identified CVE-2023-6378 in `logback-classic:1.2.3`
- Upgraded to `logback-classic:1.2.13`
- Used `#validate_cves_for_java` tool to verify dependencies

```xml
<!-- Before -->
<dependency>
    <groupId>ch.qos.logback</groupId>
    <artifactId>logback-classic</artifactId>
    <version>1.2.3</version>
</dependency>

<!-- After -->
<dependency>
    <groupId>ch.qos.logback</groupId>
    <artifactId>logback-classic</artifactId>
    <version>1.2.13</version>
</dependency>
```

### 2. Basic Heap Monitoring
**Initial Implementation**:
- Memory allocation loop (1MB every 100ms)
- Basic heap metrics logging
- Separate monitoring thread

**Key Learning**: The initial implementation kept all allocations in memory, preventing GC from freeing anything, leading to rapid OutOfMemoryError.

## Evolution of Logging

### Phase 1: Multiple Lines
Original output printed each metric on separate lines, making it hard to track trends.

### Phase 2: Single Line with Timestamp
Consolidated all metrics into one line with timestamp for easier monitoring:
```
2026-01-21 03:32:12 - Max Heap: 371.25 MB, Total: 371.25 MB, Used: 251.59 MB, Free: 119.66 MB
```

### Phase 3: Human-Readable Format
Converted bytes to MB with 2 decimal places for better readability.

## Adding System Monitoring

### System Memory Metrics
Added `OperatingSystemMXBean` to track:
- Total physical memory
- Free physical memory
- Used physical memory

### Initial CPU Monitoring (Incorrect)
First attempt used `getSystemCpuLoad()` which measured **host/node CPU**, not container CPU.

**Problem**: 
- Showed 35% CPU in logs
- But container was actually using 100% and being throttled
- Misleading metrics for containerized environments

## CPU Burn Feature

### Requirement
Ability to simulate CPU load at specific percentages via environment variable.

### Implementation v1: Aggressive Busy-Wait
```java
// 100ms cycles with heavy computation
while (System.currentTimeMillis() - startTime < burnTime) {
    double x = 0;
    for (int i = 0; i < 1000000; i++) {
        x += Math.sqrt(i);
    }
}
```

**Problem**: Too aggressive, couldn't achieve precise CPU targets.

### Implementation v2: Refined Algorithm
```java
// 1-second cycles with lighter computation
long burnTime = burnPercent * 10;  // 85% = 850ms burn
long sleepTime = (100 - burnPercent) * 10;  // 150ms sleep

while (System.currentTimeMillis() - startTime < burnTime) {
    double x = 0;
    for (int i = 0; i < 10000; i++) {  // Reduced iterations
        x += i * 0.5;  // Simpler computation
    }
}
Thread.sleep(sleepTime);
```

**Key Improvements**:
- Longer time window (1s vs 100ms) for better accuracy
- Lighter computation to reduce overhead
- Better balance between burn and sleep

## The Throttling Discovery

### The Problem
Even with CPU_TARGET_PERCENT set to 50-85%, container was hitting 100% CPU and being throttled.

**Evidence from cgroups**:
```bash
nr_periods: 205
nr_throttled: 85    # 41% of periods throttled!
throttled_usec: 4167525  # 4.2 seconds throttled
```

### Root Cause Analysis
1. **CPU Limit Mismatch**: Container had 500m (0.5 core) limit but was trying to use 85% of a full core
2. **Hidden Overhead**: Memory allocation + GC added 5-10% CPU overhead
3. **Calculation Error**: CPU burn threads weren't accounting for the container's actual limit

### Solution: Align Limits with Expectations
```yaml
resources:
  limits:
    cpu: "1000m"  # Increased from 500m to 1 full core
  requests:
    cpu: "250m"
```

Combined with:
```yaml
env:
- name: CPU_TARGET_PERCENT
  value: "85"  # Now can actually reach this target
- name: MEMORY_ALLOC_INTERVAL_MS
  value: "500"  # Slowed allocation to reduce GC overhead
```

## Fixing Container CPU Monitoring

### The Problem
Logs showed ~99% CPU, but `kubectl top` showed only 66% (996m / 1500m).

**Root Cause**: CPU calculation was per-core, not accounting for container quota.

### Solution: Quota-Aware CPU Calculation

#### Step 1: Read CPU Quota from cgroups
```java
private static double readCpuQuota() {
    // cgroup v2: /sys/fs/cgroup/cpu.max
    // Format: "150000 100000" = 150000/100000 = 1.5 cores
    
    // cgroup v1: 
    // /sys/fs/cgroup/cpu/cpu.cfs_quota_us = 150000
    // /sys/fs/cgroup/cpu/cpu.cfs_period_us = 100000
    // quota/period = 1.5 cores
}
```

#### Step 2: Calculate Percentage Relative to Quota
```java
// Calculate cores used
double coresUsed = cpuDelta / (timeDelta * 1000.0);

// Calculate as percentage of quota
if (cpuQuotaCores > 0) {
    return (coresUsed / cpuQuotaCores) * 100.0;
}
```

### Result
- Container with 1500m limit using 996m now correctly shows **66.4%**
- Matches `kubectl top pods` output
- Accurate monitoring for throttling detection

## GC Optimization

### Heap Size Configuration
```yaml
env:
- name: JAVA_OPTS
  value: "-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -verbose:gc"
```

**Why 75% max, not 100%?**
- JVM needs memory for:
  - Metaspace
  - Thread stacks
  - Direct buffers
  - Native memory
- 20-25% overhead prevents container OOMKill

**Why 50% initial?**
- Reduces early GC cycles
- Faster startup and stabilization
- Still allows heap to grow as needed

### Memory Allocation Rate
Configurable via `MEMORY_ALLOC_INTERVAL_MS`:
- 100ms = Aggressive (10 MB/s) - More GC overhead
- 500ms = Moderate (2 MB/s) - Balanced
- 1000ms = Conservative (1 MB/s) - Minimal GC overhead

## Operational Improvements

### StatefulSet vs Deployment
**Changed to StatefulSet** for predictable pod naming:
```yaml
kind: StatefulSet
metadata:
  name: heap-monitor-app
```

**Benefits**:
- Consistent pod name: `heap-monitor-app-0`
- Easier command execution
- No need to lookup pod name after each rollout

**Usage**:
```bash
kubectl logs heap-monitor-app-0
kubectl exec -it heap-monitor-app-0 -- cat /sys/fs/cgroup/cpu.stat
kubectl top pod heap-monitor-app-0
```

## Key Learnings

### 1. Container Resource Limits Matter
- **Always align CPU targets with actual limits**
- Don't set targets higher than available quota
- Leave headroom for overhead (GC, allocation, logging)

### 2. Monitoring Must Be Context-Aware
- System CPU ≠ Container CPU
- Use cgroups for accurate container metrics
- Calculate percentages relative to quota, not absolute cores

### 3. Throttling Is About Patterns, Not Absolutes
**Acceptable throttling**:
- nr_throttled < 10% of nr_periods
- throttled_usec < 2% of usage_usec
- Brief spikes near limit

**Problematic throttling**:
- nr_throttled > 50% of nr_periods  
- Sustained throttling
- Large throttled_usec values

### 4. GC Optimization Techniques
- Set initial heap size to reduce early GC
- Leave 20-25% overhead for non-heap memory
- Control allocation rate to manage GC frequency
- Use `-verbose:gc` to understand GC patterns

### 5. Docker Base Image Selection
- Official openjdk images are deprecated
- Use `amazoncorretto:8` or `eclipse-temurin:8-jre`
- Consider image size and security updates

## Final Configuration

### Kubernetes Resources
```yaml
resources:
  limits:
    memory: "512Mi"
    cpu: "1500m"      # 1.5 cores available
  requests:
    memory: "256Mi"
    cpu: "250m"
```

### Environment Variables
```yaml
env:
- name: JAVA_OPTS
  value: "-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -verbose:gc"
- name: CPU_TARGET_PERCENT
  value: "75"         # Target 75% of 1.5 cores = ~1125m
- name: MEMORY_ALLOC_INTERVAL_MS
  value: "500"        # 2 MB/s allocation rate
```

### Achieved Metrics
```
kubectl top pods:
NAME                 CPU(cores)   MEMORY(bytes)
heap-monitor-app-0   995m         147Mi

Throttling:
nr_periods: 634
nr_throttled: 1       # Only 0.16% throttled!
throttled_usec: 20041 # Minimal throttling time

Logs:
Container CPU: 66.43% # Accurate (995m / 1500m)
JVM Heap: 371.25/371.25 MB
```

## Monitoring Commands

### Check CPU Throttling
```bash
kubectl exec -it heap-monitor-app-0 -- cat /sys/fs/cgroup/cpu.stat
```

Look for:
- `nr_throttled` - Number of times throttled
- `throttled_usec` - Total time spent throttled
- Calculate: `nr_throttled / nr_periods` for throttle percentage

### Check Resource Usage
```bash
# Real-time metrics
kubectl top pod heap-monitor-app-0

# Application logs
kubectl logs -f heap-monitor-app-0

# Describe pod resources
kubectl describe pod heap-monitor-app-0 | grep -A 5 "Limits:"
```

### Verify Java Options
```bash
# Check command line (process 1 is usually java)
kubectl exec -it heap-monitor-app-0 -- cat /proc/1/cmdline | tr '\0' ' '

# Check environment
kubectl exec -it heap-monitor-app-0 -- sh -c 'echo $JAVA_OPTS'
```

## Conclusion

This journey demonstrated the importance of:
1. **Accurate monitoring** - Using the right metrics for containerized environments
2. **Resource alignment** - Matching expectations with actual limits
3. **Understanding overhead** - GC, allocation, and system processes all consume resources
4. **Iterative optimization** - Start simple, measure, adjust, repeat

The final application provides:
- ✅ Accurate container-aware CPU monitoring
- ✅ Configurable CPU and memory pressure
- ✅ Minimal throttling (~0.16%)
- ✅ Predictable resource usage
- ✅ Easy operational commands via StatefulSet
- ✅ Security-patched dependencies

## References

- [Kubernetes Resource Management](https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/)
- [Understanding Linux cgroups](https://www.kernel.org/doc/Documentation/cgroup-v2.txt)
- [JVM Heap Tuning](https://docs.oracle.com/javase/8/docs/technotes/guides/vm/gctuning/)
- [Docker Best Practices](https://docs.docker.com/develop/dev-best-practices/)
