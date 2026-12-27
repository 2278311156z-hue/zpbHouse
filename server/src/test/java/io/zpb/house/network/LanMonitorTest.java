package io.zpb.house.network;

import static org.junit.jupiter.api.Assertions.*;

import io.zpb.house.dao.Db;
import io.zpb.house.security.AccessGate;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class LanMonitorTest {
    // 网卡用固定的模拟值，实际 UDP 监听始终只使用本机回环和随机端口。
    private static final InetSocketAddress LOCAL = new InetSocketAddress("127.0.0.1", 0);

    private static Lan address(String ip, int prefix) throws Exception {
        return new Lan((Inet4Address) InetAddress.getByName(ip), prefix);
    }

    private static int download(AccessGate gate, String remote, String host, String local) throws Exception {
        var request = new MockHttpServletRequest("GET", "/client");
        request.setRemoteAddr(remote);
        request.setServerName(host);
        request.setLocalAddr(local);
        var response = new MockHttpServletResponse();
        gate.doFilter(request, response, (req, res) -> {});
        return response.getStatus();
    }

    @Test
    void lateDhcpNicSwitchAndDisconnectUpdateAccessAndDiscoveryTogether(@TempDir Path dir) throws Exception {
        var discovery = new HouseDiscovery(new Db(dir.toString()));
        var active = new AtomicReference<>(Lan.loopback());
        try (var monitor = new LanMonitor(discovery, false, active::get)) {
            // 公开下载入口仅校验网段及请求地址，不依赖登录或授权服务。
            var gate = new AccessGate(null, null, monitor, JsonMapper.builder().build());
            monitor.bind(9280, "0.0.0.0", LOCAL);
            String instance = monitor.status().instanceId();
            assertNotNull(instance);
            assertNull(monitor.status().host());
            assertFalse(discovery.listening());
            String first = "192.168.31.140";
            String second = "10.0.1.20";
            assertEquals(403, download(gate, "192.168.31.42", first, first));

            active.set(address(first, 24));
            monitor.refresh();
            assertEquals(new LanMonitor.Status(first, instance, true), monitor.status());
            assertEquals(200, download(gate, "192.168.31.42", first, first));
            active.set(address(first, 25));
            monitor.refresh();
            assertEquals(403, download(gate, "192.168.31.42", first, first));
            assertEquals(200, download(gate, "192.168.31.141", first, first));

            active.set(address(second, 24));
            monitor.refresh();
            assertEquals(new LanMonitor.Status(second, instance, true), monitor.status());
            assertEquals(403, download(gate, "192.168.31.141", first, first));
            assertEquals(403, download(gate, "192.168.31.141", second, second));
            assertEquals(403, download(gate, "10.0.1.9", first, second));
            assertEquals(403, download(gate, "10.0.1.9", second, first));
            assertEquals(200, download(gate, "10.0.1.9", second, second));

            active.set(Lan.loopback());
            monitor.refresh();
            assertEquals(new LanMonitor.Status(null, instance, false), monitor.status());
            assertEquals(403, download(gate, "10.0.1.9", second, second));
            assertEquals(200, download(gate, "127.0.0.1", "localhost", "127.0.0.1"));
            active.set(address(second, 24));
            monitor.refresh();
            assertEquals(new LanMonitor.Status(second, instance, true), monitor.status());
        }
        assertFalse(discovery.listening());
    }

    @Test
    void demoAndExplicitBindingCannotExpandToAnotherInterface(@TempDir Path dir) throws Exception {
        var discovery = new HouseDiscovery(new Db(dir.toString()));
        try (var demo = new LanMonitor(discovery, true, () -> fail("演示版无需枚举网卡"))) {
            demo.bind(9280, "0.0.0.0", LOCAL);
            demo.refresh();
            assertFalse(demo.current().lanAvailable());
            assertFalse(discovery.listening());
        }
        var active = new AtomicReference<>(address("192.168.1.20", 24));
        try (var monitor = new LanMonitor(discovery, false, active::get)) {
            monitor.bind(9280, "127.0.0.1", LOCAL);
            assertFalse(monitor.current().lanAvailable());
            monitor.bind(9280, active.get().host(), LOCAL);
            assertTrue(discovery.listening());
            active.set(address("192.168.1.21", 24));
            monitor.refresh();
            assertNull(monitor.status().host());
            assertFalse(discovery.listening());
        }
    }

    @Test
    void retriesBusyUdpPortWithoutRequiringAnAddressChange(@TempDir Path dir) throws Exception {
        var discovery = new HouseDiscovery(new Db(dir.toString()));
        var lan = address("192.168.1.20", 24);
        try (var monitor = new LanMonitor(discovery, false, () -> lan)) {
            try (var occupied = new DatagramSocket(LOCAL)) {
                monitor.bind(9280, "0.0.0.0", (InetSocketAddress) occupied.getLocalSocketAddress());
                assertFalse(discovery.listening());
                assertEquals(lan.host(), monitor.status().host());
            }
            monitor.refresh();
            assertTrue(discovery.listening());
            monitor.close();
            monitor.refresh();
            assertFalse(discovery.listening());
        }
    }
}
