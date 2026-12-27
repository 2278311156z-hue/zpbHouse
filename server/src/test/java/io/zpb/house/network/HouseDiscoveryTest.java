package io.zpb.house.network;

import static org.junit.jupiter.api.Assertions.*;

import io.zpb.house.dao.Db;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HouseDiscoveryTest {
    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final String REQUEST = "QIJU-HOUSE/1 DISCOVER " + NONCE;

    private static Lan example() throws Exception {
        return new Lan((Inet4Address) InetAddress.getByName("192.168.3.140"), 25);
    }

    private static DatagramPacket packet(String text, InetSocketAddress peer) {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        return new DatagramPacket(bytes, bytes.length, peer);
    }

    @Test
    void idSurvivesRestartAndAddressChangeAndIsIndependentFromLicense(@TempDir Path dir) throws Exception {
        var db = new Db(dir.toString());
        var first = new HouseDiscovery(db, Lan.loopback());
        assertFalse(first.listening());
        assertTrue(first.instanceId().matches("[a-f0-9]{32}"));
        assertEquals(first.instanceId(), Files.readString(dir.resolve("discovery.id")));
        assertEquals(first.instanceId(), new HouseDiscovery(db, example()).instanceId());
        var otherDb = new Db(dir.resolve("other").toString());
        assertNotEquals(first.instanceId(), new HouseDiscovery(otherDb, example()).instanceId());
        assertFalse(Files.exists(dir.resolve("license")));
        Files.writeString(dir.resolve("discovery.id"), "damaged");
        var invalid = new HouseDiscovery(db, Lan.loopback());
        invalid.start(new InetSocketAddress("127.0.0.1", 0), 12345);
        assertFalse(invalid.listening());
        assertNull(invalid.instanceId());
        assertEquals("damaged", Files.readString(dir.resolve("discovery.id")));
    }

    @Test
    void onlyProductionLanStartsDiscovery() throws Exception {
        var lan = example();
        assertTrue(HouseDiscovery.eligible(lan, false, 9280, "0.0.0.0"));
        assertTrue(HouseDiscovery.eligible(lan, false, 9280, lan.host()));
        assertFalse(HouseDiscovery.eligible(lan, true, 9280, "0.0.0.0"));
        assertFalse(HouseDiscovery.eligible(lan, false, 19280, "0.0.0.0"));
        assertFalse(HouseDiscovery.eligible(lan, false, 9280, "127.0.0.1"));
        assertFalse(HouseDiscovery.eligible(Lan.loopback(), false, 9280, "0.0.0.0"));
    }

    @Test
    void exactRequestFromUnicastClientOnTheSelectedNetworkOnly() throws Exception {
        var lan = example();
        var peer = new InetSocketAddress("192.168.3.145", 55000);
        assertEquals(NONCE, HouseDiscovery.requestNonce(lan, packet(REQUEST, peer)));
        for (String text : new String[] {
            REQUEST + "\n",
            REQUEST.substring(1),
            REQUEST.toUpperCase(),
            REQUEST.replace("DISCOVER", "Discover"),
            REQUEST.replace("/1", "/2"),
            REQUEST.replace('f', 'g')
        }) {
            assertNull(HouseDiscovery.requestNonce(lan, packet(text, peer)));
        }
        for (String ip : new String[] {
            "192.168.4.145",
            "192.168.3.126",
            "192.168.3.128",
            "192.168.3.255",
            "127.0.0.1",
            "::1",
            "10.1.1.2",
            "255.255.255.255"
        }) {
            assertNull(HouseDiscovery.requestNonce(lan, packet(REQUEST, new InetSocketAddress(ip, 55000))));
        }
        for (int port : new int[] {0, 53, 9281}) {
            assertNull(
                    HouseDiscovery.requestNonce(lan, packet(REQUEST, new InetSocketAddress(peer.getAddress(), port))));
        }
    }

    @Test
    void replyBudgetIsBoundedAndResets() throws Exception {
        var limit = new HouseDiscovery.RateLimit();
        for (int host = 1; host <= 10; ++host) {
            var client = InetAddress.getByName("192.168.3." + host);
            for (int i = 0; i < 6; i++) assertTrue(limit.allow(client, i));
            assertFalse(limit.allow(client, 7));
        }
        var client = InetAddress.getByName("192.168.3.11");
        assertFalse(limit.allow(client, 999_999_999));
        assertTrue(limit.allow(client, 1_000_000_000));
    }

    @Test
    void isolatedUdpRejectsMalformedPacketsRepliesToSourceAndReleasesPort(@TempDir Path dir) throws Exception {
        // 只在回环随机端口收发，绝不向局域网发包或使用正式服务端口。
        var local = new InetSocketAddress("127.0.0.1", 0);
        var db = new Db(dir.toString());
        try (var service = new HouseDiscovery(db, Lan.loopback());
                var client = new DatagramSocket(local)) {
            InetSocketAddress target;
            try (var occupied = new DatagramSocket(local)) {
                target = (InetSocketAddress) occupied.getLocalSocketAddress();
                assertNotEquals(9281, target.getPort());
                service.start(target, 12345);
                assertFalse(service.listening());
            }
            service.start(target, 12345);
            assertTrue(service.listening());
            client.setSoTimeout(250);
            client.send(packet("too short", target));
            client.send(packet(REQUEST + " more", target));
            byte[] buf = new byte[256];
            var received = new DatagramPacket(buf, buf.length);
            assertThrows(SocketTimeoutException.class, () -> client.receive(received));
            client.setSoTimeout(2000);
            client.send(packet(REQUEST, target));
            client.receive(received);
            assertEquals(target, received.getSocketAddress());
            assertEquals(
                    "QIJU-HOUSE/1 HERE " + NONCE + " " + service.instanceId() + " 12345",
                    new String(buf, 0, received.getLength(), StandardCharsets.US_ASCII));
            service.close();
            assertFalse(service.listening());
            service.start(target, 12345);
            assertTrue(service.listening());
        }
    }
}
