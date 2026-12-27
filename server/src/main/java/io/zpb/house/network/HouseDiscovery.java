package io.zpb.house.network;

import io.zpb.house.Application;
import io.zpb.house.dao.Db;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 仅响应当前业务网段的客户端查询，不主动广播。发现结果不参与登录和授权判断。 */
@Component
public final class HouseDiscovery implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(HouseDiscovery.class);
    private static final int UDP_PORT = 9281;
    private static final String PREFIX = "QIJU-HOUSE/1 DISCOVER ";
    private static final int LENGTH = PREFIX.length() + 32;
    private static final Pattern HEX = Pattern.compile("[0-9a-f]{32}");
    private final Lan lan;
    private final String instanceId;
    private volatile DatagramSocket socket;

    public HouseDiscovery(Db db, Lan lan) {
        this.lan = lan;
        this.instanceId = loadId(db.dir().resolve("discovery.id"));
    }

    public String instanceId() {
        return instanceId;
    }

    // 即使暂时没有内网网卡，本机连接得到的服务标识也应与将来联网后相同。
    private static String loadId(Path file) {
        try {
            try {
                String id = UUID.randomUUID().toString().replace("-", "");
                Files.writeString(file, id, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
                return id;
            } catch (FileAlreadyExistsException existing) {
                if (Files.size(file) == 32) {
                    String id = Files.readString(file, StandardCharsets.US_ASCII);
                    if (HEX.matcher(id).matches()) return id;
                }
                throw new IOException("服务标识格式无效");
            }
        } catch (IOException | SecurityException ex) {
            LOG.warn("无法读写 discovery.id，已停用自动发现，可手动连接。{}", ex.getMessage());
            return null;
        }
    }

    public boolean listening() {
        var current = socket;
        return current != null && !current.isClosed();
    }

    public static boolean eligible(Lan lan, boolean demo, int httpPort, String address) {
        return !demo
                && httpPort == 9280
                && lan.lanAvailable()
                && ("0.0.0.0".equals(address) || lan.host().equals(address));
    }

    @EventListener
    public void onServerReady(WebServerInitializedEvent event) {
        var context = event.getApplicationContext();
        int httpPort = event.getWebServer().getPort();
        String address = context.getEnvironment().getProperty("server.address", "0.0.0.0");
        if (context.getServerNamespace() == null && eligible(lan, Application.DEMO, httpPort, address)) {
            // Windows 接收子网广播需要通配绑定。回复仅使用收到的报文的源地址和端口。
            start(new InetSocketAddress("0.0.0.0", UDP_PORT), httpPort);
        }
    }

    public synchronized void start(InetSocketAddress local, int httpPort) {
        if (instanceId == null || listening()) return;
        DatagramSocket listener = null;
        try {
            listener = DatagramChannel.open(StandardProtocolFamily.INET).socket();
            listener.setReuseAddress(false);
            listener.setBroadcast(false);
            listener.bind(local);
            var bound = listener;
            Thread.ofPlatform().daemon().name("house-discovery").start(() -> receive(bound, httpPort));
            socket = bound;
        } catch (IOException | RuntimeException ex) {
            if (listener != null) listener.close();
            LOG.warn("无法监听 UDP {}，请手动连接房管服务器。{}", local.getPort(), ex.getMessage());
        }
    }

    private void receive(DatagramSocket listener, int httpPort) {
        // 多留一字节，防止长包被截断后刚好与合法请求相同。
        byte[] buffer = new byte[LENGTH + 1];
        var packet = new DatagramPacket(buffer, buffer.length);
        var limit = new RateLimit();
        try (listener) {
            while (!listener.isClosed()) {
                packet.setLength(buffer.length);
                try {
                    listener.receive(packet);
                } catch (IOException ex) {
                    if (!listener.isClosed()) LOG.warn("自动发现接收失败，请改用手动连接。{}", ex.getMessage());
                    break;
                }
                String nonce = requestNonce(lan, packet);
                if (nonce == null || !limit.allow(packet.getAddress(), System.nanoTime())) continue;
                byte[] reply = ("QIJU-HOUSE/1 HERE " + nonce + " " + instanceId + " " + httpPort)
                        .getBytes(StandardCharsets.US_ASCII);
                try {
                    listener.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
                } catch (IOException ignored) {
                    // 单个客户端离线不影响其他客户端。
                }
            }
        }
    }

    public static String requestNonce(Lan lan, DatagramPacket packet) {
        int port = packet.getPort();
        if (packet.getLength() != LENGTH
                || port < 1024
                || port == UDP_PORT
                || !(packet.getAddress() instanceof Inet4Address from)
                || !lan.allows(from.getHostAddress())) return null;
        if (lan.prefixLength() < 31) {
            int hosts = -1 >>> lan.prefixLength();
            int host = ByteBuffer.wrap(from.getAddress()).getInt() & hosts;
            if (host == 0 || host == hosts) return null;
        }
        String input = new String(packet.getData(), packet.getOffset(), LENGTH, StandardCharsets.US_ASCII);
        if (!input.startsWith(PREFIX)) return null;
        String nonce = input.substring(PREFIX.length());
        return HEX.matcher(nonce).matches() ? nonce : null;
    }

    // 单接收线程。总配额同时限制每秒维护的地址数。
    public static final class RateLimit {
        private final Map<InetAddress, Integer> counts = new HashMap<>();
        private long since;
        private int replies;

        boolean allow(InetAddress from, long now) {
            if (replies == 0 || now - since >= 1_000_000_000L) {
                since = now;
                counts.clear();
                replies = 0;
            }
            if (replies >= 60 || counts.getOrDefault(from, 0) >= 6) return false;
            counts.merge(from, 1, Integer::sum);
            replies++;
            return true;
        }
    }

    @Override
    @PreDestroy
    public synchronized void close() {
        if (socket != null) socket.close();
        socket = null;
    }
}
