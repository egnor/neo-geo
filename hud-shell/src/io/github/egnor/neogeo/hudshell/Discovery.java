package io.github.egnor.neogeo.hudshell;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Finds pack controllers with repeated one-shot mDNS queries (RFC 6762 section 5.1).
 *
 * Queries go out from an ordinary UDP port, so responders reply to us directly,
 * and nothing here depends on receiving multicast or on Android's NsdManager.
 * Plain Java with no Android classes, so it also runs on a desktop JVM (see main).
 */
final class Discovery {
    static final String SERVICE = "_neo-geo._tcp.local";

    private static final int SCAN_MS = 2000;
    private static final int EXPIRE_MS = 7000;  // survives a couple of lost replies
    private static final int TYPE_A = 1, TYPE_PTR = 12, TYPE_SRV = 33;

    static final class Instance {
        final String name, host;
        final int port;
        private final long seenNanos = System.nanoTime();

        Instance(String name, String host, int port) {
            this.name = name;
            this.host = host;
            this.port = port;
        }

        String address() { return host + ":" + port; }
    }

    private final Map<String, Instance> found = new TreeMap<>();
    private volatile boolean stopped = false;

    void start() {
        Thread thread = new Thread(this::run, "mdns-scan");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() { stopped = true; }

    /** Instances heard from recently, sorted by name. */
    List<Instance> instances() {
        synchronized (found) {
            long now = System.nanoTime();
            found.values().removeIf(i -> now - i.seenNanos > EXPIRE_MS * 1_000_000L);
            return new ArrayList<>(found.values());
        }
    }

    private void run() {
        while (!stopped) {
            try {
                scan();
            } catch (IOException e) {
                sleep(SCAN_MS);  // e.g. Wi-Fi still coming up
            }
        }
    }

    /** Sends one query on each interface, then collects replies for SCAN_MS. */
    private void scan() throws IOException {
        try (MulticastSocket socket = new MulticastSocket(0)) {
            byte[] query = query();
            InetAddress group = InetAddress.getByName("224.0.0.251");
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                try {
                    if (!nif.isUp() || nif.isLoopback() || !nif.supportsMulticast()) continue;
                    socket.setNetworkInterface(nif);
                    socket.send(new DatagramPacket(query, query.length, group, 5353));
                } catch (IOException e) {
                    // No IPv4 or no route on this interface; others may work
                }
            }

            long end = System.nanoTime() + SCAN_MS * 1_000_000L;
            DatagramPacket packet = new DatagramPacket(new byte[9000], 9000);
            while (!stopped) {
                long leftMs = (end - System.nanoTime()) / 1_000_000L;
                if (leftMs <= 0) return;
                socket.setSoTimeout((int) leftMs);
                packet.setLength(9000);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    return;
                }
                List<Instance> heard;
                try {
                    heard = parse(ByteBuffer.wrap(packet.getData(), 0, packet.getLength()),
                        packet.getAddress().getHostAddress());
                } catch (RuntimeException e) {
                    continue;  // malformed packet
                }
                synchronized (found) {
                    for (Instance i : heard) found.put(i.name, i);
                }
            }
        }
    }

    private static byte[] query() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = {0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0};  // one question
        out.write(header, 0, header.length);
        for (String label : SERVICE.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.UTF_8);
            out.write(b.length);
            out.write(b, 0, b.length);
        }
        byte[] tail = {0, 0, TYPE_PTR, 0, 1};  // end of name, type PTR, class IN
        out.write(tail, 0, tail.length);
        return out.toByteArray();
    }

    private static List<Instance> parse(ByteBuffer buf, String sender) {
        buf.position(4);
        int questions = buf.getShort();
        int records = buf.getShort() + buf.getShort() + buf.getShort();
        for (int i = 0; i < questions; i++) {
            name(buf);
            buf.getInt();
        }

        List<String> names = new ArrayList<>();
        Map<String, Integer> ports = new HashMap<>();
        List<String> hosts = new ArrayList<>();
        for (int i = 0; i < records; i++) {
            String owner = name(buf);
            int type = buf.getShort();
            buf.getShort();  // class
            buf.getInt();  // TTL
            int length = buf.getShort() & 0xffff;
            int end = buf.position() + length;
            if (type == TYPE_PTR && owner.equalsIgnoreCase(SERVICE)) {
                names.add(name(buf));
            } else if (type == TYPE_SRV) {
                buf.getInt();  // priority, weight
                ports.put(owner, buf.getShort() & 0xffff);
            } else if (type == TYPE_A) {
                hosts.add((buf.get() & 0xff) + "." + (buf.get() & 0xff) + "."
                    + (buf.get() & 0xff) + "." + (buf.get() & 0xff));
            }
            buf.position(end);
        }

        // A multihomed pack may list addresses we can't reach (docker bridges, etc),
        // so prefer the one that answered, unless it's a relay for some other host.
        String host = hosts.isEmpty() || hosts.contains(sender) ? sender : hosts.get(0);
        List<Instance> result = new ArrayList<>();
        for (String full : names) {
            Integer port = ports.get(full);
            if (port == null || full.length() <= SERVICE.length()) continue;
            String instance = full.substring(0, full.length() - SERVICE.length() - 1);
            result.add(new Instance(instance, host, port));
        }
        return result;
    }

    /** Reads a DNS name, following compression pointers. */
    private static String name(ByteBuffer buf) {
        StringBuilder sb = new StringBuilder();
        int resume = -1;
        for (int jumps = 0; ; ) {
            int n = buf.get() & 0xff;
            if (n == 0) break;
            if (n >= 0xc0) {
                int target = (n & 0x3f) << 8 | (buf.get() & 0xff);
                if (resume < 0) resume = buf.position();
                if (++jumps > 20) throw new IllegalArgumentException("pointer loop");
                buf.position(target);
                continue;
            }
            byte[] label = new byte[n];
            buf.get(label);
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(label, StandardCharsets.UTF_8));
        }
        if (resume >= 0) buf.position(resume);
        return sb.toString();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Desktop check: java Discovery.java */
    public static void main(String[] args) {
        Discovery d = new Discovery();
        d.start();
        while (true) {
            sleep(1000);
            StringBuilder sb = new StringBuilder("found:");
            for (Instance i : d.instances()) {
                sb.append(" [").append(i.name).append(' ').append(i.address()).append(']');
            }
            System.out.println(sb);
        }
    }
}
