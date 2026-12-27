package io.zpb.house.network;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 仅从系统网卡表选择内网地址，离线环境无需 DNS 或外部网络探测。 */
public record Lan(Inet4Address bind, int prefixLength) {
    private static final Pattern IPV4 = Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    // Windows 可能把 Hyper-V 虚拟交换机报告为物理网卡，需要结合名称识别。
    private static final Pattern EXCLUDED = Pattern.compile(
            "virtual|hyper[- ]?v|wsl|vethernet|veth|vmware|vmnet|vbox|virbr|bridge|docker|podman|container|"
                    + "vpn|tunnel|wireguard|wintun|tailscale|zerotier|hamachi|anyconnect|globalprotect|fortinet|"
                    + "clash|mihomo|loopback|miniport|npcap|wi-fi direct|虚拟|回环|隧道|网桥|"
                    + "(?:^|\\s)(?:u?tun|tap|wg|br-|cni|ppp)(?:\\d|\\s|-|$)");
    private static final Pattern WIRELESS = Pattern.compile("wireless|wi[- ]?fi|wlan|802\\.11|无线|^wl");
    private static final Pattern WIRED = Pattern.compile("ethernet|gbe|以太网|有线|^(?:eth|en|lan)");

    public static Lan detect() {
        var candidates = new ArrayList<Candidate>();
        try {
            for (var nic : NetworkInterface.networkInterfaces().toList()) {
                try {
                    if (!nic.isUp() || nic.isLoopback() || nic.isPointToPoint() || nic.isVirtual()) continue;
                    for (var assigned : nic.getInterfaceAddresses()) {
                        var address = assigned.getAddress();
                        if (address instanceof Inet4Address ip && !ip.equals(assigned.getBroadcast())) {
                            candidates.add(new Candidate(
                                    nic.getName(),
                                    nic.getDisplayName(),
                                    nic.getIndex(),
                                    ip,
                                    assigned.getNetworkPrefixLength()));
                        }
                    }
                } catch (SocketException | SecurityException ignored) {
                    // 枚举期间网卡可能断开，继续检查其余网卡。
                }
            }
        } catch (SocketException | SecurityException ignored) {
            return loopback();
        }
        return select(candidates);
    }

    public record Candidate(String name, String description, int index, Inet4Address ip, int prefixLength) {
        private int priority() {
            String label = (name + " " + description).toLowerCase(Locale.ROOT);
            if (!usableSubnet(ip, prefixLength) || EXCLUDED.matcher(label).find()) return -1;
            if (WIRELESS.matcher(label).find()) return 1;
            return WIRED.matcher(label).find() ? 0 : -1;
        }
    }

    public static Lan select(List<Candidate> candidates) {
        return candidates.stream()
                .filter(c -> c.priority() >= 0)
                .min(Comparator.comparingInt(Candidate::priority)
                        .thenComparingInt(Candidate::index)
                        .thenComparingLong(c -> Integer.toUnsignedLong(
                                ByteBuffer.wrap(c.ip.getAddress()).getInt())))
                .map(c -> new Lan(c.ip, c.prefixLength))
                .orElseGet(Lan::loopback);
    }

    public static Lan loopback() {
        try {
            return new Lan((Inet4Address) InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 32);
        } catch (UnknownHostException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static boolean local(String remote) {
        return "127.0.0.1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote) || "::1".equals(remote);
    }

    public String host() {
        return bind.isLoopbackAddress() ? "localhost" : bind.getHostAddress();
    }

    public boolean lanAvailable() {
        return usableSubnet(bind, prefixLength);
    }

    // 缺失掩码或 /32 不能提供同网段访问，须在网卡排序前排除。
    private static boolean usableSubnet(Inet4Address ip, int prefix) {
        return ip.isSiteLocalAddress() && prefix > 0 && prefix < 32;
    }

    /** 以实际连接的来源地址判断网段，忽略代理转发头。 */
    public boolean allows(String remote) {
        if (bind.getHostAddress().equals(remote)) return true;
        if (!lanAvailable() || remote == null || !IPV4.matcher(remote).matches()) return false;
        int peer = 0;
        for (String part : remote.split("\\.")) {
            int value = Integer.parseInt(part);
            if (value > 255 || (part.length() > 1 && part.charAt(0) == '0')) return false;
            peer = (peer << 8) | value;
        }
        // 即使系统分配的掩码过宽，也将访问限制在对应的私网地址范围内。
        int privatePrefix =
                switch (Byte.toUnsignedInt(bind.getAddress()[0])) {
                    case 10 -> 8;
                    case 172 -> 12;
                    default -> 16;
                };
        int mask = -1 << (32 - Math.max(prefixLength, privatePrefix));
        return (peer & mask) == (ByteBuffer.wrap(bind.getAddress()).getInt() & mask);
    }
}
