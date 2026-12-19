package com.dave.tvremote;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Google TV / Android TV over Wi-Fi: the "Android TV Remote v2" protocol that Google's own TV remote uses.
 * Linking is on port 6467 (the TV shows a 6-character code), control is on port 6466, both TLS with our own
 * certificate. No developer mode needed on the TV. Plain Java on purpose, so it can be tested off the phone.
 * Message layouts: tronikos/androidtvremote2, polo.proto and remotemessage.proto.
 */
public class GoogleTvClient {

    public interface Store {
        String get(String key);

        void put(String key, String value);
    }

    public interface Listener {
        void onState(boolean connected);
    }

    /** Android key codes the TV understands. */
    public static final int K_HOME = 3, K_BACK = 4, K_UP = 19, K_DOWN = 20, K_LEFT = 21, K_RIGHT = 22, K_OK = 23,
            K_VOL_UP = 24, K_VOL_DOWN = 25, K_ENTER = 66, K_DEL = 67, K_MENU = 82, K_PLAY_PAUSE = 85,
            K_REWIND = 89, K_FFWD = 90, K_MUTE = 164, K_CH_UP = 166, K_CH_DOWN = 167, K_SETTINGS = 176;

    public static final int HOLD = 1, RELEASE = 2, PRESS = 3;

    // ping, key, text box, power, volume, app link
    private static final int FEATURES = 1 | 2 | 4 | 32 | 64 | 512;

    private final Store store;
    private final Executor main;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final ExecutorService pairExec = Executors.newSingleThreadExecutor();
    private final AtomicInteger pending = new AtomicInteger();
    private Listener listener;
    private volatile String ip;
    private volatile boolean linked;
    private volatile Conn conn;
    int pairPort = 6467, remotePort = 6466; // changed only by the test

