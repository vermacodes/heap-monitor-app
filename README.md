# Heap Monitor Application

## Overview
A production-ready Java application for monitoring and simulating resource utilization in Kubernetes environments. Features container-aware CPU monitoring, configurable memory pressure simulation, and comprehensive metrics logging.

## Features
- **Container-Aware CPU Monitoring**: Reads from cgroups to show accurate container CPU usage relative to quota
- **Configurable CPU Burn**: Simulate CPU load at specified percentages via environment variables
- **Memory Pressure Simulation**: Continuous memory allocation with configurable rates
- **Comprehensive Metrics**: JVM heap, system memory, and container CPU in human-readable format
- **Security**: Updated dependencies to fix CVE vulnerabilities
- **Kubernetes-Optimized**: StatefulSet deployment with predictable pod naming

## Project Structure
```
heap-monitor-app
├── src
│   └── main
│       ├── java
│       │   └── com
│       │       └── example
│       │           └── heapmonitor
│       │               └── HeapMonitorApp.java
│       └── resources
│           └── application.properties
├── k8s
│   ├── deployment.yaml    # StatefulSet configuration
│   └── service.yaml
├── Dockerfile
├── pom.xml
├── README.md
└── OPTIMIZATION_JOURNEY.md  # Detailed optimization guide
```

## Prerequisites
- Java Development Kit (JDK) 8 or higher
- Maven 3.6+
- Docker
- Kubernetes cluster (for container deployment)

## Configuration

### Environment Variables

| Variable | Description | Default | Example |
|----------|-------------|---------|---------|
| `CPU_TARGET_PERCENT` | Target CPU utilization percentage (0-100) | 0 (disabled) | 75 |
| `MEMORY_ALLOC_INTERVAL_MS` | Memory allocation interval in milliseconds | 100 | 500 |
| `JAVA_OPTS` | JVM options including heap settings | - | `-XX:MaxRAMPercentage=75.0` |

### JVM Heap Configuration
```yaml
env:
- name: JAVA_OPTS
  value: "-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -verbose:gc"
```

**Recommendations**:
- Set `MaxRAMPercentage` to 75-80% of container memory limit
- Set `InitialRAMPercentage` to 50-60% to reduce early GC cycles
- Leave 20-25% headroom for non-heap memory (metaspace, threads, native memory)

## Building the Application

### Local Build
```bash
# Clone the repository
git clone <repository-url>
cd heap-monitor-app

# Build with Maven
mvn clean package

# Run locally with custom heap settings
java -Xms256m -Xmx512m -jar target/heap-monitor-app-1.0-SNAPSHOT.jar
```

### Docker Build
```bash
# Build Docker image
docker build -t ashishvermapu/heap-monitor-app .

# Push to registry
docker push ashishvermapu/heap-monitor-app

# Run container with environment variables
docker run -it --rm \
  -e CPU_TARGET_PERCENT=75 \
  -e MEMORY_ALLOC_INTERVAL_MS=500 \
  ashishvermapu/heap-monitor-app
```

## Kubernetes Deployment

### Deploy to Kubernetes
```bash
# Deploy StatefulSet
kubectl apply -f k8s/deployment.yaml

# Apply service (optional)
kubectl apply -f k8s/service.yaml

# Verify deployment
kubectl get statefulset heap-monitor-app
kubectl get pods -l app=heap-monitor-app
```

### Update Configuration
```bash
# Edit environment variables
kubectl edit statefulset heap-monitor-app

# Or update the YAML and reapply
kubectl apply -f k8s/deployment.yaml

# Rollout restart to pick up new image
kubectl rollout restart statefulset heap-monitor-app

# Watch rollout status
kubectl rollout status statefulset heap-monitor-app
```

### Delete Deployment
```bash
# Delete StatefulSet
kubectl delete statefulset heap-monitor-app

# Or delete all resources
kubectl delete -f k8s/deployment.yaml
kubectl delete -f k8s/service.yaml
```

## Monitoring & Troubleshooting

### View Logs
```bash
# Follow logs in real-time
kubectl logs -f heap-monitor-app-0

# View last 100 lines
kubectl logs --tail=100 heap-monitor-app-0

# View logs from previous container (after crash)
kubectl logs heap-monitor-app-0 --previous
```

### Check Resource Usage
```bash
# Real-time CPU and memory
kubectl top pod heap-monitor-app-0

# Continuous monitoring (requires watch)
watch -n 1 kubectl top pod heap-monitor-app-0

# Describe pod for resource limits/requests
kubectl describe pod heap-monitor-app-0 | grep -A 10 "Limits:"
```

### Check CPU Throttling
```bash
# View cgroup CPU statistics
kubectl exec -it heap-monitor-app-0 -- cat /sys/fs/cgroup/cpu.stat

# Watch throttling in real-time
watch -n 1 'kubectl exec -it heap-monitor-app-0 -- cat /sys/fs/cgroup/cpu.stat'
```

