package io.nekohasekai.sagernet.aidl;

import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback;
import io.nekohasekai.sagernet.aidl.ILatencyProbe;

interface ISagerNetService {
  int getState();
  String getProfileName();

  void registerCallback(in ISagerNetServiceCallback cb, int id);
  oneway void unregisterCallback(in ISagerNetServiceCallback cb);

  // Zero while a selection/rebuild is pending; positive serials are scoped to this binder.
  long getControlProbeSession();
  // Changes on a full stop/start rebuild; stable across selector hot switching.
  long getServiceGeneration();
  ILatencyProbe createLatencyProbe(long session);

  // Mode of this bound service, not the current settings value.
  String getServiceMode();
  // Successful Android TUN handoff + native startup for this connection, not an HTTP probe.
  boolean isVpnEstablished();
  // True while a full teardown has published Stopped but has not decided whether to restart.
  boolean isRestartPending();

  // Fixed HTTPS IPX self report over the active proxy outbound.
  byte[] queryExitReport(long profileId);
}
