package io.zpb.house.network;

import java.net.InetSocketAddress;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/** 统一维护 HTTP 访问校验、客户端链接与 UDP 发现使用的网段，不重启业务服务。 */
public final class LanMonitor implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(LanMonitor.class);

    public record Status(String host, String instanceId, boolean listening) {}

    private final HouseDiscovery discovery;
    private final boolean demo;
    private final Supplier<Lan> detector;
    private volatile Lan current = Lan.loopback();
    private int httpPort;
    private String httpAddress;
    private InetSocketAddress endpoint;

    public LanMonitor(HouseDiscovery discovery, boolean demo) {
        this(discovery, demo, Lan::detect);
    }

    LanMonitor(HouseDiscovery discovery, boolean demo, Supplier<Lan> detector) {
        this.discovery = discovery;
        this.demo = demo;
        this.detector = detector;
    }

    public Lan current() {
        return current;
    }

    /** 地址和发现状态从同一次重检中读取，避免显示上一块网卡的下载链接。 */
    public synchronized Status status() {
        return new Status(
                current.lanAvailable() ? current.host() : null, discovery.instanceId(), discovery.listening());
    }

    @EventListener
    public void onServerReady(WebServerInitializedEvent event) {
        var context = event.getApplicationContext();
        if (context.getServerNamespace() != null) return;
        String address = context.getEnvironment().getProperty("server.address", "0.0.0.0");
        // Windows 接收子网广播需要通配绑定，实际回复仍受所选网段限制。
        bind(event.getWebServer().getPort(), address, new InetSocketAddress("0.0.0.0", HouseDiscovery.UDP_PORT));
    }

    synchronized void bind(int port, String address, InetSocketAddress udp) {
        discovery.close();
        httpPort = port;
        httpAddress = address;
        endpoint = udp;
        refresh();
    }

    /** 晚于服务启动才获得 IP、切换网卡、UDP 端口临时被占用时均可自动恢复。 */
    @Scheduled(initialDelay = 5_000, fixedDelay = 5_000)
    public synchronized void refresh() {
        if (demo || endpoint == null) return;
        Lan next = detector.get();
        if (!"0.0.0.0".equals(httpAddress) && !next.host().equals(httpAddress)) {
            // 显式绑定的 HTTP 地址没有监听新网卡，不能宣告新地址或扩大访问范围。
            next = Lan.loopback();
        }
        if (!next.equals(current)) {
            discovery.close();
            current = next;
            LOG.info("房管服务内网状态已更新，当前地址 {}", next.host());
        }
        if (HouseDiscovery.eligible(next, demo, httpPort, httpAddress)) {
            discovery.start(next, endpoint, httpPort);
        }
    }

    @Override
    public synchronized void close() {
        endpoint = null;
        current = Lan.loopback();
        discovery.close();
    }
}