**Understanding the output**:
```
usage_usec 51638875      # Total CPU time used (microseconds)
nr_periods 702           # Number of enforcement periods
nr_throttled 68          # Number of periods throttled
throttled_usec 503444    # Total time throttled (microseconds)
```

**Throttling Health Check**:
- ✅ Healthy: `nr_throttled / nr_periods < 10%`
- ⚠️ Warning: `10% < throttling < 50%`
- ❌ Problem: `throttling > 50%`

### Check Java Process Details
```bash
# View Java command line arguments
kubectl exec -it heap-monitor-app-0 -- cat /proc/1/cmdline | tr '\0' ' '

# Check environment variables
kubectl exec -it heap-monitor-app-0 -- env | grep -E '(JAVA_OPTS|CPU_TARGET|MEMORY_ALLOC)'

# Interactive shell in container
kubectl exec -it heap-monitor-app-0 -- sh
```

### Debug Container Issues
```bash
# Get pod events
kubectl describe pod heap-monitor-app-0

# Check if pod is being OOMKilled
kubectl get pod heap-monitor-app-0 -o jsonpath='{.status.containerStatuses[0].lastState.terminated.reason}'

# Get pod restart count
kubectl get pod heap-monitor-app-0 -o jsonpath='{.status.containerStatuses[0].restartCount}'
```

## Sample Output

### Application Logs
```
CPU burn enabled: targeting 75% CPU usage
Starting 0 full burn threads + 1 partial (75.0%) on 1 cores
Memory allocation interval: 500ms

2026-01-21 03:32:12 - JVM Heap: 371.25/371.25 MB (251.59 used, 119.66 free) | System Memory: 294.65/512.00 MB (294.65 used, 217.35 free) | Container CPU: 66.73%
2026-01-21 03:32:13 - JVM Heap: 371.25/371.25 MB (254.12 used, 117.13 free) | System Memory: 294.65/512.00 MB (294.65 used, 217.35 free) | Container CPU: 66.29%
[GC (Allocation Failure)  262144K->258048K(380160K), 0.0247344 secs]
2026-01-21 03:32:14 - JVM Heap: 371.25/371.25 MB (256.12 used, 115.13 free) | System Memory: 294.65/512.00 MB (294.65 used, 217.35 free) | Container CPU: 66.43%
```

### kubectl top Output
```
NAME                 CPU(cores)   MEMORY(bytes)
heap-monitor-app-0   995m         147Mi
```

## Performance Tuning

### Reduce GC Overhead
- Increase `MEMORY_ALLOC_INTERVAL_MS` (e.g., 500-1000ms)
- Set appropriate `InitialRAMPercentage` to avoid early GC
- Monitor GC logs with `-verbose:gc`

### Adjust CPU Usage
- Lower `CPU_TARGET_PERCENT` if seeing throttling
- Ensure CPU limit is higher than target (e.g., target 75% of 1500m limit = 1125m actual)
- Leave 10-15% headroom for GC and allocation overhead

### Prevent OOMKill
- Set `MaxRAMPercentage` to 75-80% of container memory limit
- Never set heap size >= container memory limit
- Monitor memory trends in logs

## Troubleshooting Common Issues

### Issue: High CPU Throttling
**Symptoms**: `nr_throttled` increasing rapidly, `throttled_usec` high

**Solutions**:
1. Increase CPU limit in deployment.yaml
2. Decrease `CPU_TARGET_PERCENT`
3. Increase `MEMORY_ALLOC_INTERVAL_MS` to reduce GC overhead

### Issue: Container OOMKilled
**Symptoms**: Pod restarts, reason: OOMKilled

**Solutions**:
1. Increase memory limit
2. Decrease `MaxRAMPercentage` in JAVA_OPTS
3. Increase `MEMORY_ALLOC_INTERVAL_MS`

### Issue: CPU Not Matching Logs
**Symptoms**: kubectl top shows different CPU than logs

**Cause**: The application reads from cgroups and calculates relative to quota

**Verify**: Check `/sys/fs/cgroup/cpu.max` for quota settings

## Security

### CVE Fixes
This application has been updated to fix known vulnerabilities:
- ✅ CVE-2023-6378: Updated `logback-classic` from 1.2.3 to 1.2.13

### Verify Dependencies
```bash
# Check for CVE vulnerabilities (requires plugin)
mvn dependency:tree
mvn versions:display-dependency-updates
```

## Additional Documentation

- [OPTIMIZATION_JOURNEY.md](OPTIMIZATION_JOURNEY.md) - Detailed guide on optimization techniques and lessons learned
- [Kubernetes Resource Management](https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/)
- [JVM Garbage Collection Tuning](https://docs.oracle.com/javase/8/docs/technotes/guides/vm/gctuning/)

## Contributing

Contributions are welcome! Please ensure:
1. Dependencies are checked for CVEs
2. Docker images are tested
3. Kubernetes manifests are validated
4. Documentation is updated

## License
This project is licensed under the MIT License.