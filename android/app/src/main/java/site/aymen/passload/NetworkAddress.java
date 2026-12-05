package site.aymen.passload;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

final class NetworkAddress {
    record Route(InetAddress address, List<LinkAddress> localPrefixes) {
        String origin(int port) {
            String host = address.getHostAddress().split("%", 2)[0];
            return "https://" + (address instanceof Inet6Address ? "[" + host + "]" : host) + ":" + port;
        }
    }

    static Route read(Context context, boolean publicNetwork) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        Network active = manager.getActiveNetwork();
        if (publicNetwork) return route(manager.getLinkProperties(active), true);
        if (wifiOrEthernet(manager.getNetworkCapabilities(active))) return route(manager.getLinkProperties(active), false);
        for (Network candidate : manager.getAllNetworks()) {
            if (wifiOrEthernet(manager.getNetworkCapabilities(candidate))) {
                Route found = route(manager.getLinkProperties(candidate), false);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean wifiOrEthernet(NetworkCapabilities capability) {
        return capability != null && (capability.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capability.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    private static Route route(LinkProperties properties, boolean publicNetwork) {
        if (properties == null) return null;
        InetAddress selected = null;
        int best = 0;
        List<LinkAddress> prefixes = new ArrayList<>();
        for (LinkAddress link : properties.getLinkAddresses()) {
            InetAddress address = link.getAddress();
            if (address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress())
                continue;
            if (link.getPrefixLength() > 0) prefixes.add(link);
            int rank = address instanceof Inet6Address ? 1 : 2;
            if (publicNetwork && globallyRouted(address)) rank += 2;
            if (rank > best) { best = rank; selected = address; }
        }
        return selected == null ? null : new Route(selected, prefixes);
    }

    static boolean contains(LinkAddress prefix, InetAddress candidate) {
        byte[] network = prefix.getAddress().getAddress();
        byte[] address = candidate.getAddress();
        if (network.length != address.length) return false;
        int octets = prefix.getPrefixLength() / Byte.SIZE;
        for (int i = 0; i < octets; i++) {
            if (network[i] != address[i]) return false;
        }
        int remaining = prefix.getPrefixLength() % Byte.SIZE;
        if (remaining == 0) return true;
        int mask = (0xff << (Byte.SIZE - remaining)) & 0xff;
        return ((network[octets] ^ address[octets]) & mask) == 0;
    }

    private static boolean globallyRouted(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) return (bytes[0] & 0xe0) == 0x20;
        int first = bytes[0] & 255;
        int second = bytes[1] & 255;
        return !address.isSiteLocalAddress() && first > 0 && first < 224 &&
            !(first == 100 && (second & 192) == 64) && first != 169 &&
            !(first == 192 && second == 0) && !(first == 198 && (second == 18 || second == 19));
    }
}
