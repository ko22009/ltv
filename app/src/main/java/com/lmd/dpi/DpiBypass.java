package com.lmd.dpi;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Automatic DPI bypass without user settings. Runs a bundled ByeDPI (libciadpi.so) on localhost
 * and installs a default ProxySelector: each HTTPS host is probed once; if a direct TLS handshake
 * is cut by the network but works through ByeDPI, its connections go through it, otherwise direct.
 */
public final class DpiBypass {
    private static final String TAG = "LmdDpi: ";
    /** Master switch mirroring Settings.AUTO_BYPASS so toggling it off at runtime disables proxy routing immediately. */
    public static volatile boolean enabled = true;
    /** Last resort: the HTTP proxy of LazyMedia (used with its developer's permission); switched in the settings. */
    public static volatile boolean appProxyAllowed = true;
    /** The same proxy for the torrent sites (rutor and its mirrors); a separate switch, as in LazyMedia. */
    public static volatile boolean appProxyTorrentsAllowed = true;
    /** Development only: use a ByeDPI that already runs elsewhere (for example on the PC for an emulator). */
    public static volatile String externalSocksHost = null;
    public static volatile int externalSocksPort = 0;
    private static final String HOST = "127.0.0.1";
    /**
     * Ports the local front-end and ciadpi work on. Another app with a bypass of its own (the same ByeDPI) may sit on
     * the standard numbers, so at the start each port is traded for a free one quietly (see [freePort]); ciadpi would
     * exit at once otherwise and the app would take the whole bypass for dead.
     */
    private static volatile int SOCKS_PORT = 18080;
    private static volatile int CONNECT_PORT = 18081;

    /** The socks port ciadpi is on now; a rotation reads it before any trade (package-private for the unit test). */
    static int socksPort() {
        return SOCKS_PORT;
    }

    // desync tricks tried in turn on the first launch (ciadpi options); the one that works on this network is remembered
    static final String[][] STRATEGIES = {
            {"--disorder", "1+s"},
            {"--split", "1+s"},
            {"--tlsrec", "1+s"},
            {"--oob", "1+s"},
            {"--fake", "-1", "--ttl", "8"},
            {"--disorder", "1", "--tlsrec", "3+s"},
    };
    // the hosts the app really needs first (catalog and posters come from TMDB); rutor stays for the torrent search
    private static final String[] TEST_HOSTS = {"api.themoviedb.org", "image.tmdb.org", "rutor.info", "rutor.is"};
    private static volatile String[] strategy = STRATEGIES[0];
    /** File where the working strategy index is kept; set by the app before start(). */
    public static volatile File strategyFile;
    private static final int DIRECT_TIMEOUT_MS = 3000;
    private static final int DPI_TIMEOUT_MS = 4000;
    private static final long TTL_DIRECT_MS = 20 * 60 * 1000L;
    // short: when the direct way opens again (a router setting changed), the app must not stay on the bypass for an hour
    private static final long TTL_DPI_MS = 10 * 60 * 1000L;
    private static final long TTL_FAILED_MS = 2 * 60 * 1000L;

