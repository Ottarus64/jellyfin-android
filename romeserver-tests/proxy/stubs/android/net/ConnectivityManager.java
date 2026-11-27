package android.net;
public class ConnectivityManager {
    public static class NetworkCallback {
        public void onAvailable(Network n) {}
        public void onLost(Network n) {}
        public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {}
    }
    public void registerDefaultNetworkCallback(NetworkCallback cb) {}
    public void registerNetworkCallback(NetworkRequest r, NetworkCallback cb) {}
}