    public GoogleTvClient(Store store, Executor main) {
        this.store = store;
        this.main = main;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void configure(String ip, boolean linked) {
        this.ip = ip;
        this.linked = linked && ip != null;
        disconnect();
    }

    public boolean isLinked() {
        return linked;
    }

    public String getIp() {
        return ip;
    }

    public boolean busy() {
        return pending.get() > 0;
    }

    // ------------------------------------------------------------------ commands

    private interface Job {
        void run() throws Exception;
    }

    private void submit(Job job, FireTvClient.Callback<Boolean> cb) {
        pending.incrementAndGet();
        exec.execute(() -> {
            String err = null;
            try {
                job.run();
            } catch (Exception e) {
                err = reason(e);
            } finally {
                pending.decrementAndGet();
            }
            final String why = err;
            if (cb != null) main.execute(() -> cb.done(why == null, why));
        });
    }

    /** Opens the connection ahead of the first button press. */
    public void warmUp() {
        if (linked) submit(this::connected, null);
    }

    public void key(int code, int direction, FireTvClient.Callback<Boolean> cb) {
        if (direction != RELEASE && pending.get() > 4) return; // drop runaway repeats, never a release
        submit(() -> keyNow(code, direction), cb);
    }

    /** Opens a link on the TV; the TV hands it to the app that owns it (YouTube, Netflix...). */
    public void link(String url, FireTvClient.Callback<Boolean> cb) {
        submit(() -> {
            Conn c = connected();
            c.refused = false;
            c.send(new Pb().msg(90, new Pb().str(1, url)));
            // the TV only answers when something is wrong, so give it a moment to complain
            long end = System.currentTimeMillis() + 1200;
            while (System.currentTimeMillis() < end) {
                if (c.refused) throw new IOException("the TV couldn't open that app");
                if (c.dead) throw new IOException("the TV dropped the connection");
                Thread.sleep(50);
            }
        }, cb);
    }

    // blocking versions, for the typing thread
    public void keyNow(int code, int direction) throws Exception {
        Conn c = connected();
        if ((c.active & 2) == 0) throw new IOException("the TV won't take buttons over Wi-Fi. Tap Wi-Fi to use IR");
        c.send(new Pb().msg(10, new Pb().num(1, code).num(2, direction)));
    }

    /** Puts text into the TV's text box at the cursor. */
    public void typeNow(String text) throws Exception {
        Conn c = connected();
        int len = text.length();
        Pb value = new Pb().num(1, len).num(2, len).str(3, text);
        Pb edit = new Pb().num(1, 1).msg(2, value);
        c.send(new Pb().msg(21, new Pb().num(1, c.imeCounter).num(2, c.fieldCounter).msg(3, edit)));
    }

    public void disconnect() {
        Conn c = conn;
        conn = null;
        if (c == null) return;
        new Thread(c::close, "gtv-close").start(); // closing TLS writes to the network
        main.execute(() -> {
            if (listener != null && conn == null) listener.onState(false);
        });
    }

    private static String reason(Exception e) {
        if (e instanceof NotLinkedException) return e.getMessage();
        if (e instanceof SocketTimeoutException) return "the TV didn't answer. Is it on?";
        if (e instanceof java.net.ConnectException || e instanceof java.net.NoRouteToHostException
                || e instanceof java.net.UnknownHostException)
            return "can't reach the TV. Is it on, and on the same Wi-Fi?";
        if (e.getClass() == IOException.class && e.getMessage() != null) return e.getMessage();
        return "connection problem (" + e.getClass().getSimpleName() + ")";
    }

    static class NotLinkedException extends IOException {
        NotLinkedException(String m) {
            super(m);
        }
    }

    // ------------------------------------------------------------------ control connection

    private synchronized Conn connected() throws Exception {
        Conn c = conn;
        if (c != null && !c.dead) return c;
        String to = ip;
        if (!linked || to == null) throw new NotLinkedException("the TV isn't linked over Wi-Fi yet");
        c = new Conn(to);
        conn = c;
        final Conn now = c;
        main.execute(() -> {
            if (listener != null && conn == now) listener.onState(true);
        });
        return c;
    }

    private class Conn {
        final SSLSocket s;
        final InputStream in;
        final OutputStream out;
        volatile boolean dead, started, refused;
        volatile Exception problem;
        volatile int imeCounter, fieldCounter;

        Conn(String to) throws Exception {
            s = open(to, remotePort);
            in = s.getInputStream();
            out = s.getOutputStream();
            s.setSoTimeout(20000); // the TV pings every few seconds, so a silent line is a dead one
            Thread t = new Thread(this::readLoop, "gtv-read");
            t.setDaemon(true);
            t.start();
            long end = System.currentTimeMillis() + 6000;
            synchronized (this) {
                while (!started && !dead) {
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) break;
                    wait(left);
                }
            }
            if (started) return;
            close();
            if (problem instanceof SSLException && !String.valueOf(problem.getMessage()).contains("I/O error"))
                throw new NotLinkedException("the TV has forgotten this phone. Link it again");
            if (problem != null) throw new IOException("the TV closed the connection");
            throw new SocketTimeoutException();
        }

        void readLoop() {
            try {
                while (true) handle(new Pb.Reader(readFrame(in)));
            } catch (Exception e) {
                problem = e;
            }
            synchronized (this) {
                dead = true;
                notifyAll();
            }
            try {
                s.close();
            } catch (Exception ignored) {
            }
            main.execute(() -> {
                if (conn == this) {
                    conn = null;
                    if (listener != null) listener.onState(false);
                }
            });
        }

        void handle(Pb.Reader m) throws IOException {
            while (m.next()) {
                switch (m.field) {
                    case 1: { // the TV says what it can do; answer with what we use
                        int theirs = (int) new Pb.Reader(m.bytes).find(1);
                        active = FEATURES & theirs;
                        send(new Pb().msg(1, new Pb().num(1, active).msg(2, new Pb()
                                .num(3, 1).str(4, "1").str(5, "atvremote").str(6, "1.0.0"))));
                        break;
                    }
                    case 2:
                        send(new Pb().msg(2, new Pb().num(1, active)));
                        break;
                    case 3:
                        refused = true;
                        break;
                    case 8: // ping
                        send(new Pb().msg(9, new Pb().num(1, new Pb.Reader(m.bytes).find(1))));
                        break;
                    case 20: { // which app and text box is in front
                        byte[] app = new Pb.Reader(m.bytes).findBytes(1), box = new Pb.Reader(m.bytes).findBytes(2);
                        imeCounter = app == null ? 0 : (int) new Pb.Reader(app).find(1);
                        fieldCounter = box == null ? 0 : (int) new Pb.Reader(box).find(1);
                        haveIme = imeCounter != 0;
                        haveField = fieldCounter != 0;
                        break;
                    }
                    case 21:
                        if (!haveIme) imeCounter = (int) new Pb.Reader(m.bytes).find(1);
                        if (!haveField) fieldCounter = (int) new Pb.Reader(m.bytes).find(2);
                        break;
                    case 22: {
                        byte[] box = new Pb.Reader(m.bytes).findBytes(2);
                        if (box != null) {
                            fieldCounter = (int) new Pb.Reader(box).find(1);
                            haveField = true;
                        }
                        break;
                    }
                    case 40:
                        synchronized (this) {
                            started = true;
                            notifyAll();
                        }
                        break;
                    default:
                        break;
                }
            }
        }

        volatile int active = FEATURES;
        boolean haveIme, haveField;

        void send(Pb m) throws IOException {
            synchronized (out) {
                out.write(m.frame());
                out.flush();
            }
        }

        void close() {
            dead = true;
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ linking

    private SSLSocket pairSocket;
    private String pairIp;

    /** Asks the TV to put its 6-character code on screen. */
    public void startLink(String to, FireTvClient.Callback<Boolean> cb) {
        pairExec.execute(() -> {
            String err = null;
            closePair();
            try {
                SSLSocket s = open(to, pairPort);
                pairSocket = s;
                pairIp = to;
                s.setSoTimeout(10000);
                OutputStream out = s.getOutputStream();
                InputStream in = s.getInputStream();
                out.write(outer().msg(10, new Pb().str(1, "atvremote").str(2, "TV Remote")).frame());
                out.flush();
                expect(in, 11);
                Pb hex6 = new Pb().num(1, 3).num(2, 6); // hexadecimal, 6 characters
                out.write(outer().msg(20, new Pb().msg(1, hex6).num(3, 1)).frame());
                out.flush();
                expect(in, 20);
                out.write(outer().msg(30, new Pb().msg(1, hex6).num(2, 1)).frame());
                out.flush();
                expect(in, 31);
            } catch (Exception e) {
                closePair();
                err = reason(e);
            }
            final String why = err;
            main.execute(() -> cb.done(why == null, why));
        });
    }

    public static final String WRONG_CODE = "That code doesn't match the one on the TV. Check it and try again.";

    /** Sends the code back. On success the TV remembers this phone's certificate. */
    public void finishLink(String code, FireTvClient.Callback<Boolean> cb) {
        pairExec.execute(() -> {
            String err = null;
            try {
                if (!code.matches("[0-9A-Fa-f]{6}")) throw new IOException(WRONG_CODE);
                SSLSocket s = pairSocket;
                if (s == null) throw new IOException("the TV closed the code screen. Start again");
                MessageDigest d = MessageDigest.getInstance("SHA-256");
                addKey(d, identity().cert);
                addKey(d, (X509Certificate) s.getSession().getPeerCertificates()[0]);
                d.update((byte) Integer.parseInt(code.substring(2, 4), 16));
                d.update((byte) Integer.parseInt(code.substring(4, 6), 16));
                byte[] secret = d.digest();
                if ((secret[0] & 0xFF) != Integer.parseInt(code.substring(0, 2), 16)) throw new IOException(WRONG_CODE);
                s.getOutputStream().write(outer().msg(40, new Pb().bytes(1, secret)).frame());
                s.getOutputStream().flush();
                expect(s.getInputStream(), 41);
                ip = pairIp;
                linked = true;
                closePair();
            } catch (Exception e) {
                err = reason(e);
                if (!WRONG_CODE.equals(err)) closePair();
            }
            final String why = err;
            main.execute(() -> cb.done(why == null, why));
        });
    }

    public void cancelLink() {
        pairExec.execute(this::closePair);
    }

    private void closePair() {
        try {
            if (pairSocket != null) pairSocket.close();
        } catch (Exception ignored) {
        }
        pairSocket = null;
    }

    private static Pb outer() {
        return new Pb().num(1, 2).num(2, 200);
    }

    private static void expect(InputStream in, int field) throws IOException {
        byte[] m = readFrame(in);
        long status = new Pb.Reader(m).find(2);
        if (status == 402) throw new IOException(WRONG_CODE);
        if (status != 200) throw new IOException("the TV refused (" + status + ")");
        if (new Pb.Reader(m).findBytes(field) == null) throw new IOException("the TV sent an unexpected reply");
    }

    private static void addKey(MessageDigest d, X509Certificate c) throws IOException {
        if (!(c.getPublicKey() instanceof RSAPublicKey)) throw new IOException("this TV uses a different kind of key");
        RSAPublicKey k = (RSAPublicKey) c.getPublicKey();
        d.update(unsigned(k.getModulus()));
        d.update(unsigned(k.getPublicExponent()));
    }

    private static byte[] unsigned(BigInteger n) {
        byte[] b = n.toByteArray();
        return b[0] == 0 && b.length > 1 ? java.util.Arrays.copyOfRange(b, 1, b.length) : b;
    }

    // ------------------------------------------------------------------ TLS and our certificate

    private static class Identity {
        PrivateKey key;
        X509Certificate cert;
    }

    private Identity id;

    private synchronized Identity identity() throws Exception {
        if (id != null) return id;
        String k = store.get("gtvKey"), c = store.get("gtvCert");
        if (k == null || c == null) {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KeyPair kp = g.generateKeyPair();
            k = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded());
            c = Base64.getEncoder().encodeToString(selfSigned(kp));
            store.put("gtvKey", k);
            store.put("gtvCert", c);
        }
        Identity i = new Identity();
        i.key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(k)));
        i.cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(c)));
        id = i;
        return i;
    }

    private SSLSocket open(String to, int port) throws Exception {
        final Identity me = identity();
        KeyManager km = new X509ExtendedKeyManager() {
            @Override
            public String[] getClientAliases(String t, Principal[] p) {
                return new String[]{"me"};
            }

            @Override
            public String chooseClientAlias(String[] t, Principal[] p, Socket s) {
                return "me";
            }

            @Override
            public String chooseEngineClientAlias(String[] t, Principal[] p, SSLEngine e) {
                return "me";
            }

            @Override
            public String[] getServerAliases(String t, Principal[] p) {
                return null;
            }

            @Override
            public String chooseServerAlias(String t, Principal[] p, Socket s) {
                return null;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return new X509Certificate[]{me.cert};
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return me.key;
            }
        };
        // the TV's certificate is self-signed; the on-screen code is what proves it's the right TV
        TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] c, String a) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] c, String a) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket();
        try {
            s.connect(new InetSocketAddress(to, port), 4000);
            s.setTcpNoDelay(true);
            s.setSoTimeout(6000);
            s.startHandshake();
        } catch (Exception e) {
            s.close();
            throw e;
        }
        return s;
    }

    /** Android has no public way to make a certificate for a plain key, so this writes the few fields by hand. */
    static byte[] selfSigned(KeyPair kp) throws Exception {
        byte[] sha256Rsa = der(0x30, der(0x06, new byte[]{0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 1, 1, 0x0B}),
                der(0x05));
        byte[] cn = der(0x30, der(0x06, new byte[]{0x55, 0x04, 0x03}), der(0x0C, "atvremote".getBytes(StandardCharsets.UTF_8)));
        byte[] name = der(0x30, der(0x31, cn));
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        long now = System.currentTimeMillis(), day = 86400000L;
        byte[] validity = der(0x30,
                der(0x17, f.format(new Date(now - 2 * day)).getBytes(StandardCharsets.US_ASCII)),
                der(0x17, f.format(new Date(now + 3650 * day)).getBytes(StandardCharsets.US_ASCII)));
        byte[] constraints = der(0x30, der(0x06, new byte[]{0x55, 0x1D, 0x13}),
                der(0x04, der(0x30, der(0x01, new byte[]{(byte) 0xFF}), der(0x02, new byte[]{0}))));
        byte[] altName = der(0x30, der(0x06, new byte[]{0x55, 0x1D, 0x11}),
                der(0x04, der(0x30, der(0x82, "atvremote".getBytes(StandardCharsets.US_ASCII)))));
        byte[] tbs = der(0x30,
                der(0xA0, der(0x02, new byte[]{2})),
                der(0x02, BigInteger.valueOf(now).toByteArray()),
                sha256Rsa, name, validity, name,
                kp.getPublic().getEncoded(),
                der(0xA3, der(0x30, constraints, altName)));
        Signature sg = Signature.getInstance("SHA256withRSA");
        sg.initSign(kp.getPrivate());
        sg.update(tbs);
        return der(0x30, tbs, sha256Rsa, der(0x03, new byte[]{0}, sg.sign()));
    }

    private static byte[] der(int tag, byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        if (len < 128) {
            o.write(len);
        } else if (len < 256) {
            o.write(0x81);
            o.write(len);
        } else {
            o.write(0x82);
            o.write(len >> 8);
            o.write(len);
        }
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ protobuf, just the bits needed

    private static byte[] readFrame(InputStream in) throws IOException {
        long len = 0;
        for (int shift = 0; ; shift += 7) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            len |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            if (shift > 28) throw new IOException("bad message from the TV");
        }
        if (len > 4 * 1024 * 1024) throw new IOException("bad message from the TV");
        byte[] d = new byte[(int) len];
        int at = 0;
        while (at < d.length) {
            int n = in.read(d, at, d.length - at);
            if (n < 0) throw new EOFException();
            at += n;
        }
        return d;
    }

    static class Pb {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();

        private static void varint(ByteArrayOutputStream to, long v) {
            while ((v & ~0x7FL) != 0) {
                to.write((int) (v & 0x7F) | 0x80);
                v >>>= 7;
            }
            to.write((int) v);
        }

        Pb num(int field, long v) {
            varint(o, (long) field << 3);
            varint(o, v);
            return this;
        }

        Pb bytes(int field, byte[] b) {
            varint(o, (long) field << 3 | 2);
            varint(o, b.length);
            o.write(b, 0, b.length);
            return this;
        }

        Pb str(int field, String s) {
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        Pb msg(int field, Pb m) {
            return bytes(field, m.o.toByteArray());
        }

        byte[] frame() {
            ByteArrayOutputStream f = new ByteArrayOutputStream();
            varint(f, o.size());
            f.write(o.toByteArray(), 0, o.size());
            return f.toByteArray();
        }

        static class Reader {
            private final byte[] d;
            private int at;
            int field;
            long num;
            byte[] bytes;

            Reader(byte[] d) {
                this.d = d;
            }

            private long varint() throws IOException {
                long v = 0;
                for (int shift = 0; shift < 70; shift += 7) {
                    if (at >= d.length) throw new IOException("bad message from the TV");
                    byte b = d[at++];
                    v |= (long) (b & 0x7F) << shift;
                    if (b >= 0) return v;
                }
                throw new IOException("bad message from the TV");
            }

            boolean next() throws IOException {
                if (at >= d.length) return false;
                long tag = varint();
                field = (int) (tag >>> 3);
                num = 0;
                bytes = new byte[0];
                int len;
                switch ((int) (tag & 7)) {
                    case 0:
                        num = varint();
                        return true;
                    case 1:
                        len = 8;
                        break;
                    case 2:
                        long n = varint();
                        len = n < 0 || n > d.length ? -1 : (int) n;
                        break;
                    case 5:
                        len = 4;
                        break;
                    default:
                        len = -1;
                }
                if (len < 0 || len > d.length - at) throw new IOException("bad message from the TV");
                bytes = java.util.Arrays.copyOfRange(d, at, at + len);
                at += len;
                return true;
            }

            long find(int f) throws IOException {
                while (next()) if (field == f) return num;
                return 0;
            }

            byte[] findBytes(int f) throws IOException {
                while (next()) if (field == f) return bytes;
                return null;
            }
        }
    }
}