    private static final ExecutorService POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "lmd-dpi");
            t.setDaemon(true);
            return t;
        }
    });
    private static final ConcurrentHashMap<String, Decision> CACHE = new ConcurrentHashMap<String, Decision>();
    private static final ConcurrentHashMap<String, FutureTask<Decision>> PENDING =
            new ConcurrentHashMap<String, FutureTask<Decision>>();
    private static final List<Proxy> DIRECT = Collections.singletonList(Proxy.NO_PROXY);
    /** Rebuilt when the connect port is traded for a free one at the start; read by the pool threads, written by start. */
    private static volatile Proxy VIA_DPI = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(HOST, CONNECT_PORT));
    // the app's own fallback HTTP proxy for RU users, tried last
    private static final String APP_PROXY_HOST = "n.thenewone.lol";
    private static final int APP_PROXY_PORT = 29976;
    // last known address, used when the system resolver cannot find the proxy name
    private static final String APP_PROXY_FALLBACK_IP = "185.14.30.185";
    private static volatile InetSocketAddress appProxyAddress;

    private static InetSocketAddress appProxy() {
        InetSocketAddress a = appProxyAddress;
        if (a == null) {
            try {
                a = new InetSocketAddress(InetAddress.getByName(APP_PROXY_HOST), APP_PROXY_PORT);
            } catch (Exception e) {
                try {
                    a = new InetSocketAddress(InetAddress.getByName(APP_PROXY_FALLBACK_IP), APP_PROXY_PORT);
                } catch (Exception ignored) {
                    return InetSocketAddress.createUnresolved(APP_PROXY_HOST, APP_PROXY_PORT);
                }
            }
            appProxyAddress = a;
        }
        return a;
    }

    // Per-site strategies: a site the common strategy does not open is tried with the others, and the one that works is
    // remembered for that site (kept in a file next to the common strategy). Each extra strategy runs as its own ciadpi
    // with its own local ports, started only when needed.
    private static final int EXTRA_SOCKS_BASE = 18100;
    static final int EXTRA_CONNECT_BASE = 18200;
    /** How far the port of an extra strategy may drift from its base: the "ours" checks below read the same span. */
    static final int EXTRA_PORT_SPAN = 100;
    private static final int EXTRA_PROBE_MS = 3500;
    private static final ConcurrentHashMap<String, Integer> HOST_STRATEGY = new ConcurrentHashMap<String, Integer>();
    private static final Process[] EXTRA = new Process[STRATEGIES.length];
    /** Ports picked once for each extra strategy (a lane of its own, so two extras never trade the same port). */
    private static final int[] EXTRA_SOCKS_PORTS = new int[STRATEGIES.length];
    private static final int[] EXTRA_CONNECT_PORTS = new int[STRATEGIES.length];
    /**
     * Listeners of the CONNECT fronts, kept so a port trade can close the old one: a front that keeps listening on a
     * number taken out of use holds it, and the next bind on that number would fail. Volatile: read by the accept loops.
     */
    private static volatile ServerSocket FRONT_SOCKET;
    private static volatile ServerSocket[] EXTRA_SOCKETS = new ServerSocket[STRATEGIES.length];
    /**
     * Every CONNECT port this bypass has served on, current and retired: a cached decision or a tunnel in flight may
     * still name one of them. The probe below reads it in [isOurConnectPort] before a connect, so writes are locked.
     */
    private static final java.util.Set<Integer> OWN_PORTS =
            Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());
    private static int commonIndex = 0;

    private static String libDir;
    private static Process process;
    private static long lastStart;
    private static boolean started;
    /**
     * How many times ciadpi exited at once in a row without its ports being traded (an ABI it cannot run on).
     * Volatile: [retune] reads and resets it without the lock that [ensureProcess] takes.
     */
    private static volatile int exitsWithoutPortChange;
    /** Set after [MAX_INSTANT_EXITS] such exits: no more respawns until [retune] or the bypass is enabled again. */
    private static volatile boolean nativeUnavailable;
    private static final int MAX_INSTANT_EXITS = 3;

    static final class Decision {
        final Proxy proxy;
        final long expires;
        /** True when nothing opened the site: it is left alone for a growing time (see [dead]). */
        boolean dead;

        Decision(Proxy proxy, long ttl) {
            this.proxy = proxy;
            this.expires = System.currentTimeMillis() + ttl;
        }
    }

    private DpiBypass() {
    }

    public static void clearCache() {
        CACHE.clear();
        // an answer asked for before the change of network must not be put back after it
        DOH_GENERATION++;
        DOH_CACHE.clear();
        DOH_MISS.clear();
        DOH_PENDING.clear();
    }

    /** The way the app reaches [host] now, in words for the settings screen (decides it first if it was not decided yet). */
    public static String route(String host) {
        try {
            Decision d = decide(host.toLowerCase());
            if (d.dead) {
                return "не открывается ни одним способом";
            }
            if (d.proxy == null) {
                return "напрямую";
            }
            int port = ((InetSocketAddress) d.proxy.address()).getPort();
            if (port == CONNECT_PORT) {
                return "через ByeDPI";
            }
            if (isOurConnectPort(port)) {
                return "через ByeDPI (свой способ для сайта)";
            }
            return "через прокси LazyMedia";
        } catch (Throwable e) {
            return "способ не определён";
        }
    }

    /** Forgets the decision and the dead mark of [host]: the next request decides again (the "check sources" button). */
    public static void forget(String host) {
        String key = host.toLowerCase();
        // a working way is kept (no new probe, the answer time stays honest); only a "dead" decision is thrown away
        Decision known = CACHE.get(key);
        if (known == null || known.dead) {
            CACHE.remove(key);
        }
        if (DEAD.remove(key) != null) {
            saveDead();
        }
    }

    /**
     * Decides the way to the hosts one by one in the background, after a pause (the network is up by then): the first card
     * does not wait for the probe of its site. A site that does not open in this warm-up is not marked dead: that mark is
     * for real requests, a slow start of the network must not make it.
     */
    public static void warmLater(final String[] hosts, final long delayMs) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(delayMs);
                    for (String host : hosts) {
                        if (host == null || host.length() == 0 || isLocal(host)) {
                            continue;
                        }
                        String key = host.toLowerCase();
                        Decision d = decide(key);
                        if (d.dead) {
                            forget(key);
                        }
                        Thread.sleep(300);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** Called once from Application.onCreate or when enabled in settings; never throws. */
    public static synchronized void start(String nativeLibraryDir) {
        if (started) {
            // enabling the bypass again after the ABI guard must give the native path another try
            nativeUnavailable = false;
            exitsWithoutPortChange = 0;
            ensureProcess();
            return;
        }
        try {
            libDir = nativeLibraryDir;
            loadHostStrategies();
            loadDead();
            boolean hasLocalBin = new File(libDir, "libciadpi.so").canExecute();
            started = true;
            if (hasLocalBin || externalSocksHost != null) {
                // a busy standard port is traded for a free one before anything binds it: the reason goes to the log only
                rotateFront(-1, CONNECT_PORT, true);
                ensureProcess();
            } else {
                log("libciadpi.so not found, using app proxy fallback only");
            }
            ProxySelector.setDefault(new Selector(ProxySelector.getDefault()));
            log("started");
            if (hasLocalBin) {
                POOL.execute(new Runnable() {
                    @Override
                    public void run() {
                        tune(false);
                    }
                });
            }
        } catch (Throwable e) {
            log("start failed: " + e);
        }
    }

    /** One short line for the error screen: what the bypass is doing about [host] (for finding why a site does not open). */
    public static String status(String host) {
        if (!enabled) {
            return "обход выключен";
        }
        StringBuilder s = new StringBuilder("обход: ");
        s.append(started ? "запущен" : "не запущен");
        Process p = process;
        boolean alive = false;
        if (p != null) {
            try {
                p.exitValue();
            } catch (IllegalThreadStateException running) {
                alive = true;
            }
        }
        s.append(", ciadpi ").append(alive ? "работает" : "не работает").append(", приём ").append(commonIndex);
        Decision d = CACHE.get(host);
        if (d != null) {
            s.append(", ").append(host).append(": ").append(d.dead ? "пауза" : d.proxy == null ? "напрямую" : "через обход");
        }
        return s.toString();
    }

    /** Picks the strategy again (settings button "find a bypass"). */
    public static void retune() {
        // the user asked for another strategy: the ABI guard must not keep ciadpi down after it
        nativeUnavailable = false;
        exitsWithoutPortChange = 0;
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                tune(true);
            }
        });
    }

    private static int savedStrategy() {
        java.io.FileInputStream in = null;
        try {
            File f = strategyFile;
            if (f == null || !f.exists()) {
                return -1;
            }
            in = new java.io.FileInputStream(f);
            byte[] data = new byte[(int) f.length()];
            int read = in.read(data);
            int i = Integer.parseInt(new String(data, 0, Math.max(read, 0)).trim());
            return i >= 0 && i < STRATEGIES.length ? i : -1;
        } catch (Throwable e) {
            return -1;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void saveStrategy(int index) {
        try {
            File f = strategyFile;
            if (f != null) {
                java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                out.write(String.valueOf(index).getBytes());
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void restartWith(String[] next) {
        strategy = next;
        if (process != null) {
            process.destroy();
            process = null;
        }
        lastStart = 0;
        ensureProcess();
    }

    /** Tries the strategies one by one against a blocked site and keeps the first that gets through. */
    private static void tune(boolean force) {
        if (externalSocksHost != null || !started) {
            return;
        }
        if (force) {
            HOST_STRATEGY.clear();
            saveHostStrategies();
            DEAD.clear();
            saveDead();
        }
        if (!force) {
            int saved = savedStrategy();
            if (saved >= 0) {
                strategy = STRATEGIES[saved];
                commonIndex = saved;
                restartWith(strategy);
                log("strategy " + saved + " restored");
                return;
            }
        }
        // only the hosts that are really blocked here judge a strategy: an open host would pass any of them
        List<String> blockedHosts = new ArrayList<String>();
        for (String host : TEST_HOSTS) {
            if (handshake(host, null, DIRECT_TIMEOUT_MS) == V_BLOCKED) {
                blockedHosts.add(host);
            }
        }
        if (blockedHosts.isEmpty()) {
            log("no blocking seen, keeping the default strategy");
            return;
        }
        for (int i = 0; i < STRATEGIES.length; i++) {
            restartWith(STRATEGIES[i]);
            for (String host : blockedHosts) {
                if (handshake(host, new InetSocketAddress(HOST, CONNECT_PORT), DPI_TIMEOUT_MS) == V_OK) {
                    log("strategy " + i + " works against " + host);
                    commonIndex = i;
                    saveStrategy(i);
                    CACHE.clear();
                    return;
                }
            }
            log("strategy " + i + " did not help");
        }
        restartWith(STRATEGIES[0]);
        CACHE.clear();
        log("no strategy helped, the app proxy remains the fallback");
    }

    private static void log(String message) {
        System.err.println(TAG + message);
    }

    /**
     * A port that can be bound on [preferred]; a busy one (another app with a bypass of its own) is traded for a free
     * port. Package-private for the unit test.
     */
    static int freePort(int preferred, String what) {
        try {
            ServerSocket probe = new ServerSocket(preferred, 1, InetAddress.getByName(HOST));
            probe.close();
            return preferred;
        } catch (IOException busy) {
            try {
                ServerSocket any = new ServerSocket(0);
                int port = any.getLocalPort();
                any.close();
                log(what + " port " + preferred + " busy, using " + port);
                return port;
            } catch (IOException noPort) {
                log(what + " no free port, keeping " + preferred);
                return preferred;
            }
        }
    }

    /** First bindable port in the lane of [index] (base + index + k * STRATEGIES.length); the base one when all are busy. */
    private static int freePortInLane(int base, int index, String what) {
        for (int lane = 0; lane < EXTRA_PORT_SPAN / STRATEGIES.length; lane++) {
            int port = base + index + lane * STRATEGIES.length;
            try {
                ServerSocket probe = new ServerSocket(port, 1, InetAddress.getByName(HOST));
                probe.close();
                if (lane > 0) {
                    log(what + " port " + (base + index) + " busy, using " + port);
                }
                return port;
            } catch (IOException busy) {
                // the next lane
            }
        }
        // every port of the lane is busy (other bypasses on the standard numbers): trade for an ephemeral one, as [freePort] does
        try {
            ServerSocket any = new ServerSocket(0);
            int port = any.getLocalPort();
            any.close();
            log(what + " ports busy, using " + port);
            return port;
        } catch (IOException noPort) {
            log(what + " no free port, keeping " + (base + index));
            return base + index;
        }
    }

    /**
     * True when [port] is a local CONNECT front of this bypass: the common one, an extra strategy, or one retired by a
     * port trade (a cached decision or a tunnel in flight may still name it).
     */
    static boolean isOurConnectPort(int port) {
        if (port <= 0) {
            return false;
        }
        if (port == CONNECT_PORT || OWN_PORTS.contains(port)) {
            return true;
        }
        for (int extra : EXTRA_CONNECT_PORTS) {
            if (extra != 0 && extra == port) {
                return true;
            }
        }
        return false;
    }

    /** Remembers a CONNECT port this bypass starts serving on, so [isOurConnectPort] knows it (and its retired numbers). */
    private static synchronized void rememberPort(int port) {
        if (port > 0) {
            OWN_PORTS.add(port);
        }
    }

    private static synchronized boolean ensureProcess() {
        if (externalSocksHost != null) {
            return true;
        }
        if (libDir == null || !new File(libDir, "libciadpi.so").canExecute()) {
            return false;
        }
        if (nativeUnavailable) {
            return false;
        }
        try {
            if (process != null) {
                try {
                    process.exitValue();
                } catch (IllegalThreadStateException alive) {
                    if (frontSocket(-1) == null) {
                        // the accept loop died by IOException (not a rotation): bring the front up again on the same
                        // socks port, ciadpi is still listening on it
                        rotateFront(-1, CONNECT_PORT, false);
                    }
                    return true;
                }
            }
            if (System.currentTimeMillis() - lastStart < 30000) {
                return false;
            }
            lastStart = System.currentTimeMillis();
            List<String> cmd = new ArrayList<String>();
            cmd.add(new File(libDir, "libciadpi.so").getPath());
            cmd.add("-i");
            cmd.add(HOST);
            cmd.add("-p");
            cmd.add(String.valueOf(SOCKS_PORT));
            Collections.addAll(cmd, strategy);
            process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final InputStream out = process.getInputStream();
            POOL.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        byte[] buf = new byte[512];
                        while (out.read(buf) >= 0) {
                            // drain so the child never blocks on a full pipe
                        }
                    } catch (IOException ignored) {
                    }
                }
            });
            Thread.sleep(300);
            try {
                int previousSocks = SOCKS_PORT;
                int previousConnect = CONNECT_PORT;
                log("ciadpi exited at once with " + process.exitValue());
                // a busy port (another bypass took it) or one lost in the race: trade the pair and serve it again before the
                // next try; the rotation closes the old front, or the retry would start ciadpi behind a stale listener
                rotateFront(-1, CONNECT_PORT, true);
                boolean traded = SOCKS_PORT != previousSocks || CONNECT_PORT != previousConnect;
                if (traded) {
                    // the port was really in use: the native path itself is not at fault
                    exitsWithoutPortChange = 0;
                } else if (++exitsWithoutPortChange >= MAX_INSTANT_EXITS) {
                    // free ports and the same exit every time: the bundled binary cannot run on this ABI; one line, no respawn loop
                    nativeUnavailable = true;
                    log("native bypass does not run on this ABI, using the app proxy fallback only");
                }
                return false;
            } catch (IllegalThreadStateException running) {
                exitsWithoutPortChange = 0;
                log("ciadpi running");
            }
            return true;
        } catch (Throwable e) {
            log("ciadpi start failed: " + e);
            return false;
        }
    }

    private static boolean isLocal(String host) {
        if (host.equals("localhost") || host.indexOf(':') >= 0 || host.endsWith(".local")) {
            return true;
        }
        if (Character.isDigit(host.charAt(host.length() - 1))) {
            return true; // IPv4 literal: nothing to probe by name (LAN, TorrServer, CDN ip)
        }
        return false;
    }

    private static final class Selector extends ProxySelector {
        private final ProxySelector previous;

        Selector(ProxySelector previous) {
            this.previous = previous;
        }

        @Override
        public List<Proxy> select(URI uri) {
            try {
                String host = uri.getHost();
                int port = uri.getPort();
                if (enabled && "https".equalsIgnoreCase(uri.getScheme()) && host != null && !isLocal(host)
                        && (port == -1 || port == 443)) {
                    Proxy p = decide(host.toLowerCase()).proxy;
                    return p == null ? DIRECT : Collections.singletonList(p);
                }
            } catch (Throwable e) {
                log("select failed: " + e);
            }
            return previous != null ? previous.select(uri) : DIRECT;
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            String host = uri.getHost() == null ? null : uri.getHost().toLowerCase();
            boolean ours = false;
            if (host != null && sa instanceof InetSocketAddress) {
                int port = ((InetSocketAddress) sa).getPort();
                if (port == 443) {
                    // a direct connection failed: the address the system DNS gave may be gone (a stub), so the next
                    // request picks the way anew; a "dead" pause is kept, that pause is what it is for
                    ours = true;
                    Decision decided = CACHE.get(host);
                    if (decided != null && !decided.dead) {
                        CACHE.remove(host, decided);
                        DOH_CACHE.remove(host);
                    }
                }
                if (isOurConnectPort(port) || port == APP_PROXY_PORT) {
                    ours = true;
                    CACHE.remove(host);
                    // the resolved address is dropped too: posters and lists must not go to it after it failed
                    DOH_CACHE.remove(host);
                    DOH_MISS.remove(host);
                }
            }
            if (!ours && previous != null) {
                previous.connectFailed(uri, sa, ioe);
            }
        }
    }

    static Decision decide(final String host) throws Exception {
        Decision cached = CACHE.get(host);
        if (cached != null && cached.expires > System.currentTimeMillis()) {
            if (usableDecision(cached)) {
                return cached;
            }
            // the front this decision names is gone: probe again instead of sending requests into nothing
            CACHE.remove(host, cached);
        }
        FutureTask<Decision> task = new FutureTask<Decision>(new Callable<Decision>() {
            @Override
            public Decision call() {
                Decision d = probe(host);
                if (!d.dead && DEAD.remove(host) != null) {
                    saveDead();
                }
                CACHE.put(host, d);
                log(host + " -> " + (d.proxy == null ? "direct" : String.valueOf(d.proxy.address())));
                return d;
            }
        });
        FutureTask<Decision> existing = PENDING.putIfAbsent(host, task);
        if (existing == null) {
            try {
                task.run();
            } finally {
                PENDING.remove(host);
            }
            return task.get();
        }
        return existing.get();
    }

    /** Test seam: keeps a decision the way [probe] does, so the port check in [decide] is checked without a network. */
    static void cacheDecision(String host, Decision d) {
        CACHE.put(host, d);
    }

    /**
     * A cached decision is good only while the front it names is still ours: one that points to a port this bypass never
     * served would send requests into nothing (for example a decision left from before a port trade).
     */
    private static boolean usableDecision(Decision d) {
        if (d.dead || d.proxy == null) {
            return true;
        }
        SocketAddress address = d.proxy.address();
        if (!(address instanceof InetSocketAddress)) {
            return true;
        }
        int port = ((InetSocketAddress) address).getPort();
        return port == APP_PROXY_PORT || isOurConnectPort(port);
    }

    private static Decision probe(String host) {
        // the address of a blocked-by-DNS name is asked over https before the probes: their short windows must be spent
        // on the connection, not on a lookup
        ensureResolved(host);
        int direct = handshake(host, null, DIRECT_TIMEOUT_MS);
        log(host + " direct handshake: " + direct);
        if (direct != V_BLOCKED) {
            return new Decision(null, TTL_DIRECT_MS);
        }
        // the strategy that opened this site last time goes first
        Integer own = HOST_STRATEGY.get(host);
        if (own != null && own != commonIndex && startExtra(own)) {
            Proxy via = extraProxy(own);
            int dpi = handshake(host, (InetSocketAddress) via.address(), DPI_TIMEOUT_MS);
            log(host + " own strategy " + own + ": " + dpi);
            if (dpi == V_OK) {
                return new Decision(via, TTL_DPI_MS);
            }
            HOST_STRATEGY.remove(host);
            saveHostStrategies();
        }
        boolean common = ensureProcess();
        if (common) {
            int dpi = handshake(host, new InetSocketAddress(HOST, CONNECT_PORT), DPI_TIMEOUT_MS);
            log(host + " direct blocked, via dpi: " + dpi);
            if (dpi == V_OK) {
                return new Decision(VIA_DPI, TTL_DPI_MS);
            }
        }
        // the common strategy did not open it: the other strategies and the app proxy are tried at the same time;
        // a strategy that works is kept for this site and wins over the proxy
        FutureTask<Integer> appTask = null;
        if (host.contains("rutor") ? appProxyTorrentsAllowed : appProxyAllowed) {
            final String target = host;
            appTask = new FutureTask<Integer>(new Callable<Integer>() {
                @Override
                public Integer call() {
                    return handshake(target, appProxy(), DPI_TIMEOUT_MS);
                }
            });
            POOL.execute(appTask);
        }
        boolean strategiesTried = common && externalSocksHost == null;
        if (strategiesTried) {
            int found = tryOtherStrategies(host);
            if (found >= 0) {
                saveHostStrategies();
                return new Decision(extraProxy(found), TTL_DPI_MS);
            }
        }
        if (appTask != null) {
            int app = V_OTHER;
            try {
                app = appTask.get();
            } catch (Exception ignored) {
            }
            log(host + " via app proxy: " + app);
            if (app == V_OK) {
                return new Decision(new Proxy(Proxy.Type.HTTP, appProxy()), TTL_DPI_MS);
            }
        }
        // nothing worked: with something actually tried the site counts as dead and is left alone for a growing time
        return (strategiesTried || appTask != null) ? dead(host) : new Decision(null, TTL_FAILED_MS);
    }

    // how long a site that no way opens is left alone: 2 minutes (a network hiccup is forgiven quickly), then 10 minutes,
    // an hour, 6 hours, a day (then a day again)
    private static final long[] DEAD_PAUSES_MS = {2 * 60 * 1000L, 10 * 60 * 1000L, 60 * 60 * 1000L, 6 * 60 * 60 * 1000L, 24 * 60 * 60 * 1000L};
    private static final ConcurrentHashMap<String, long[]> DEAD = new ConcurrentHashMap<String, long[]>();

    private static long deadPause(long count) {
        return DEAD_PAUSES_MS[(int) Math.min(Math.max(count - 1, 0), DEAD_PAUSES_MS.length - 1)];
    }

    private static Decision dead(String host) {
        long[] old = DEAD.get(host);
        long count = old == null ? 1 : old[0] + 1;
        DEAD.put(host, new long[]{count, System.currentTimeMillis()});
        saveDead();
        log(host + " does not open any way, left alone for " + deadPause(count) / 60000L + " min");
        Decision d = new Decision(null, deadPause(count));
        d.dead = true;
        return d;
    }

    private static File deadFile() {
        File f = strategyFile;
        return f == null ? null : new File(f.getParentFile(), "dpi_dead");
    }

    private static synchronized void saveDead() {
        try {
            File f = deadFile();
            if (f == null) {
                return;
            }
            StringBuilder text = new StringBuilder();
            for (java.util.Map.Entry<String, long[]> e : DEAD.entrySet()) {
                text.append(e.getKey()).append('=').append(e.getValue()[0]).append('|').append(e.getValue()[1]).append('\n');
            }
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            out.write(text.toString().getBytes());
            out.close();
        } catch (Throwable ignored) {
        }
    }

    /** Sites found dead before the restart stay left alone for the rest of their pause: no probing of them again at start. */
    private static void loadDead() {
        try {
            File f = deadFile();
            if (f == null || !f.exists()) {
                return;
            }
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.FileReader(f));
            try {
                String line;
                while ((line = in.readLine()) != null) {
                    int eq = line.indexOf('=');
                    int bar = line.indexOf('|');
                    if (eq > 0 && bar > eq) {
                        long count = Long.parseLong(line.substring(eq + 1, bar).trim());
                        long time = Long.parseLong(line.substring(bar + 1).trim());
                        String host = line.substring(0, eq).trim();
                        DEAD.put(host, new long[]{count, time});
                        long left = deadPause(count) - (System.currentTimeMillis() - time);
                        if (left > 0) {
                            Decision d = new Decision(null, left);
                            d.dead = true;
                            CACHE.put(host, d);
                        }
                    }
                }
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Proxy extraProxy(int index) {
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(HOST, EXTRA_CONNECT_PORTS[index]));
    }

    /** Starts the ciadpi of strategy [index] on its own ports (once); false when it cannot run. */
    private static synchronized boolean startExtra(int index) {
        if (libDir == null || index < 0 || index >= STRATEGIES.length) {
            return false;
        }
        try {
            Process p = EXTRA[index];
            if (p != null) {
                try {
                    p.exitValue();
                } catch (IllegalThreadStateException alive) {
                    if (frontSocket(index) == null) {
                        // the accept loop died by IOException (not a rotation): bring the front up again on the same
                        // socks port, this ciadpi is still listening on it
                        rotateFront(index, EXTRA_CONNECT_PORTS[index], false);
                    }
                    return true;
                }
            }
            if (EXTRA_SOCKS_PORTS[index] == 0 || frontSocket(index) == null) {
                // the front is served before ciadpi starts, together with the socks port it will tunnel to: the socks
                // port is picked in the lane of the strategy (a busy one is traded quietly) and a dead accept loop is
                // brought back here too; a rotation in between must not leave a loop on a number ciadpi no longer uses
                rotateFront(index, EXTRA_CONNECT_PORTS[index], false);
            }
            List<String> cmd = new ArrayList<String>();
            cmd.add(new File(libDir, "libciadpi.so").getPath());
            cmd.add("-i");
            cmd.add(HOST);
            cmd.add("-p");
            cmd.add(String.valueOf(EXTRA_SOCKS_PORTS[index]));
            Collections.addAll(cmd, STRATEGIES[index]);
            final Process started = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            EXTRA[index] = started;
            final InputStream out = started.getInputStream();
            POOL.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        byte[] buf = new byte[512];
                        while (out.read(buf) >= 0) {
                            // drain so the child never blocks on a full pipe
                        }
                    } catch (IOException ignored) {
                    }
                }
            });
            Thread.sleep(300);
            try {
                started.exitValue();
                log("extra ciadpi " + index + " exited at once");
                // the ports of the strategy are picked again on the retry; the old front must release its number now,
                // or the next bind on that number would fail
                closeFront(index);
                EXTRA_SOCKS_PORTS[index] = 0;
                EXTRA_CONNECT_PORTS[index] = 0;
                return false;
            } catch (IllegalThreadStateException running) {
                return true;
            }
        } catch (Throwable e) {
            log("extra ciadpi start failed: " + e);
            return false;
        }
    }

    /** An extra ciadpi nobody uses is stopped, so only the working strategies stay running. */
    private static synchronized void stopExtraIfUnused(int index) {
        if (HOST_STRATEGY.containsValue(index)) {
            return;
        }
        Process p = EXTRA[index];
        if (p != null) {
            p.destroy();
            EXTRA[index] = null;
        }
    }

    /** Tries every strategy except the common one against the site at the same time; returns the first that works or -1. */
    private static int tryOtherStrategies(final String host) {
        List<Callable<Integer>> jobs = new ArrayList<Callable<Integer>>();
        for (int i = 0; i < STRATEGIES.length; i++) {
            if (i == commonIndex) {
                continue;
            }
            final int index = i;
            jobs.add(new Callable<Integer>() {
                @Override
                public Integer call() throws Exception {
                    if (!startExtra(index)) {
                        throw new IOException("no ciadpi");
                    }
                    int r = handshake(host, (InetSocketAddress) extraProxy(index).address(), EXTRA_PROBE_MS);
                    if (r != V_OK) {
                        throw new IOException("blocked " + r);
                    }
                    return index;
                }
            });
        }
        int found = -1;
        try {
            found = POOL.invokeAny(jobs, EXTRA_PROBE_MS + 2000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable e) {
            log(host + " no other strategy helped");
        }
        if (found >= 0) {
            HOST_STRATEGY.put(host, found);
            log(host + " opened by strategy " + found);
        }
        for (int i = 0; i < STRATEGIES.length; i++) {
            if (i != found) {
                stopExtraIfUnused(i);
            }
        }
        return found;
    }

    private static File hostsFile() {
        File f = strategyFile;
        return f == null ? null : new File(f.getParentFile(), "dpi_hosts");
    }

    private static void loadHostStrategies() {
        try {
            File f = hostsFile();
            if (f == null || !f.exists()) {
                return;
            }
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.FileReader(f));
            try {
                String line;
                while ((line = in.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        int index = Integer.parseInt(line.substring(eq + 1).trim());
                        if (index >= 0 && index < STRATEGIES.length) {
                            HOST_STRATEGY.put(line.substring(0, eq).trim(), index);
                        }
                    }
                }
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void saveHostStrategies() {
        try {
            File f = hostsFile();
            if (f == null) {
                return;
            }
            StringBuilder text = new StringBuilder();
            for (java.util.Map.Entry<String, Integer> e : HOST_STRATEGY.entrySet()) {
                text.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            out.write(text.toString().getBytes());
            out.close();
        } catch (Throwable ignored) {
        }
    }

    private static boolean usable(InetAddress a) {
        return a instanceof Inet4Address && !a.isAnyLocalAddress() && !a.isLoopbackAddress()
                && !a.isSiteLocalAddress() && !a.isLinkLocalAddress();
    }

    /** System DNS only, given 3 seconds; null when the name is not resolved or points to a stub address. */
    private static InetAddress resolveSystem(final String host) {
        FutureTask<InetAddress> task = new FutureTask<InetAddress>(new Callable<InetAddress>() {
            @Override
            public InetAddress call() throws Exception {
                for (InetAddress a : InetAddress.getAllByName(host)) {
                    if (usable(a)) {
                        return a;
                    }
                }
                return null;
            }
        });
        POOL.execute(task);
        try {
            return task.get(3, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            task.cancel(true);
            return null;
        }
    }

    private static final ConcurrentHashMap<String, DohAnswer> DOH_CACHE = new ConcurrentHashMap<String, DohAnswer>();
    private static final ConcurrentHashMap<String, Long> DOH_MISS = new ConcurrentHashMap<String, Long>();
    private static final ConcurrentHashMap<String, FutureTask<InetAddress>> DOH_PENDING =
            new ConcurrentHashMap<String, FutureTask<InetAddress>>();
    /** Bumped when the answers are thrown away, so a lookup started before that does not put its stale answer back. */
    private static volatile int DOH_GENERATION = 0;
    private static final String[] DOH_ENDPOINTS = {
            "https://dns.nextdns.io/dns-query?name=", "https://1.1.1.1/dns-query?name=", "https://8.8.8.8/resolve?name="};
    // CloudFront hands out short-lived addresses, so an answer is not kept forever; a network change clears it all
    private static final long DOH_TTL_MS = 10 * 60 * 1000L;
    // the resolvers are asked at once, but a probe must not lose more than this to a lookup
    private static final long DOH_WAIT_MS = 5000;
    // a name no resolver gives an address for is left alone for a while, so a hopeless host does not flood the resolvers
    private static final long DOH_MISS_MS = 30 * 1000L;

    private static final class DohAnswer {
        final InetAddress address;
        final long expires;

        DohAnswer(InetAddress address, long ttl) {
            this.address = address;
            this.expires = System.currentTimeMillis() + ttl;
        }
    }

    /** System DNS first; when it fails or lies, ask a public resolver over HTTPS (JSON API). */
    private static InetAddress resolve(String host) {
        InetAddress system = resolveSystem(host);
        if (system != null) {
            return system;
        }
        return resolveHttps(host);
    }

    /**
     * A name whose system answer is a stub (127.0.0.1) is looked up over https before any timed probe: the tunnel then
     * finds the address at once instead of losing the whole probe to a slow lookup. A warm answer or a fresh failure is
     * taken as it is: the probe asks several times and every ask must not wait for the system DNS again.
     */
    private static void ensureResolved(String host) {
        if (isLocal(host)) {
            return;
        }
        DohAnswer known = DOH_CACHE.get(host);
        if (known != null && known.expires > System.currentTimeMillis()) {
            return;
        }
        Long miss = DOH_MISS.get(host);
        if (miss != null && System.currentTimeMillis() - miss < DOH_MISS_MS) {
            return;
        }
        if (resolveSystem(host) != null) {
            return;
        }
        resolveHttps(host);
    }

    /** The address by DoH, one lookup per name even when several tunnels wait for it at the same time. */
    private static InetAddress resolveHttps(final String host) {
        DohAnswer known = DOH_CACHE.get(host);
        if (known != null) {
            if (known.expires > System.currentTimeMillis()) {
                return known.address;
            }
            DOH_CACHE.remove(host, known);
        }
        Long miss = DOH_MISS.get(host);
        if (miss != null && System.currentTimeMillis() - miss < DOH_MISS_MS) {
            return null;
        }
        final int generation = DOH_GENERATION;
        FutureTask<InetAddress> task = new FutureTask<InetAddress>(new Callable<InetAddress>() {
            @Override
            public InetAddress call() {
                InetAddress found;
                try {
                    found = askResolvers(host);
                } catch (java.util.concurrent.TimeoutException slow) {
                    // a slow network is not a dead name: no negative mark, the next ask tries again
                    log(host + " no answer over https in " + DOH_WAIT_MS + " ms");
                    return null;
                } catch (Exception e) {
                    log(host + " no address over https: " + e);
                    found = null;
                }
                if (found != null) {
                    if (generation == DOH_GENERATION) {
                        DOH_CACHE.put(host, new DohAnswer(found, DOH_TTL_MS));
                        DOH_MISS.remove(host);
                    }
                } else if (generation == DOH_GENERATION) {
                    DOH_MISS.put(host, System.currentTimeMillis());
                }
                return found;
            }
        });
        FutureTask<InetAddress> existing = DOH_PENDING.putIfAbsent(host, task);
        if (existing == null) {
            try {
                task.run();
            } finally {
                DOH_PENDING.remove(host, task);
            }
            existing = task;
        }
        try {
            return existing.get(DOH_WAIT_MS + 2000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** All resolvers are asked at once: on a slow network the second answer must not wait for the first to time out. */
    private static InetAddress askResolvers(final String host) throws Exception {
        List<Callable<InetAddress>> jobs = new ArrayList<Callable<InetAddress>>();
        for (final String endpoint : DOH_ENDPOINTS) {
            jobs.add(new Callable<InetAddress>() {
                @Override
                public InetAddress call() throws Exception {
                    try {
                        InetAddress address = askResolver(endpoint, host);
                        if (address == null) {
                            throw new IOException("no address in the answer");
                        }
                        return address;
                    } catch (Exception e) {
                        log(host + " doh failed (" + endpoint + "): " + e);
                        throw e;
                    }
                }
            });
        }
        return POOL.invokeAny(jobs, DOH_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /** One JSON answer of a public resolver; null when the answer carries no usable IPv4. */
    private static InetAddress askResolver(String endpoint, String host) throws IOException {
        long started = System.currentTimeMillis();
        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                new java.net.URL(endpoint + host + "&type=A").openConnection(Proxy.NO_PROXY);
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestProperty("Accept", "application/dns-json");
            InputStream in = c.getInputStream();
            try {
                byte[] buf = new byte[2048];
                for (int n; (n = in.read(buf)) > 0; ) {
                    body.write(buf, 0, n);
                }
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        } finally {
            c.disconnect();
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"type\":1,[^}]*?\"data\":\"([0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+)\"").matcher(body.toString("UTF-8"));
        while (m.find()) {
            InetAddress a = InetAddress.getByName(m.group(1));
            if (usable(a)) {
                log(host + " resolved over https: " + a.getHostAddress() + " by " + endpoint + " in "
                        + (System.currentTimeMillis() - started) + " ms");
                return a;
            }
        }
        log(host + " answer from " + endpoint + " has no address (" + body.size() + " bytes, "
                + (System.currentTimeMillis() - started) + " ms)");
        return null;
    }

    private static final int V_OK = 0, V_BLOCKED = 1, V_OTHER = 2;

    /** Path of the catalog request, set by the app (it holds the key); empty keeps the plain "/" probe for that host. */
    public static volatile String apiProbePath = "";
    // a poster of a well-known title: stable and large enough (about 90 KB) to see a cut after the first kilobytes
    private static final String POSTER_PROBE_PATH = "/t/p/w500/pB8BM7pdSp6B6Ih7QZ4DrQ3PmJK.jpg";
    // only used when the answer has neither a length nor chunk framing: a cut after the first kilobytes must still be seen
    private static final int PROBE_MIN_BYTES = 20000;

    /**
     * Whether the probe read the whole answer. A declared length settles it; a chunked answer (TMDB sends one, about 18 KB,
     * with no length) is complete only when the terminating zero chunk is there, otherwise a fixed minimum would take a
     * full but smaller catalog answer for a cut and mark a working host dead. The minimum stays the last fallback.
     * Package-private for the unit test.
     */
    static boolean probeAnswerComplete(byte[] got, int headEnd, long declared, boolean chunked) {
        long body = headEnd > 0 ? got.length - headEnd : 0;
        if (declared >= 0) {
            return declared > 0 && body >= declared;
        }
        if (chunked) {
            int n = got.length;
            return n >= 5 && got[n - 5] == '0' && got[n - 4] == '\r' && got[n - 3] == '\n'
                    && got[n - 2] == '\r' && got[n - 1] == '\n';
        }
        return got.length >= PROBE_MIN_BYTES;
    }

    private static String probePath(String host) {
        if (host.equals("image.tmdb.org")) {
            return POSTER_PROBE_PATH;
        }
        if (host.equals("api.themoviedb.org") && apiProbePath.startsWith("/")) {
            return apiProbePath;
        }
        return "/";
    }

    /**
     * OK: server answered the TLS hello and actually started sending data. BLOCKED: silence or reset, either
     * during the handshake or right after it — some networks let TLS through but throttle the data transfer
     * itself (seen on video CDNs), which looks identical to an app waiting forever for a stream to start.
     * OTHER: dns/refused, not a DPI symptom.
     */
    private static int handshake(String host, InetSocketAddress connectProxy, int timeoutMs) {
        Socket raw = new Socket();
        try {
            raw.setSoTimeout(timeoutMs);
            if (connectProxy == null) {
                InetAddress address = resolveSystem(host);
                if (address == null) {
                    return V_BLOCKED; // the name does not resolve, or resolves to a stub: DNS is being blocked
                }
                raw.connect(new InetSocketAddress(address, 443), timeoutMs);
            } else {
                // the local front-end resolves the name itself (over https when the system DNS is a stub): the address
                // must be there before the connect, or the probe window runs out on the lookup
                int proxyPort = connectProxy.getPort();
                if (isOurConnectPort(proxyPort)) {
                    ensureResolved(host);
                }
                raw.connect(connectProxy, 2000);
                OutputStream out = raw.getOutputStream();
                out.write(("CONNECT " + host + ":443 HTTP/1.1\r\nHost: " + host + ":443\r\n\r\n").getBytes("US-ASCII"));
                out.flush();
                String status = readHead(raw.getInputStream());
                if (!status.startsWith("HTTP/1.1 200") && !status.startsWith("HTTP/1.0 200")) {
                    return V_OTHER;
                }
            }
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, host, 443, true);
            ssl.setSoTimeout(timeoutMs);
            ssl.startHandshake();
            OutputStream req = ssl.getOutputStream();
            // a browser-like request: some sites close a bare one at once, which would look like a block
            String probe = probePath(host);
            req.write(("GET " + probe + " HTTP/1.1\r\nHost: " + host + "\r\nUser-Agent: Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120 Safari/537.36\r\nAccept: */*\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
            req.flush();
            InputStream in = ssl.getInputStream();
            if (probe.equals("/")) {
                return in.read() < 0 ? V_BLOCKED : V_OK;
            }
            // a real resource of the app: some networks let the start through and cut or throttle the rest,
            // so the answer must come in full (a stall ends in a timeout and counts as blocked)
            byte[] buf = new byte[4096];
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            for (int n; (n = in.read(buf)) > 0; ) {
                all.write(buf, 0, n);
            }
            // the answer is complete when the body is as long as the server said: the size of a changing list
            // (the catalog shrinks and grows daily) is not a stable bar, a fixed minimum is only the fallback
            byte[] got = all.toByteArray();
            int total = got.length;
            int headEnd = -1;
            for (int i = 3; i < total && headEnd < 0; i++) {
                if (got[i] == '\n' && got[i - 1] == '\r' && got[i - 2] == '\n' && got[i - 3] == '\r') {
                    headEnd = i + 1;
                }
            }
            long declared = -1;
            boolean chunked = false;
            if (headEnd > 0) {
                String head = new String(got, 0, headEnd, "ISO-8859-1");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?im)^content-length:\\s*(\\d+)").matcher(head);
                if (m.find()) {
                    declared = Long.parseLong(m.group(1));
                }
                chunked = java.util.regex.Pattern.compile("(?im)^transfer-encoding:\\s*chunked").matcher(head).find();
            }
            long body = headEnd > 0 ? total - headEnd : 0;
            boolean complete = probeAnswerComplete(got, headEnd, declared, chunked);
            if (!complete) {
                log(host + " probe incomplete: body " + body + " of " + declared + " (total " + total + ") via " + connectProxy);
            }
            return complete ? V_OK : V_BLOCKED;
        } catch (SSLException e) {
            log(host + " ssl: " + e);
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof GeneralSecurityException) {
                    return V_OK; // answered, certificate is a separate matter
                }
            }
            return V_BLOCKED;
        } catch (SocketTimeoutException e) {
            log(host + " probe timeout via " + connectProxy + ": " + e.getMessage());
            return V_BLOCKED;
        } catch (SocketException e) {
            log(host + " probe socket error via " + connectProxy + ": " + e);
            String m = String.valueOf(e.getMessage()).toLowerCase();
            // a refusal straight from the provider looks like this too; only the direct way is judged so
            // (a refusing local proxy is not a block)
            boolean refused = connectProxy == null && m.contains("refused");
            return refused || m.contains("reset") || m.contains("closed") || m.contains("broken pipe")
                    ? V_BLOCKED : V_OTHER;
        } catch (IOException e) {
            return V_OTHER;
        } finally {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Reads up to the blank line ending an HTTP head; returns the first line. */
    private static String readHead(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        while (head.length() < 4096) {
            int b = in.read();
            if (b < 0) {
                break;
            }
            head.append((char) b);
            int n = head.length();
            if (n >= 4 && head.charAt(n - 1) == '\n' && head.charAt(n - 2) == '\r'
                    && head.charAt(n - 3) == '\n' && head.charAt(n - 4) == '\r') {
                break;
            }
        }
        int eol = head.indexOf("\r\n");
        return eol < 0 ? head.toString() : head.substring(0, eol);
    }

    /** Listener of [slot] (-1 is the common front), null when it is not serving; package-private for the unit test. */
    static ServerSocket frontSocket(int slot) {
        return slot < 0 ? FRONT_SOCKET : EXTRA_SOCKETS[slot];
    }

    /** Forgets the listener of [slot] only when it is still the expected one: an accept loop must not clear a newer one. */
    private static synchronized void closeFront(int slot, ServerSocket expected) {
        if (expected == null) {
            return;
        }
        if (slot < 0) {
            if (FRONT_SOCKET != expected) {
                return;
            }
            FRONT_SOCKET = null;
        } else {
            ServerSocket[] sockets = EXTRA_SOCKETS;
            if (sockets[slot] != expected) {
                return;
            }
            ServerSocket[] next = sockets.clone();
            next[slot] = null;
            EXTRA_SOCKETS = next;
        }
        closeQuietly(expected);
    }

    /** Closes the listener of [slot]; safe to repeat (a rotation and a dead accept loop may both call it). */
    private static synchronized void closeFront(int slot) {
        closeFront(slot, frontSocket(slot));
    }

    private static synchronized void storeFront(int slot, ServerSocket server) {
        if (slot < 0) {
            FRONT_SOCKET = server;
        } else {
            ServerSocket[] next = EXTRA_SOCKETS.clone();
            next[slot] = server;
            EXTRA_SOCKETS = next;
        }
    }

    /**
     * The one place where a front and its socks port are traded: [slot] is an extra strategy index, -1 is the common
     * front. The old listener is closed before its number is probed (a dead loop must not hold the next bind), the
     * numbers are picked quietly ([freePort]/[freePortInLane]) and the front is served again only when a number really
     * changed or the old loop is gone. The old socks port is read before the pick: a live accept loop tunnels to the
     * number it was started with, so a traded one must bring a new loop. [tradeSocks] asks for a fresh common socks
     * port (ciadpi is down or about to start, another bypass may hold the number); a running ciadpi keeps its own.
     * Package-private for the unit test.
     */
    static synchronized int rotateFront(int slot, int preferredPort, boolean tradeSocks) {
        int oldPort = slot < 0 ? CONNECT_PORT : EXTRA_CONNECT_PORTS[slot];
        int oldSocks = slot < 0 ? SOCKS_PORT : EXTRA_SOCKS_PORTS[slot];
        int socksPort = oldSocks;
        if (slot < 0) {
            if (tradeSocks) {
                socksPort = freePort(oldSocks, "socks");
            }
        } else if (socksPort == 0) {
            // the socks port of a strategy is picked once in its lane and then kept until that ciadpi is given up
            socksPort = freePortInLane(EXTRA_SOCKS_BASE, slot, "extra socks " + slot);
        }
        ServerSocket old = frontSocket(slot);
        boolean alive = old != null && !old.isClosed();
        int picked = oldPort;
        if (!alive || preferredPort != oldPort) {
            // our own healthy front would read as busy: probe only when its number is not ours or the front is gone
            closeFront(slot);
            picked = slot < 0
                    ? freePort(preferredPort, "connect")
                    : freePortInLane(EXTRA_CONNECT_BASE, slot, "extra connect " + slot);
        }
        if (slot < 0) {
            CONNECT_PORT = picked;
            SOCKS_PORT = socksPort;
            VIA_DPI = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(HOST, picked));
        } else {
            EXTRA_CONNECT_PORTS[slot] = picked;
            EXTRA_SOCKS_PORTS[slot] = socksPort;
        }
        rememberPort(picked);
        if (!alive || picked != oldPort || socksPort != oldSocks) {
            closeFront(slot);
            ServerSocket server = openFront(picked);
            if (server != null) {
                storeFront(slot, server);
                startAccept(slot, server, socksPort);
            }
        }
        return picked;
    }

    private static ServerSocket openFront(int port) {
        try {
            return new ServerSocket(port, 50, InetAddress.getByName(HOST));
        } catch (IOException e) {
            // a number lost in the race is traded by the next rotation; the caller keeps that in mind
            log("connect front on " + port + " not bound: " + e);
            return null;
        }
    }

    private static void startAccept(final int slot, final ServerSocket server, final int socksPort) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                serveConnect(slot, server, socksPort);
            }
        });
    }

    /**
     * Local HTTP CONNECT front-end: resolves names with the system DNS (ciadpi cannot on Android). A close from
     * [rotateFront] ends the loop by IOException, which is expected; the slot is cleared so the next rotation can come up.
     */
    private static void serveConnect(final int slot, final ServerSocket server, final int socksPort) {
        try {
            while (true) {
                final Socket client = server.accept();
                POOL.execute(new Runnable() {
                    @Override
                    public void run() {
                        tunnel(client, socksPort);
                    }
                });
            }
        } catch (IOException e) {
            closeFront(slot, server);
            log("connect server stopped: " + e);
        }
    }

    private static void tunnel(final Socket client, int socksPort) {
        Socket upstream = null;
        try {
            client.setSoTimeout(15000);
            String line = readHead(client.getInputStream());
            String[] parts = line.split(" ");
            if (parts.length < 2 || !parts[0].equals("CONNECT")) {
                client.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".getBytes("US-ASCII"));
                return;
            }
            int colon = parts[1].lastIndexOf(':');
            String host = parts[1].substring(0, colon);
            int port = Integer.parseInt(parts[1].substring(colon + 1));
            InetAddress target = resolve(host);
            if (target == null) {
                throw new IOException("no IPv4 for " + host);
            }
            upstream = new Socket(new Proxy(Proxy.Type.SOCKS, externalSocksHost != null
                    ? new InetSocketAddress(externalSocksHost, externalSocksPort) : new InetSocketAddress(HOST, socksPort)));
            upstream.connect(new InetSocketAddress(target, port), 8000);
            client.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes("US-ASCII"));
            client.getOutputStream().flush();
            client.setSoTimeout(0);
            final Socket up = upstream;
            POOL.execute(new Runnable() {
                @Override
                public void run() {
                    pipe(up, client);
                }
            });
            pipe(client, upstream);
            return;
        } catch (Exception e) {
            try {
                client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\n\r\n".getBytes("US-ASCII"));
            } catch (IOException ignored) {
            }
        }
        closeQuietly(client);
        closeQuietly(upstream);
    }

    private static void pipe(Socket from, Socket to) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(ServerSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
