package io.nekohasekai.sagernet.aidl;

interface ILatencyProbe {
  // Nonnegative RTT milliseconds, or a negative ControlProbeFailure code.
  int measure();
  oneway void cancel();
}
