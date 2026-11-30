package dev.viasauerbraten.enet;

import dev.viasauerbraten.enet.EnetList.Node;
import dev.viasauerbraten.enet.EnetProtocol.Command;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.viasauerbraten.enet.EnetProtocol.*;

/**
 * Faithful single-peer ENet 1.3 client (port of enet 1.3.18 protocol.c / peer.c / host.c as
 * bundled with Sauerbraten: no checksum, no compression).
 *
 * <p>Implements the connect handshake (CONNECT / VERIFY_CONNECT / ACK with session ids and
 * connectID), reliable / unreliable / unsequenced sends on N channels with per channel sequence
 * numbers, acknowledgements (with the sentTime echo used for RTT), retransmission with RTT based
 * timeouts and exponential back-off, PING keep-alive, packet throttling, fragmentation for
 * sending and receiving, per channel receive ordering for reliable and unreliable packets,
 * graceful disconnect and timeout detection.
 *
 * <p>All protocol state lives on a dedicated I/O thread (one per client). Public methods are
 * thread-safe: they enqueue operations which the I/O thread executes in order. Listener callbacks
 * are invoked on the I/O thread.
 */
public final class EnetClient implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(EnetClient.class);
    private static final AtomicInteger THREAD_IDS = new AtomicInteger();

    /** Callbacks; invoked on the ENet I/O thread. */
    public interface Listener {
        /** Connection established (VERIFY_CONNECT received). */
        void onConnect();

        /** A sequenced (reliable or unreliable) packet arrived on {@code channel}. */
        void onReceive(int channel, byte[] data);

        /** An unsequenced packet arrived (Sauerbraten clients ignore those). */
        default void onReceiveUnsequenced(int channel, byte[] data) {}

        /** The connection ended or could not be established. Called exactly once. */
        void onDisconnect(DisconnectReason reason);
    }

    public enum Cause { CONNECT_FAILED, REMOTE, TIMEOUT, LOCAL, ERROR }

    /**
     * @param cause what ended the connection
     * @param data  the 32 bit ENet disconnect data (Sauerbraten DISC_* reason) if sent by the remote
     */
    public record DisconnectReason(Cause cause, int data) {}

    public enum State {
        DISCONNECTED, CONNECTING, ACKNOWLEDGING_CONNECT, CONNECTION_PENDING, CONNECTION_SUCCEEDED,
        CONNECTED, DISCONNECT_LATER, DISCONNECTING, ACKNOWLEDGING_DISCONNECT, ZOMBIE
    }

    // ------------------------------------------------------------------ internal structures

    static final class Packet {
        final byte[] data;
        final int flags;
        Packet(byte[] data, int flags) { this.data = data; this.flags = flags; }
    }

    static final class OutgoingCommand extends Node {
        Command command;
        int reliableSequenceNumber, unreliableSequenceNumber;
        int sentTime, roundTripTimeout, queueTime;
        int fragmentOffset, fragmentLength;
        int sendAttempts;
        Packet packet;
    }

    static final class IncomingCommand extends Node {
        int reliableSequenceNumber, unreliableSequenceNumber;
        Command command;
        int fragmentCount, fragmentsRemaining;
        int[] fragments;
        Packet packet;
    }

    static final class Acknowledgement extends Node {
        int sentTime;
        Command command;
    }

    static final class Channel {
        int outgoingReliableSequenceNumber, outgoingUnreliableSequenceNumber;
        int usedReliableWindows;
        final int[] reliableWindows = new int[PEER_RELIABLE_WINDOWS];
        int incomingReliableSequenceNumber, incomingUnreliableSequenceNumber;
        final EnetList incomingReliableCommands = new EnetList();
        final EnetList incomingUnreliableCommands = new EnetList();
    }

    private static final int EVENT_NONE = 0, EVENT_CONNECT = 1, EVENT_DISCONNECT = 2, EVENT_RECEIVE = 3;

    private static final class Event {
        int type;
        int data;
        int channelID;
        Packet packet;
        void reset() { type = EVENT_NONE; data = 0; channelID = 0; packet = null; }
    }

    private static final IncomingCommand DUMMY_COMMAND = new IncomingCommand();

    private static final int STATE_DISCONNECTED = 0, STATE_CONNECTING = 1, STATE_ACKNOWLEDGING_CONNECT = 2,
            STATE_CONNECTION_PENDING = 3, STATE_CONNECTION_SUCCEEDED = 4, STATE_CONNECTED = 5,
            STATE_DISCONNECT_LATER = 6, STATE_DISCONNECTING = 7, STATE_ACKNOWLEDGING_DISCONNECT = 8, STATE_ZOMBIE = 9;

    private static final int PEER_FLAG_NEEDS_DISPATCH = 1, PEER_FLAG_CONTINUE_SENDING = 2;

    // ------------------------------------------------------------------ host state

    private final Listener listener;
    private DatagramChannel socket;
    private Selector selector;
    private Thread thread;
    private volatile boolean running;
    private final ConcurrentLinkedQueue<Runnable> ops = new ConcurrentLinkedQueue<>();
    private final long timeBase = System.nanoTime();
    private final ByteBuffer receiveBuffer = ByteBuffer.allocateDirect(MAXIMUM_MTU).order(ByteOrder.BIG_ENDIAN);
    private final ByteBuffer sendBuffer = ByteBuffer.allocate(MAXIMUM_MTU * 2).order(ByteOrder.BIG_ENDIAN);
    private final Event event = new Event();

    private int serviceTime;
    private int totalQueued;
    private int headerFlags, commandCount, bufferCount, packetSize;
    private int mtu = HOST_DEFAULT_MTU;
    private int randomSeed;
    private int bandwidthThrottleEpoch;
    private boolean recalculateBandwidthLimits;
    private final int incomingBandwidthHost = 0, outgoingBandwidthHost = 0;
    private int connectedPeers, bandwidthLimitedPeers;
    private final int maximumPacketSize = HOST_DEFAULT_MAXIMUM_PACKET_SIZE;
    private final int maximumWaitingData = HOST_DEFAULT_MAXIMUM_WAITING_DATA;
    private long totalSentData, totalReceivedData;

    // ------------------------------------------------------------------ peer state (single peer, incomingPeerID 0)

    private InetSocketAddress address;
    private final int incomingPeerID = 0;
    private int outgoingPeerID = MAXIMUM_PEER_ID;
    private int connectID;
    private int outgoingSessionID = 0xFF, incomingSessionID = 0xFF;
    private int state = STATE_DISCONNECTED;
    private Channel[] channels;
    private int channelCount;
    private int incomingBandwidth, outgoingBandwidth;
    private int incomingBandwidthThrottleEpoch, outgoingBandwidthThrottleEpoch;
    private int incomingDataTotal, outgoingDataTotal;
    private int lastSendTime, lastReceiveTime, nextTimeout, earliestTimeout;
    private int packetLossEpoch, packetsSent, packetsLost, packetLoss, packetLossVariance;
    private int packetThrottle, packetThrottleLimit, packetThrottleCounter, packetThrottleEpoch;
    private int packetThrottleAcceleration, packetThrottleDeceleration, packetThrottleInterval;
    private int pingInterval, timeoutLimit, timeoutMinimum, timeoutMaximum;
    private int lastRoundTripTime, lowestRoundTripTime, lastRoundTripTimeVariance, highestRoundTripTimeVariance;
    private int roundTripTime, roundTripTimeVariance;
    private int peerMtu;
    private int windowSize;
    private int reliableDataInTransit;
    private int outgoingReliableSequenceNumber;
    private final EnetList acknowledgements = new EnetList();
    private final EnetList sentReliableCommands = new EnetList();
    private final EnetList outgoingCommands = new EnetList();
    private final EnetList outgoingSendReliableCommands = new EnetList();
    private final EnetList dispatchedCommands = new EnetList();
    private int flags;
    private int incomingUnsequencedGroup, outgoingUnsequencedGroup;
    private final int[] unsequencedWindow = new int[PEER_UNSEQUENCED_WINDOW_SIZE / 32];
    private int eventData;
    private int totalWaitingData;

    // ------------------------------------------------------------------ wrapper state

    private volatile State publicState = State.DISCONNECTED;
    private volatile int publicRtt = PEER_DEFAULT_ROUND_TRIP_TIME;
    private boolean disconnectNotified;
    private Cause pendingCause = Cause.REMOTE;
    private long connectDeadline = Long.MAX_VALUE;
    private long localDisconnectDeadline = Long.MAX_VALUE;
    private int connectTimeoutMs = 10_000;
    private int disconnectTimeoutMs = 3_000;
    private final List<Timer> timers = new ArrayList<>();
    private boolean flushRequested;

    private static final class Timer {
        final Runnable task;
        final int period;
        long next;
        Timer(Runnable task, int period, long next) { this.task = task; this.period = period; this.next = next; }
    }

    public EnetClient(Listener listener) {
        this.listener = listener;
        this.randomSeed = ThreadLocalRandom.current().nextInt();
        resetPeer();
    }

    // ================================================================== public API

    /** Like Sauerbraten: give up the connection attempt after this many ms (default 10000). */
    public void setConnectTimeout(int ms) { this.connectTimeoutMs = ms; }

    /** Max time to wait for the DISCONNECT acknowledgement in {@link #disconnect(int)} (default 3000). */
    public void setDisconnectTimeout(int ms) { this.disconnectTimeoutMs = ms; }

    /**
     * Opens the socket, queues the CONNECT command and starts the I/O thread.
     *
     * @param channelCount number of channels to request (Sauerbraten: 3)
     * @param data         32 bit connect data (Sauerbraten: 0)
     */
    public synchronized void connect(InetSocketAddress remote, int channelCount, int data) throws IOException {
        if (thread != null) throw new IllegalStateException("EnetClient is single-use");
        if (remote.isUnresolved()) throw new IOException("unresolved address " + remote);
        socket = DatagramChannel.open();
        socket.setOption(StandardSocketOptions.SO_RCVBUF, 256 * 1024);
        socket.setOption(StandardSocketOptions.SO_SNDBUF, 256 * 1024);
        socket.configureBlocking(false);
        socket.bind(null);
        selector = Selector.open();
        socket.register(selector, SelectionKey.OP_READ);
        running = true;
        ops.add(() -> {
            hostConnect(remote, channelCount, data);
            connectDeadline = nowMillis() + connectTimeoutMs;
            hostFlush();
        });
        thread = new Thread(this::run, "enet-" + THREAD_IDS.incrementAndGet());
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Queues a packet (copy of {@code data}) on {@code channel}. Flags: {@link EnetProtocol#PACKET_FLAG_RELIABLE},
     * {@link EnetProtocol#PACKET_FLAG_UNSEQUENCED}, {@link EnetProtocol#PACKET_FLAG_UNRELIABLE_FRAGMENT} or 0
     * for unreliable sequenced. The packet is put on the wire at the next service/flush.
     */
    public void send(int channel, byte[] data, int packetFlags) {
        byte[] copy = data.clone();
        ops.add(() -> {
            if (peerSend(channel, new Packet(copy, packetFlags)) < 0)
                LOG.debug("enet send on channel {} dropped (state {})", channel, State.values()[state]);
        });
    }

    /** Sends queued packets as soon as possible (enet_host_flush). */
    public void flush() {
        ops.add(() -> flushRequested = true);
        wakeup();
    }

    /** {@link #send} followed by {@link #flush}. */
    public void sendNow(int channel, byte[] data, int packetFlags) {
        send(channel, data, packetFlags);
        flush();
    }

    /** enet_peer_throttle_configure. */
    public void throttleConfigure(int interval, int acceleration, int deceleration) {
        ops.add(() -> peerThrottleConfigure(interval, acceleration, deceleration));
    }

    /**
     * Graceful disconnect (enet_peer_disconnect + flush). {@link Listener#onDisconnect} fires when the
     * remote acknowledges, or after the disconnect timeout.
     */
    public void disconnect(int data) {
        ops.add(() -> {
            if (state == STATE_DISCONNECTED || disconnectNotified) return;
            pendingCause = Cause.LOCAL;
            boolean wasConnected = state == STATE_CONNECTED || state == STATE_DISCONNECT_LATER;
            peerDisconnect(data);
            hostFlush();
            if (!wasConnected || state == STATE_DISCONNECTED) {
                resetPeer();
                notifyListenerDisconnect(new DisconnectReason(Cause.LOCAL, data));
            } else {
                localDisconnectDeadline = nowMillis() + disconnectTimeoutMs;
            }
        });
        wakeup();
    }

    /** enet_peer_disconnect_now: sends an unsequenced DISCONNECT once and resets immediately. */
    public void disconnectNow(int data) {
        ops.add(() -> {
            if (disconnectNotified) return;
            peerDisconnectNow(data);
            notifyListenerDisconnect(new DisconnectReason(Cause.LOCAL, data));
        });
        wakeup();
    }

    /**
     * Runs {@code task} on the I/O thread every {@code periodMs} ms while the client is alive.
     * Useful to drive protocol tickers without extra threads.
     */
    public void scheduleRepeating(Runnable task, int periodMs) {
        ops.add(() -> timers.add(new Timer(task, periodMs, nowMillis() + periodMs)));
        wakeup();
    }

    /** Executes {@code task} on the I/O thread. */
    public void execute(Runnable task) {
        ops.add(task);
        wakeup();
    }

    public boolean isIoThread() { return Thread.currentThread() == thread; }

    public State state() { return publicState; }

    /** Mean round trip time in ms as computed by ENet. */
    public int roundTripTime() { return publicRtt; }

    public InetSocketAddress remoteAddress() { return address; }

    /** Stops the I/O thread and closes the socket without notifying the peer. */
    @Override
    public void close() {
        running = false;
        wakeup();
        Thread t = thread;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        closeSocket();
    }

    // ================================================================== I/O thread

    private void wakeup() {
        Selector s = selector;
        if (s != null) s.wakeup();
    }

    private void closeSocket() {
        try { if (selector != null) selector.close(); } catch (IOException ignored) { }
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
    }

    private long nowMillis() { return (System.nanoTime() - timeBase) / 1_000_000L; }

    /** enet_time_get: milliseconds, uint32 wrapping; starts at 1 so that 0 means "unset". */
    private int timeGet() { return (int) (nowMillis() + 1); }

    private void run() {
        boolean hadEvent = false;
        try {
            while (running) {
                Runnable op;
                while ((op = ops.poll()) != null) {
                    try { op.run(); } catch (RuntimeException e) { LOG.error("enet op failed", e); }
                }
                if (flushRequested) {
                    flushRequested = false;
                    hostFlush();
                }
                long now = nowMillis();
                runTimers(now);
                checkWrapperTimeouts(now);
                if (!running) break;
                if (disconnectNotified && state == STATE_DISCONNECTED) break;

                int timeout;
                if (hadEvent || !ops.isEmpty()) timeout = 0;
                else {
                    long t = 10;
                    for (Timer tm : timers) t = Math.min(t, Math.max(0, tm.next - now));
                    timeout = (int) t;
                }
                int r = hostService(event, timeout);
                hadEvent = r > 0;
                if (r > 0) handleEvent();
            }
        } catch (IOException e) {
            LOG.warn("enet I/O error: {}", e.toString());
            if (!disconnectNotified) {
                resetPeer();
                notifyListenerDisconnect(new DisconnectReason(Cause.ERROR, 0));
            }
        } catch (RuntimeException e) {
            LOG.error("enet I/O thread crashed", e);
            if (!disconnectNotified) {
                resetPeer();
                notifyListenerDisconnect(new DisconnectReason(Cause.ERROR, 0));
            }
        } finally {
            running = false;
            closeSocket();
        }
    }

    private void runTimers(long now) {
        for (int i = 0; i < timers.size(); i++) {
            Timer t = timers.get(i);
            if (now >= t.next) {
                t.next = Math.max(t.next + t.period, now - t.period);
                if (t.next <= now) t.next = now + t.period;
                try { t.task.run(); } catch (RuntimeException e) { LOG.error("enet timer task failed", e); }
            }
        }
    }

    private void checkWrapperTimeouts(long now) {
        if (disconnectNotified) return;
        if (state == STATE_CONNECTING && now >= connectDeadline) {
            LOG.debug("enet connect attempt timed out");
            resetPeer();
            notifyListenerDisconnect(new DisconnectReason(Cause.CONNECT_FAILED, 0));
        } else if (now >= localDisconnectDeadline && state != STATE_DISCONNECTED) {
            LOG.debug("enet disconnect not acknowledged in time, resetting");
            resetPeer();
            notifyListenerDisconnect(new DisconnectReason(Cause.LOCAL, 0));
        }
    }

    private void handleEvent() {
        switch (event.type) {
            case EVENT_CONNECT -> {
                connectDeadline = Long.MAX_VALUE;
                try { listener.onConnect(); } catch (RuntimeException e) { LOG.error("onConnect failed", e); }
            }
            case EVENT_RECEIVE -> {
                Packet p = event.packet;
                try {
                    if ((p.flags & PACKET_FLAG_UNSEQUENCED) != 0) listener.onReceiveUnsequenced(event.channelID, p.data);
                    else listener.onReceive(event.channelID, p.data);
                } catch (RuntimeException e) { LOG.error("onReceive failed", e); }
            }
            case EVENT_DISCONNECT -> {
                Cause cause = pendingCause;
                notifyListenerDisconnect(new DisconnectReason(cause, event.data));
            }
            default -> { }
        }
        event.reset();
    }

    private void notifyListenerDisconnect(DisconnectReason reason) {
        if (disconnectNotified) return;
        disconnectNotified = true;
        publicState = State.DISCONNECTED;
        running = false;
        try { listener.onDisconnect(reason); } catch (RuntimeException e) { LOG.error("onDisconnect failed", e); }
    }

    private void setState(int s) {
        state = s;
        publicState = State.values()[s];
    }

    // ================================================================== host.c

    private int hostRandom() {
        // Mulberry32
        int n = (randomSeed += 0x6D2B79F5);
        n = (n ^ (n >>> 15)) * (n | 1);
        n ^= n + (n ^ (n >>> 7)) * (n | 61);
        return n ^ (n >>> 14);
    }

    private void hostConnect(InetSocketAddress remote, int count, int data) {
        if (count < MINIMUM_CHANNEL_COUNT) count = MINIMUM_CHANNEL_COUNT;
        else if (count > MAXIMUM_CHANNEL_COUNT) count = MAXIMUM_CHANNEL_COUNT;
        if (state != STATE_DISCONNECTED) return;
        channels = new Channel[count];
        for (int i = 0; i < count; i++) channels[i] = new Channel();
        channelCount = count;
        setState(STATE_CONNECTING);
        address = remote;
        connectID = hostRandom();
        peerMtu = mtu;
        if (outgoingBandwidthHost == 0) windowSize = MAXIMUM_WINDOW_SIZE;
        else windowSize = (outgoingBandwidthHost / PEER_WINDOW_SIZE_SCALE) * MINIMUM_WINDOW_SIZE;
        if (windowSize < MINIMUM_WINDOW_SIZE) windowSize = MINIMUM_WINDOW_SIZE;
        else if (windowSize > MAXIMUM_WINDOW_SIZE) windowSize = MAXIMUM_WINDOW_SIZE;

        Command command = new Command();
        command.command = COMMAND_CONNECT | COMMAND_FLAG_ACKNOWLEDGE;
        command.channelID = 0xFF;
        command.outgoingPeerID = incomingPeerID;
        command.incomingSessionID = incomingSessionID;
        command.outgoingSessionID = outgoingSessionID;
        command.mtu = peerMtu;
        command.windowSize = windowSize;
        command.channelCount = count;
        command.incomingBandwidth = incomingBandwidthHost;
        command.outgoingBandwidth = outgoingBandwidthHost;
        command.packetThrottleInterval = packetThrottleInterval;
        command.packetThrottleAcceleration = packetThrottleAcceleration;
        command.packetThrottleDeceleration = packetThrottleDeceleration;
        command.connectID = connectID;
        command.data = data;
        peerQueueOutgoingCommand(command, null, 0, 0);
    }

    private void hostFlush() {
        serviceTime = timeGet();
        try {
            sendOutgoingCommands(null, false);
        } catch (IOException e) {
            LOG.debug("enet flush failed: {}", e.toString());
        }
    }

    private void hostBandwidthThrottle() {
        int timeCurrent = timeGet();
        long elapsedTime = Integer.toUnsignedLong(timeCurrent - bandwidthThrottleEpoch);
        long peersRemaining = connectedPeers;
        long dataTotal = 0xFFFFFFFFL, bandwidth = 0xFFFFFFFFL, throttle, bandwidthLimit = 0;
        boolean needsAdjustment = bandwidthLimitedPeers > 0;
        boolean peerConnected = state == STATE_CONNECTED || state == STATE_DISCONNECT_LATER;

        if (elapsedTime < HOST_BANDWIDTH_THROTTLE_INTERVAL) return;
        bandwidthThrottleEpoch = timeCurrent;
        if (peersRemaining == 0) return;

        if (outgoingBandwidthHost != 0) {
            dataTotal = 0;
            bandwidth = (outgoingBandwidthHost * elapsedTime) / 1000;
            if (peerConnected) dataTotal += Integer.toUnsignedLong(outgoingDataTotal);
        }

        while (peersRemaining > 0 && needsAdjustment) {
            needsAdjustment = false;
            if (dataTotal <= bandwidth) throttle = PEER_PACKET_THROTTLE_SCALE;
            else throttle = (bandwidth * PEER_PACKET_THROTTLE_SCALE) / dataTotal;
            if (!peerConnected || incomingBandwidth == 0 || outgoingBandwidthThrottleEpoch == timeCurrent) continue;
            long peerBandwidth = (Integer.toUnsignedLong(incomingBandwidth) * elapsedTime) / 1000;
            long odt = Integer.toUnsignedLong(outgoingDataTotal);
            if ((throttle * odt) / PEER_PACKET_THROTTLE_SCALE <= peerBandwidth) continue;
            packetThrottleLimit = (int) ((peerBandwidth * PEER_PACKET_THROTTLE_SCALE) / Math.max(1, odt));
            if (packetThrottleLimit == 0) packetThrottleLimit = 1;
            if (packetThrottle > packetThrottleLimit) packetThrottle = packetThrottleLimit;
            outgoingBandwidthThrottleEpoch = timeCurrent;
            incomingDataTotal = 0;
            outgoingDataTotal = 0;
            needsAdjustment = true;
            --peersRemaining;
            bandwidth -= peerBandwidth;
            dataTotal -= peerBandwidth;
        }

        if (peersRemaining > 0) {
            if (dataTotal <= bandwidth) throttle = PEER_PACKET_THROTTLE_SCALE;
            else throttle = (bandwidth * PEER_PACKET_THROTTLE_SCALE) / dataTotal;
            if (peerConnected && outgoingBandwidthThrottleEpoch != timeCurrent) {
                packetThrottleLimit = (int) throttle;
                if (packetThrottle > packetThrottleLimit) packetThrottle = packetThrottleLimit;
                incomingDataTotal = 0;
                outgoingDataTotal = 0;
            }
        }

        if (recalculateBandwidthLimits) {
            recalculateBandwidthLimits = false;
            peersRemaining = connectedPeers;
            bandwidth = incomingBandwidthHost;
            needsAdjustment = true;
            if (bandwidth == 0) bandwidthLimit = 0;
            else {
                while (peersRemaining > 0 && needsAdjustment) {
                    needsAdjustment = false;
                    bandwidthLimit = bandwidth / peersRemaining;
                    if (!peerConnected || incomingBandwidthThrottleEpoch == timeCurrent) continue;
                    if (outgoingBandwidth != 0 && Integer.toUnsignedLong(outgoingBandwidth) >= bandwidthLimit) continue;
                    incomingBandwidthThrottleEpoch = timeCurrent;
                    needsAdjustment = true;
                    --peersRemaining;
                    bandwidth -= Integer.toUnsignedLong(outgoingBandwidth);
                }
            }
            if (peerConnected) {
                Command command = new Command();
                command.command = COMMAND_BANDWIDTH_LIMIT | COMMAND_FLAG_ACKNOWLEDGE;
                command.channelID = 0xFF;
                command.outgoingBandwidth = outgoingBandwidthHost;
                if (incomingBandwidthThrottleEpoch == timeCurrent) command.incomingBandwidth = outgoingBandwidth;
                else command.incomingBandwidth = (int) bandwidthLimit;
                peerQueueOutgoingCommand(command, null, 0, 0);
            }
        }
    }

    private int hostService(Event ev, int timeout) throws IOException {
        ev.reset();
        if (dispatchIncomingCommands(ev) == 1) return 1;

        serviceTime = timeGet();
        int deadline = serviceTime + timeout;
        boolean readable;
        do {
            if (timeDifference(serviceTime, bandwidthThrottleEpoch) >= HOST_BANDWIDTH_THROTTLE_INTERVAL)
                hostBandwidthThrottle();
            if (sendOutgoingCommands(ev, true) == 1) return 1;
            if (receiveIncomingCommands(ev) == 1) return 1;
            if (sendOutgoingCommands(ev, true) == 1) return 1;
            if (dispatchIncomingCommands(ev) == 1) return 1;
            if (timeGreaterEqual(serviceTime, deadline)) return 0;

            serviceTime = timeGet();
            if (timeGreaterEqual(serviceTime, deadline)) return 0;
            long wait = timeDifference(deadline, serviceTime);
            int n = selector.select(Math.max(1, wait));
            selector.selectedKeys().clear();
            readable = n > 0;
            if (!readable && !ops.isEmpty()) return 0; // woken up for queued operations
            serviceTime = timeGet();
        } while (readable);
        return 0;
    }

    // ================================================================== protocol.c: state handling

    private void changeState(int s) {
        if (s == STATE_CONNECTED || s == STATE_DISCONNECT_LATER) peerOnConnect();
        else peerOnDisconnect();
        setState(s);
    }

    private void dispatchState(int s) {
        changeState(s);
        if ((flags & PEER_FLAG_NEEDS_DISPATCH) == 0) flags |= PEER_FLAG_NEEDS_DISPATCH;
    }

    private void markNeedsDispatch() {
        flags |= PEER_FLAG_NEEDS_DISPATCH;
    }

    private int dispatchIncomingCommands(Event ev) {
        while ((flags & PEER_FLAG_NEEDS_DISPATCH) != 0) {
            flags &= ~PEER_FLAG_NEEDS_DISPATCH;
            switch (state) {
                case STATE_CONNECTION_PENDING, STATE_CONNECTION_SUCCEEDED -> {
                    changeState(STATE_CONNECTED);
                    ev.type = EVENT_CONNECT;
                    ev.data = eventData;
                    return 1;
                }
                case STATE_ZOMBIE -> {
                    recalculateBandwidthLimits = true;
                    ev.type = EVENT_DISCONNECT;
                    ev.data = eventData;
                    resetPeer();
                    return 1;
                }
                case STATE_CONNECTED -> {
                    if (dispatchedCommands.isEmpty()) continue;
                    IncomingCommand ic = (IncomingCommand) EnetList.remove(dispatchedCommands.begin());
                    ev.channelID = ic.command.channelID;
                    ev.packet = ic.packet;
                    totalWaitingData -= ic.packet.data.length;
                    ev.type = EVENT_RECEIVE;
                    if (!dispatchedCommands.isEmpty()) flags |= PEER_FLAG_NEEDS_DISPATCH;
                    return 1;
                }
                default -> { }
            }
        }
        return 0;
    }

    private void notifyConnect(Event ev) {
        recalculateBandwidthLimits = true;
        if (ev != null) {
            changeState(STATE_CONNECTED);
            ev.type = EVENT_CONNECT;
            ev.data = eventData;
        } else {
            dispatchState(state == STATE_CONNECTING ? STATE_CONNECTION_SUCCEEDED : STATE_CONNECTION_PENDING);
        }
    }

    private void notifyDisconnect(Event ev) {
        if (state >= STATE_CONNECTION_PENDING) recalculateBandwidthLimits = true;
        if (state != STATE_CONNECTING && state < STATE_CONNECTION_SUCCEEDED) {
            resetPeer();
        } else if (ev != null) {
            ev.type = EVENT_DISCONNECT;
            ev.data = 0;
            resetPeer();
        } else {
            eventData = 0;
            dispatchState(STATE_ZOMBIE);
        }
    }

    private void removeSentUnreliableCommands(EnetList sentUnreliableCommands) {
        if (sentUnreliableCommands.isEmpty()) return;
        do {
            EnetList.remove(sentUnreliableCommands.front());
        } while (!sentUnreliableCommands.isEmpty());
        if (state == STATE_DISCONNECT_LATER && !peerHasOutgoingCommands()) peerDisconnect(eventData);
    }

    private OutgoingCommand findSentReliableCommand(EnetList list, int reliableSequenceNumber, int channelID) {
        for (Node c = list.begin(); c != list.end(); c = EnetList.next(c)) {
            OutgoingCommand oc = (OutgoingCommand) c;
            if ((oc.command.command & COMMAND_FLAG_ACKNOWLEDGE) == 0) continue;
            if (oc.sendAttempts < 1) break;
            if (oc.reliableSequenceNumber == reliableSequenceNumber && oc.command.channelID == channelID) return oc;
        }
        return null;
    }

    private int removeSentReliableCommand(int reliableSequenceNumber, int channelID) {
        OutgoingCommand oc = null;
        boolean wasSent = true;
        Node c;
        for (c = sentReliableCommands.begin(); c != sentReliableCommands.end(); c = EnetList.next(c)) {
            oc = (OutgoingCommand) c;
            if (oc.reliableSequenceNumber == reliableSequenceNumber && oc.command.channelID == channelID) break;
        }
        if (c == sentReliableCommands.end()) {
            oc = findSentReliableCommand(outgoingCommands, reliableSequenceNumber, channelID);
            if (oc == null) oc = findSentReliableCommand(outgoingSendReliableCommands, reliableSequenceNumber, channelID);
            wasSent = false;
        }
        if (oc == null) return COMMAND_NONE;

        if (channelID < channelCount) {
            Channel channel = channels[channelID];
            int reliableWindow = reliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
            if (channel.reliableWindows[reliableWindow] > 0) {
                --channel.reliableWindows[reliableWindow];
                if (channel.reliableWindows[reliableWindow] == 0)
                    channel.usedReliableWindows &= ~(1 << reliableWindow);
            }
        }
        int commandNumber = oc.command.command & COMMAND_MASK;
        EnetList.remove(oc);
        if (oc.packet != null && wasSent) reliableDataInTransit -= oc.fragmentLength;

        if (sentReliableCommands.isEmpty()) return commandNumber;
        OutgoingCommand front = (OutgoingCommand) sentReliableCommands.front();
        nextTimeout = front.sentTime + front.roundTripTimeout;
        return commandNumber;
    }

    // ================================================================== protocol.c: incoming

    private int handleSendReliable(Command command, ByteBuffer buf, int dataStart, int receivedLength, int[] cursor) {
        if (command.channelID >= channelCount || (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER)) return -1;
        int dataLength = command.dataLength;
        cursor[0] += dataLength;
        if (dataLength > maximumPacketSize || cursor[0] > receivedLength) return -1;
        if (queueIncomingCommand(command, buf, dataStart, dataLength, PACKET_FLAG_RELIABLE, 0) == null) return -1;
        return 0;
    }

    private int handleSendUnsequenced(Command command, ByteBuffer buf, int dataStart, int receivedLength, int[] cursor) {
        if (command.channelID >= channelCount || (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER)) return -1;
        int dataLength = command.dataLength;
        cursor[0] += dataLength;
        if (dataLength > maximumPacketSize || cursor[0] > receivedLength) return -1;

        long unsequencedGroup = command.unreliableSequenceNumber;
        int index = (int) (unsequencedGroup % PEER_UNSEQUENCED_WINDOW_SIZE);
        if (unsequencedGroup < incomingUnsequencedGroup) unsequencedGroup += 0x10000;
        if (unsequencedGroup >= (long) incomingUnsequencedGroup + PEER_FREE_UNSEQUENCED_WINDOWS * PEER_UNSEQUENCED_WINDOW_SIZE)
            return 0;
        unsequencedGroup &= 0xFFFF;
        if (unsequencedGroup - index != incomingUnsequencedGroup) {
            incomingUnsequencedGroup = (int) (unsequencedGroup - index);
            java.util.Arrays.fill(unsequencedWindow, 0);
        } else if ((unsequencedWindow[index / 32] & (1 << (index % 32))) != 0) return 0;

        if (queueIncomingCommand(command, buf, dataStart, dataLength, PACKET_FLAG_UNSEQUENCED, 0) == null) return -1;
        unsequencedWindow[index / 32] |= 1 << (index % 32);
        return 0;
    }

    private int handleSendUnreliable(Command command, ByteBuffer buf, int dataStart, int receivedLength, int[] cursor) {
        if (command.channelID >= channelCount || (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER)) return -1;
        int dataLength = command.dataLength;
        cursor[0] += dataLength;
        if (dataLength > maximumPacketSize || cursor[0] > receivedLength) return -1;
        if (queueIncomingCommand(command, buf, dataStart, dataLength, 0, 0) == null) return -1;
        return 0;
    }

    private int handleSendFragment(Command command, ByteBuffer buf, int dataStart, int receivedLength, int[] cursor) {
        if (command.channelID >= channelCount || (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER)) return -1;
        int fragmentLength = command.dataLength;
        cursor[0] += fragmentLength;
        if (fragmentLength <= 0 || fragmentLength > maximumPacketSize || cursor[0] > receivedLength) return -1;

        Channel channel = channels[command.channelID];
        int startSequenceNumber = command.unreliableSequenceNumber; // sendFragment.startSequenceNumber
        int startWindow = startSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
        int currentWindow = channel.incomingReliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
        if (startSequenceNumber < channel.incomingReliableSequenceNumber) startWindow += PEER_RELIABLE_WINDOWS;
        if (startWindow < currentWindow || startWindow >= currentWindow + PEER_FREE_RELIABLE_WINDOWS - 1) return 0;

        long fragmentNumber = Integer.toUnsignedLong(command.fragmentNumber);
        long fragmentCount = Integer.toUnsignedLong(command.fragmentCount);
        long fragmentOffset = Integer.toUnsignedLong(command.fragmentOffset);
        long totalLength = Integer.toUnsignedLong(command.totalLength);
        if (fragmentCount > MAXIMUM_FRAGMENT_COUNT || fragmentNumber >= fragmentCount || totalLength > maximumPacketSize
                || totalLength < fragmentCount || fragmentOffset >= totalLength || fragmentLength > totalLength - fragmentOffset)
            return -1;

        IncomingCommand startCommand = null;
        for (Node c = EnetList.previous(channel.incomingReliableCommands.end());
             c != channel.incomingReliableCommands.end(); c = EnetList.previous(c)) {
            IncomingCommand ic = (IncomingCommand) c;
            if (startSequenceNumber >= channel.incomingReliableSequenceNumber) {
                if (ic.reliableSequenceNumber < channel.incomingReliableSequenceNumber) continue;
            } else if (ic.reliableSequenceNumber >= channel.incomingReliableSequenceNumber) break;
            if (ic.reliableSequenceNumber <= startSequenceNumber) {
                if (ic.reliableSequenceNumber < startSequenceNumber) break;
                if ((ic.command.command & COMMAND_MASK) != COMMAND_SEND_FRAGMENT
                        || totalLength != ic.packet.data.length || fragmentCount != ic.fragmentCount)
                    return -1;
                startCommand = ic;
                break;
            }
        }
        if (startCommand == null) {
            Command hostCommand = command.copy();
            hostCommand.reliableSequenceNumber = startSequenceNumber;
            startCommand = queueIncomingCommand(hostCommand, null, 0, (int) totalLength, PACKET_FLAG_RELIABLE, (int) fragmentCount);
            if (startCommand == null) return -1;
        }
        int fn = (int) fragmentNumber;
        if ((startCommand.fragments[fn / 32] & (1 << (fn % 32))) == 0) {
            --startCommand.fragmentsRemaining;
            startCommand.fragments[fn / 32] |= 1 << (fn % 32);
            if (fragmentOffset + fragmentLength > startCommand.packet.data.length)
                fragmentLength = (int) (startCommand.packet.data.length - fragmentOffset);
            buf.get(dataStart, startCommand.packet.data, (int) fragmentOffset, fragmentLength);
            if (startCommand.fragmentsRemaining <= 0) dispatchIncomingReliableCommands(channel, null);
        }
        return 0;
    }

    private int handleSendUnreliableFragment(Command command, ByteBuffer buf, int dataStart, int receivedLength, int[] cursor) {
        if (command.channelID >= channelCount || (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER)) return -1;
        int fragmentLength = command.dataLength;
        cursor[0] += fragmentLength;
        if (fragmentLength > maximumPacketSize || cursor[0] > receivedLength) return -1;

        Channel channel = channels[command.channelID];
        int reliableSequenceNumber = command.reliableSequenceNumber;
        int startSequenceNumber = command.unreliableSequenceNumber;
        int reliableWindow = reliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
        int currentWindow = channel.incomingReliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
        if (reliableSequenceNumber < channel.incomingReliableSequenceNumber) reliableWindow += PEER_RELIABLE_WINDOWS;
        if (reliableWindow < currentWindow || reliableWindow >= currentWindow + PEER_FREE_RELIABLE_WINDOWS - 1) return 0;
        if (reliableSequenceNumber == channel.incomingReliableSequenceNumber
                && startSequenceNumber <= channel.incomingUnreliableSequenceNumber) return 0;

        long fragmentNumber = Integer.toUnsignedLong(command.fragmentNumber);
        long fragmentCount = Integer.toUnsignedLong(command.fragmentCount);
        long fragmentOffset = Integer.toUnsignedLong(command.fragmentOffset);
        long totalLength = Integer.toUnsignedLong(command.totalLength);
        if (fragmentCount > MAXIMUM_FRAGMENT_COUNT || fragmentNumber >= fragmentCount || totalLength > maximumPacketSize
                || fragmentOffset >= totalLength || fragmentLength > totalLength - fragmentOffset)
            return -1;

        IncomingCommand startCommand = null;
        for (Node c = EnetList.previous(channel.incomingUnreliableCommands.end());
             c != channel.incomingUnreliableCommands.end(); c = EnetList.previous(c)) {
            IncomingCommand ic = (IncomingCommand) c;
            if (reliableSequenceNumber >= channel.incomingReliableSequenceNumber) {
                if (ic.reliableSequenceNumber < channel.incomingReliableSequenceNumber) continue;
            } else if (ic.reliableSequenceNumber >= channel.incomingReliableSequenceNumber) break;
            if (ic.reliableSequenceNumber < reliableSequenceNumber) break;
            if (ic.reliableSequenceNumber > reliableSequenceNumber) continue;
            if (ic.unreliableSequenceNumber <= startSequenceNumber) {
                if (ic.unreliableSequenceNumber < startSequenceNumber) break;
                if ((ic.command.command & COMMAND_MASK) != COMMAND_SEND_UNRELIABLE_FRAGMENT
                        || totalLength != ic.packet.data.length || fragmentCount != ic.fragmentCount)
                    return -1;
                startCommand = ic;
                break;
            }
        }
        if (startCommand == null) {
            startCommand = queueIncomingCommand(command, null, 0, (int) totalLength, PACKET_FLAG_UNRELIABLE_FRAGMENT, (int) fragmentCount);
            if (startCommand == null) return -1;
        }
        int fn = (int) fragmentNumber;
        if ((startCommand.fragments[fn / 32] & (1 << (fn % 32))) == 0) {
            --startCommand.fragmentsRemaining;
            startCommand.fragments[fn / 32] |= 1 << (fn % 32);
            if (fragmentOffset + fragmentLength > startCommand.packet.data.length)
                fragmentLength = (int) (startCommand.packet.data.length - fragmentOffset);
            buf.get(dataStart, startCommand.packet.data, (int) fragmentOffset, fragmentLength);
            if (startCommand.fragmentsRemaining <= 0) dispatchIncomingUnreliableCommands(channel, null);
        }
        return 0;
    }

    private int handlePing() {
        if (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER) return -1;
        return 0;
    }

    private int handleBandwidthLimit(Command command) {
        if (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER) return -1;
        if (incomingBandwidth != 0) --bandwidthLimitedPeers;
        incomingBandwidth = command.incomingBandwidth;
        outgoingBandwidth = command.outgoingBandwidth;
        if (incomingBandwidth != 0) ++bandwidthLimitedPeers;
        long ib = Integer.toUnsignedLong(incomingBandwidth), ob = outgoingBandwidthHost;
        long ws;
        if (ib == 0 && ob == 0) ws = MAXIMUM_WINDOW_SIZE;
        else if (ib == 0 || ob == 0) ws = (Math.max(ib, ob) / PEER_WINDOW_SIZE_SCALE) * MINIMUM_WINDOW_SIZE;
        else ws = (Math.min(ib, ob) / PEER_WINDOW_SIZE_SCALE) * MINIMUM_WINDOW_SIZE;
        if (ws < MINIMUM_WINDOW_SIZE) ws = MINIMUM_WINDOW_SIZE;
        else if (ws > MAXIMUM_WINDOW_SIZE) ws = MAXIMUM_WINDOW_SIZE;
        windowSize = (int) ws;
        return 0;
    }

    private int handleThrottleConfigure(Command command) {
        if (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER) return -1;
        packetThrottleInterval = command.packetThrottleInterval;
        packetThrottleAcceleration = command.packetThrottleAcceleration;
        packetThrottleDeceleration = command.packetThrottleDeceleration;
        return 0;
    }

    private int handleDisconnect(Command command) {
        if (state == STATE_DISCONNECTED || state == STATE_ZOMBIE || state == STATE_ACKNOWLEDGING_DISCONNECT) return 0;
        peerResetQueues();
        if (state == STATE_CONNECTION_SUCCEEDED || state == STATE_DISCONNECTING || state == STATE_CONNECTING)
            dispatchState(STATE_ZOMBIE);
        else if (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER) {
            if (state == STATE_CONNECTION_PENDING) recalculateBandwidthLimits = true;
            resetPeer();
        } else if ((command.command & COMMAND_FLAG_ACKNOWLEDGE) != 0)
            changeState(STATE_ACKNOWLEDGING_DISCONNECT);
        else
            dispatchState(STATE_ZOMBIE);
        if (state != STATE_DISCONNECTED) eventData = command.data;
        if (pendingCause != Cause.LOCAL) pendingCause = Cause.REMOTE;
        return 0;
    }

    private int handleAcknowledge(Event ev, Command command) {
        if (state == STATE_DISCONNECTED || state == STATE_ZOMBIE) return 0;

        int receivedSentTime = command.receivedSentTime;
        receivedSentTime |= serviceTime & 0xFFFF0000;
        if ((receivedSentTime & 0x8000) > (serviceTime & 0x8000)) receivedSentTime -= 0x10000;
        if (timeLess(serviceTime, receivedSentTime)) return 0;

        int rtt = (int) timeDifference(serviceTime, receivedSentTime);
        rtt = Math.max(rtt, 1);

        if (lastReceiveTime != 0) {
            peerThrottle(rtt);
            roundTripTimeVariance -= roundTripTimeVariance / 4;
            if (Integer.compareUnsigned(rtt, roundTripTime) >= 0) {
                int diff = rtt - roundTripTime;
                roundTripTimeVariance += diff / 4;
                roundTripTime += diff / 8;
            } else {
                int diff = roundTripTime - rtt;
                roundTripTimeVariance += diff / 4;
                roundTripTime -= diff / 8;
            }
        } else {
            roundTripTime = rtt;
            roundTripTimeVariance = (rtt + 1) / 2;
        }
        publicRtt = roundTripTime;
        if (roundTripTime < lowestRoundTripTime) lowestRoundTripTime = roundTripTime;
        if (roundTripTimeVariance > highestRoundTripTimeVariance) highestRoundTripTimeVariance = roundTripTimeVariance;

        if (packetThrottleEpoch == 0 || timeDifference(serviceTime, packetThrottleEpoch) >= Integer.toUnsignedLong(packetThrottleInterval)) {
            lastRoundTripTime = lowestRoundTripTime;
            lastRoundTripTimeVariance = Math.max(highestRoundTripTimeVariance, 1);
            lowestRoundTripTime = roundTripTime;
            highestRoundTripTimeVariance = roundTripTimeVariance;
            packetThrottleEpoch = serviceTime;
        }

        lastReceiveTime = serviceTime == 0 ? 1 : serviceTime;
        earliestTimeout = 0;

        int commandNumber = removeSentReliableCommand(command.receivedReliableSequenceNumber, command.channelID);

        switch (state) {
            case STATE_ACKNOWLEDGING_CONNECT -> {
                if (commandNumber != COMMAND_VERIFY_CONNECT) return -1;
                notifyConnect(ev);
            }
            case STATE_DISCONNECTING -> {
                if (commandNumber != COMMAND_DISCONNECT) return -1;
                notifyDisconnect(ev);
            }
            case STATE_DISCONNECT_LATER -> {
                if (!peerHasOutgoingCommands()) peerDisconnect(eventData);
            }
            default -> { }
        }
        return 0;
    }

    private int handleVerifyConnect(Event ev, Command command) {
        if (state != STATE_CONNECTING) return 0;
        int count = command.channelCount;
        if (count < MINIMUM_CHANNEL_COUNT || count > MAXIMUM_CHANNEL_COUNT
                || command.packetThrottleInterval != packetThrottleInterval
                || command.packetThrottleAcceleration != packetThrottleAcceleration
                || command.packetThrottleDeceleration != packetThrottleDeceleration
                || command.connectID != connectID) {
            eventData = 0;
            dispatchState(STATE_ZOMBIE);
            pendingCause = Cause.CONNECT_FAILED;
            return -1;
        }
        removeSentReliableCommand(1, 0xFF);
        if (count < channelCount) channelCount = count;
        outgoingPeerID = command.outgoingPeerID;
        incomingSessionID = command.incomingSessionID;
        outgoingSessionID = command.outgoingSessionID;

        int m = command.mtu;
        if (Integer.compareUnsigned(m, MINIMUM_MTU) < 0) m = MINIMUM_MTU;
        else if (Integer.compareUnsigned(m, MAXIMUM_MTU) > 0) m = MAXIMUM_MTU;
        if (m < peerMtu) peerMtu = m;

        int ws = command.windowSize;
        if (Integer.compareUnsigned(ws, MINIMUM_WINDOW_SIZE) < 0) ws = MINIMUM_WINDOW_SIZE;
        if (Integer.compareUnsigned(ws, MAXIMUM_WINDOW_SIZE) > 0) ws = MAXIMUM_WINDOW_SIZE;
        if (ws < windowSize) windowSize = ws;

        incomingBandwidth = command.incomingBandwidth;
        outgoingBandwidth = command.outgoingBandwidth;
        notifyConnect(ev);
        return 0;
    }

    /** enet_protocol_handle_incoming_commands for one received datagram (data in buf[0, len)). */
    private int handleIncomingCommands(ByteBuffer buf, int receivedLength, SocketAddress from, Event ev) {
        if (receivedLength < 2) return 0;
        int peerID = buf.getShort(0) & 0xFFFF;
        int sessionID = (peerID & HEADER_SESSION_MASK) >> HEADER_SESSION_SHIFT;
        int hflags = peerID & HEADER_FLAG_MASK;
        peerID &= ~(HEADER_FLAG_MASK | HEADER_SESSION_MASK);
        int headerSize = (hflags & HEADER_FLAG_SENT_TIME) != 0 ? HEADER_SIZE : 2;

        boolean havePeer;
        if (peerID == MAXIMUM_PEER_ID) havePeer = false;
        else if (peerID != incomingPeerID) return 0;
        else {
            if (state == STATE_DISCONNECTED || state == STATE_ZOMBIE || !from.equals(address)
                    || (outgoingPeerID < MAXIMUM_PEER_ID && sessionID != incomingSessionID))
                return 0;
            havePeer = true;
        }
        if ((hflags & HEADER_FLAG_COMPRESSED) != 0) return 0; // no compressor configured
        if (receivedLength < headerSize) return 0;
        if (havePeer) incomingDataTotal += receivedLength;

        int[] cursor = {headerSize};
        loop:
        while (cursor[0] < receivedLength) {
            int pos = cursor[0];
            if (pos + 4 > receivedLength) break;
            int commandNumber = buf.get(pos) & COMMAND_MASK;
            if (commandNumber >= COMMAND_COUNT) break;
            int commandSize = COMMAND_SIZES[commandNumber];
            if (commandSize == 0 || pos + commandSize > receivedLength) break;
            Command command = Command.read(buf.duplicate().order(ByteOrder.BIG_ENDIAN).position(pos));
            cursor[0] = pos + commandSize;
            if (!havePeer && commandNumber != COMMAND_CONNECT) break;

            int dataStart = cursor[0];
            int r = switch (commandNumber) {
                case COMMAND_ACKNOWLEDGE -> handleAcknowledge(ev, command);
                case COMMAND_CONNECT -> -1; // we never accept incoming connections
                case COMMAND_VERIFY_CONNECT -> handleVerifyConnect(ev, command);
                case COMMAND_DISCONNECT -> handleDisconnect(command);
                case COMMAND_PING -> handlePing();
                case COMMAND_SEND_RELIABLE -> handleSendReliable(command, buf, dataStart, receivedLength, cursor);
                case COMMAND_SEND_UNRELIABLE -> handleSendUnreliable(command, buf, dataStart, receivedLength, cursor);
                case COMMAND_SEND_UNSEQUENCED -> handleSendUnsequenced(command, buf, dataStart, receivedLength, cursor);
                case COMMAND_SEND_FRAGMENT -> handleSendFragment(command, buf, dataStart, receivedLength, cursor);
                case COMMAND_BANDWIDTH_LIMIT -> handleBandwidthLimit(command);
                case COMMAND_THROTTLE_CONFIGURE -> handleThrottleConfigure(command);
                case COMMAND_SEND_UNRELIABLE_FRAGMENT -> handleSendUnreliableFragment(command, buf, dataStart, receivedLength, cursor);
                default -> -1;
            };
            if (r != 0) break;

            if ((command.command & COMMAND_FLAG_ACKNOWLEDGE) != 0) {
                if ((hflags & HEADER_FLAG_SENT_TIME) == 0) break;
                int sentTime = buf.getShort(2) & 0xFFFF;
                switch (state) {
                    case STATE_DISCONNECTING, STATE_ACKNOWLEDGING_CONNECT, STATE_DISCONNECTED, STATE_ZOMBIE -> { }
                    case STATE_ACKNOWLEDGING_DISCONNECT -> {
                        if ((command.command & COMMAND_MASK) == COMMAND_DISCONNECT) peerQueueAcknowledgement(command, sentTime);
                    }
                    default -> peerQueueAcknowledgement(command, sentTime);
                }
            }
            if (state == STATE_DISCONNECTED) break loop;
        }
        return ev != null && ev.type != EVENT_NONE ? 1 : 0;
    }

    private int receiveIncomingCommands(Event ev) throws IOException {
        for (int packets = 0; packets < 256; ++packets) {
            receiveBuffer.clear();
            SocketAddress from;
            try {
                from = socket.receive(receiveBuffer);
            } catch (java.net.PortUnreachableException e) {
                continue;
            }
            if (from == null) return 0;
            int len = receiveBuffer.position();
            totalReceivedData += len;
            if (handleIncomingCommands(receiveBuffer, len, from, ev) == 1) return 1;
        }
        return 0;
    }

    // ================================================================== protocol.c: outgoing

    private void sendAcknowledgements() {
        Node c = acknowledgements.begin();
        while (c != acknowledgements.end()) {
            if (commandCount >= MAXIMUM_PACKET_COMMANDS || bufferCount >= BUFFER_MAXIMUM
                    || peerMtu - packetSize < COMMAND_SIZES[COMMAND_ACKNOWLEDGE]) {
                flags |= PEER_FLAG_CONTINUE_SENDING;
                break;
            }
            Acknowledgement ack = (Acknowledgement) c;
            c = EnetList.next(c);
            packetSize += COMMAND_SIZES[COMMAND_ACKNOWLEDGE];
            int reliableSequenceNumber = ack.command.reliableSequenceNumber;
            Command cmd = new Command();
            cmd.command = COMMAND_ACKNOWLEDGE;
            cmd.channelID = ack.command.channelID;
            cmd.reliableSequenceNumber = reliableSequenceNumber;
            cmd.receivedReliableSequenceNumber = reliableSequenceNumber;
            cmd.receivedSentTime = ack.sentTime;
            cmd.write(sendBuffer);
            if ((ack.command.command & COMMAND_MASK) == COMMAND_DISCONNECT) dispatchState(STATE_ZOMBIE);
            EnetList.remove(ack);
            ++commandCount;
            ++bufferCount;
        }
    }

    private int checkTimeouts(Event ev) {
        Node c = sentReliableCommands.begin();
        Node insertPosition = outgoingCommands.begin();
        Node insertSendReliablePosition = outgoingSendReliableCommands.begin();
        while (c != sentReliableCommands.end()) {
            OutgoingCommand oc = (OutgoingCommand) c;
            c = EnetList.next(c);
            if (timeDifference(serviceTime, oc.sentTime) < Integer.toUnsignedLong(oc.roundTripTimeout)) continue;
            if (earliestTimeout == 0 || timeLess(oc.sentTime, earliestTimeout)) earliestTimeout = oc.sentTime;
            if (earliestTimeout != 0
                    && (timeDifference(serviceTime, earliestTimeout) >= timeoutMaximum
                    || ((1L << Math.min(62, oc.sendAttempts - 1)) >= timeoutLimit
                    && timeDifference(serviceTime, earliestTimeout) >= timeoutMinimum))) {
                pendingCause = state == STATE_CONNECTING ? Cause.CONNECT_FAILED
                        : (pendingCause == Cause.LOCAL ? Cause.LOCAL : Cause.TIMEOUT);
                notifyDisconnect(ev);
                return 1;
            }
            ++packetsLost;
            oc.roundTripTimeout *= 2;
            if (oc.packet != null) {
                reliableDataInTransit -= oc.fragmentLength;
                EnetList.insert(insertSendReliablePosition, EnetList.remove(oc));
            } else {
                EnetList.insert(insertPosition, EnetList.remove(oc));
            }
            if (c == sentReliableCommands.begin() && !sentReliableCommands.isEmpty()) {
                OutgoingCommand f = (OutgoingCommand) c;
                nextTimeout = f.sentTime + f.roundTripTimeout;
            }
        }
        return 0;
    }

    private boolean checkOutgoingCommands(EnetList sentUnreliableCommands) {
        Node currentCommand = outgoingCommands.begin();
        Node currentSendReliableCommand = outgoingSendReliableCommands.begin();
        Channel channel = null;
        int reliableWindow = 0;
        boolean windowWrap = false, canPing = true;

        for (;;) {
            OutgoingCommand oc;
            if (currentCommand != outgoingCommands.end()) {
                oc = (OutgoingCommand) currentCommand;
                if (currentSendReliableCommand != outgoingSendReliableCommands.end()
                        && timeLess(((OutgoingCommand) currentSendReliableCommand).queueTime, oc.queueTime)) {
                    oc = (OutgoingCommand) currentSendReliableCommand;
                    currentSendReliableCommand = EnetList.next(currentSendReliableCommand);
                } else {
                    currentCommand = EnetList.next(currentCommand);
                }
            } else if (currentSendReliableCommand != outgoingSendReliableCommands.end()) {
                oc = (OutgoingCommand) currentSendReliableCommand;
                currentSendReliableCommand = EnetList.next(currentSendReliableCommand);
            } else break;

            if ((oc.command.command & COMMAND_FLAG_ACKNOWLEDGE) != 0) {
                channel = oc.command.channelID < channelCount ? channels[oc.command.channelID] : null;
                reliableWindow = oc.reliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
                if (channel != null) {
                    if (windowWrap) continue;
                    else if (oc.sendAttempts < 1 && (oc.reliableSequenceNumber % PEER_RELIABLE_WINDOW_SIZE) == 0
                            && (channel.reliableWindows[(reliableWindow + PEER_RELIABLE_WINDOWS - 1) % PEER_RELIABLE_WINDOWS] >= PEER_RELIABLE_WINDOW_SIZE
                            || (channel.usedReliableWindows & ((((1 << (PEER_FREE_RELIABLE_WINDOWS + 2)) - 1) << reliableWindow)
                            | (((1 << (PEER_FREE_RELIABLE_WINDOWS + 2)) - 1) >> (PEER_RELIABLE_WINDOWS - reliableWindow)))) != 0)) {
                        windowWrap = true;
                        currentSendReliableCommand = outgoingSendReliableCommands.end();
                        continue;
                    }
                }
                if (oc.packet != null) {
                    long ws = ((long) packetThrottle * windowSize) / PEER_PACKET_THROTTLE_SCALE;
                    if ((long) reliableDataInTransit + oc.fragmentLength > Math.max(ws, peerMtu)) {
                        currentSendReliableCommand = outgoingSendReliableCommands.end();
                        continue;
                    }
                }
                canPing = false;
            }

            int commandSize = COMMAND_SIZES[oc.command.command & COMMAND_MASK];
            if (commandCount >= MAXIMUM_PACKET_COMMANDS || bufferCount + 1 >= BUFFER_MAXIMUM
                    || peerMtu - packetSize < commandSize
                    || (oc.packet != null && ((peerMtu - packetSize) & 0xFFFF) < ((commandSize + oc.fragmentLength) & 0xFFFF))) {
                flags |= PEER_FLAG_CONTINUE_SENDING;
                break;
            }

            if ((oc.command.command & COMMAND_FLAG_ACKNOWLEDGE) != 0) {
                if (channel != null && oc.sendAttempts < 1) {
                    channel.usedReliableWindows |= 1 << reliableWindow;
                    ++channel.reliableWindows[reliableWindow];
                }
                ++oc.sendAttempts;
                if (oc.roundTripTimeout == 0) oc.roundTripTimeout = roundTripTime + 4 * roundTripTimeVariance;
                if (sentReliableCommands.isEmpty()) nextTimeout = serviceTime + oc.roundTripTimeout;
                EnetList.insert(sentReliableCommands.end(), EnetList.remove(oc));
                oc.sentTime = serviceTime;
                headerFlags |= HEADER_FLAG_SENT_TIME;
                reliableDataInTransit += oc.fragmentLength;
            } else {
                if (oc.packet != null && oc.fragmentOffset == 0) {
                    packetThrottleCounter += PEER_PACKET_THROTTLE_COUNTER;
                    packetThrottleCounter %= PEER_PACKET_THROTTLE_SCALE;
                    if (packetThrottleCounter > packetThrottle) {
                        int rsn = oc.reliableSequenceNumber, usn = oc.unreliableSequenceNumber;
                        for (;;) {
                            EnetList.remove(oc);
                            if (currentCommand == outgoingCommands.end()) break;
                            oc = (OutgoingCommand) currentCommand;
                            if (oc.reliableSequenceNumber != rsn || oc.unreliableSequenceNumber != usn) break;
                            currentCommand = EnetList.next(currentCommand);
                        }
                        continue;
                    }
                }
                EnetList.remove(oc);
                if (oc.packet != null) EnetList.insert(sentUnreliableCommands.end(), oc);
            }

            oc.command.write(sendBuffer);
            packetSize += commandSize;
            if (oc.packet != null) {
                ++bufferCount;
                sendBuffer.put(oc.packet.data, oc.fragmentOffset, oc.fragmentLength);
                packetSize += oc.fragmentLength;
            }
            ++packetsSent;
            ++commandCount;
            ++bufferCount;
        }

        if (state == STATE_DISCONNECT_LATER && !peerHasOutgoingCommands() && sentUnreliableCommands.isEmpty())
            peerDisconnect(eventData);
        return canPing;
    }

    private int sendOutgoingCommands(Event ev, boolean checkForTimeouts) throws IOException {
        EnetList sentUnreliableCommands = new EnetList();
        for (int sendPass = 0, continueSending = 0; sendPass <= continueSending; ++sendPass) {
            if (state == STATE_DISCONNECTED || state == STATE_ZOMBIE
                    || (sendPass > 0 && (flags & PEER_FLAG_CONTINUE_SENDING) == 0))
                continue;
            flags &= ~PEER_FLAG_CONTINUE_SENDING;
            headerFlags = 0;
            commandCount = 0;
            bufferCount = 1;
            packetSize = HEADER_SIZE;
            sendBuffer.clear();
            sendBuffer.position(HEADER_SIZE);

            boolean skipToNext = false;
            if (!acknowledgements.isEmpty()) sendAcknowledgements();

            if (checkForTimeouts && !sentReliableCommands.isEmpty() && timeGreaterEqual(serviceTime, nextTimeout)
                    && checkTimeouts(ev) == 1) {
                if (ev != null && ev.type != EVENT_NONE) return 1;
                else skipToNext = true;
            }

            if (!skipToNext) {
                if (((outgoingCommands.isEmpty() && outgoingSendReliableCommands.isEmpty())
                        || checkOutgoingCommands(sentUnreliableCommands))
                        && sentReliableCommands.isEmpty()
                        && timeDifference(serviceTime, lastReceiveTime) >= pingInterval
                        && peerMtu - packetSize >= COMMAND_SIZES[COMMAND_PING]) {
                    peerPing();
                    checkOutgoingCommands(sentUnreliableCommands);
                }

                if (commandCount != 0) {
                    if (packetLossEpoch == 0) packetLossEpoch = serviceTime;
                    else if (timeDifference(serviceTime, packetLossEpoch) >= PEER_PACKET_LOSS_INTERVAL && packetsSent > 0) {
                        int pl = (int) (((long) packetsLost * PEER_PACKET_LOSS_SCALE) / packetsSent);
                        packetLossVariance = (packetLossVariance * 3 + Math.abs(pl - packetLoss)) / 4;
                        packetLoss = (packetLoss * 7 + pl) / 8;
                        packetLossEpoch = serviceTime;
                        packetsSent = 0;
                        packetsLost = 0;
                    }

                    int start;
                    if ((headerFlags & HEADER_FLAG_SENT_TIME) != 0) {
                        sendBuffer.putShort(2, (short) (serviceTime & 0xFFFF));
                        start = 0;
                    } else start = 2;
                    if (outgoingPeerID < MAXIMUM_PEER_ID) headerFlags |= outgoingSessionID << HEADER_SESSION_SHIFT;
                    sendBuffer.putShort(start, (short) (outgoingPeerID | headerFlags));
                    lastSendTime = serviceTime;

                    int end = sendBuffer.position();
                    ByteBuffer out = sendBuffer.duplicate();
                    out.position(start).limit(end);
                    int sent;
                    try {
                        sent = socket.send(out, address);
                    } catch (IOException e) {
                        LOG.debug("enet send failed: {}", e.toString());
                        sent = 0;
                    }
                    removeSentUnreliableCommands(sentUnreliableCommands);
                    totalSentData += sent;
                }
            }
            if ((flags & PEER_FLAG_CONTINUE_SENDING) != 0) continueSending = sendPass + 1;
        }
        return 0;
    }

    // ================================================================== peer.c

    private void peerThrottleConfigure(int interval, int acceleration, int deceleration) {
        packetThrottleInterval = interval;
        packetThrottleAcceleration = acceleration;
        packetThrottleDeceleration = deceleration;
        if (state != STATE_CONNECTED) return;
        Command command = new Command();
        command.command = COMMAND_THROTTLE_CONFIGURE | COMMAND_FLAG_ACKNOWLEDGE;
        command.channelID = 0xFF;
        command.packetThrottleInterval = interval;
        command.packetThrottleAcceleration = acceleration;
        command.packetThrottleDeceleration = deceleration;
        peerQueueOutgoingCommand(command, null, 0, 0);
    }

    private int peerThrottle(int rtt) {
        if (Integer.compareUnsigned(lastRoundTripTime, lastRoundTripTimeVariance) <= 0) {
            packetThrottle = packetThrottleLimit;
        } else if (Integer.compareUnsigned(rtt, lastRoundTripTime) <= 0) {
            packetThrottle += packetThrottleAcceleration;
            if (packetThrottle > packetThrottleLimit) packetThrottle = packetThrottleLimit;
            return 1;
        } else if (Integer.toUnsignedLong(rtt) > Integer.toUnsignedLong(lastRoundTripTime) + 2L * lastRoundTripTimeVariance) {
            if (packetThrottle > packetThrottleDeceleration) packetThrottle -= packetThrottleDeceleration;
            else packetThrottle = 0;
            return -1;
        }
        return 0;
    }

    private int peerSend(int channelID, Packet packet) {
        if (state != STATE_CONNECTED || channelID >= channelCount || packet.data.length > maximumPacketSize) return -1;
        Channel channel = channels[channelID];
        int fragmentLength = peerMtu - HEADER_SIZE - COMMAND_SIZES[COMMAND_SEND_FRAGMENT];
        int dataLength = packet.data.length;
        if (dataLength > fragmentLength) {
            int fragmentCount = (dataLength + fragmentLength - 1) / fragmentLength;
            if (fragmentCount > MAXIMUM_FRAGMENT_COUNT) return -1;
            int commandNumber, startSequenceNumber;
            if ((packet.flags & (PACKET_FLAG_RELIABLE | PACKET_FLAG_UNRELIABLE_FRAGMENT)) == PACKET_FLAG_UNRELIABLE_FRAGMENT
                    && channel.outgoingUnreliableSequenceNumber < 0xFFFF) {
                commandNumber = COMMAND_SEND_UNRELIABLE_FRAGMENT;
                startSequenceNumber = (channel.outgoingUnreliableSequenceNumber + 1) & 0xFFFF;
            } else {
                commandNumber = COMMAND_SEND_FRAGMENT | COMMAND_FLAG_ACKNOWLEDGE;
                startSequenceNumber = (channel.outgoingReliableSequenceNumber + 1) & 0xFFFF;
            }
            List<OutgoingCommand> fragments = new ArrayList<>();
            int fragmentNumber = 0;
            for (int fragmentOffset = 0; fragmentOffset < dataLength; ++fragmentNumber, fragmentOffset += fragmentLength) {
                if (dataLength - fragmentOffset < fragmentLength) fragmentLength = dataLength - fragmentOffset;
                OutgoingCommand fragment = new OutgoingCommand();
                fragment.fragmentOffset = fragmentOffset;
                fragment.fragmentLength = fragmentLength;
                fragment.packet = packet;
                Command c = new Command();
                c.command = commandNumber;
                c.channelID = channelID;
                c.unreliableSequenceNumber = startSequenceNumber;
                c.dataLength = fragmentLength;
                c.fragmentCount = fragmentCount;
                c.fragmentNumber = fragmentNumber;
                c.totalLength = dataLength;
                c.fragmentOffset = fragmentOffset;
                fragment.command = c;
                fragments.add(fragment);
            }
            for (OutgoingCommand f : fragments) peerSetupOutgoingCommand(f);
            return 0;
        }

        Command command = new Command();
        command.channelID = channelID;
        if ((packet.flags & (PACKET_FLAG_RELIABLE | PACKET_FLAG_UNSEQUENCED)) == PACKET_FLAG_UNSEQUENCED) {
            command.command = COMMAND_SEND_UNSEQUENCED | COMMAND_FLAG_UNSEQUENCED;
        } else if ((packet.flags & PACKET_FLAG_RELIABLE) != 0 || channel.outgoingUnreliableSequenceNumber >= 0xFFFF) {
            command.command = COMMAND_SEND_RELIABLE | COMMAND_FLAG_ACKNOWLEDGE;
        } else {
            command.command = COMMAND_SEND_UNRELIABLE;
        }
        command.dataLength = dataLength;
        if (peerQueueOutgoingCommand(command, packet, 0, dataLength) == null) return -1;
        return 0;
    }

    private void peerResetQueues() {
        flags &= ~PEER_FLAG_NEEDS_DISPATCH;
        acknowledgements.clear();
        sentReliableCommands.clear();
        outgoingCommands.clear();
        outgoingSendReliableCommands.clear();
        dispatchedCommands.clear();
        channels = null;
        channelCount = 0;
    }

    private void peerOnConnect() {
        if (state != STATE_CONNECTED && state != STATE_DISCONNECT_LATER) {
            if (incomingBandwidth != 0) ++bandwidthLimitedPeers;
            ++connectedPeers;
        }
    }

    private void peerOnDisconnect() {
        if (state == STATE_CONNECTED || state == STATE_DISCONNECT_LATER) {
            if (incomingBandwidth != 0) --bandwidthLimitedPeers;
            --connectedPeers;
        }
    }

    /** enet_peer_reset. */
    private void resetPeer() {
        peerOnDisconnect();
        outgoingPeerID = MAXIMUM_PEER_ID;
        connectID = 0;
        setState(STATE_DISCONNECTED);
        incomingBandwidth = 0;
        outgoingBandwidth = 0;
        incomingBandwidthThrottleEpoch = 0;
        outgoingBandwidthThrottleEpoch = 0;
        incomingDataTotal = 0;
        outgoingDataTotal = 0;
        lastSendTime = 0;
        lastReceiveTime = 0;
        nextTimeout = 0;
        earliestTimeout = 0;
        packetLossEpoch = 0;
        packetsSent = 0;
        packetsLost = 0;
        packetLoss = 0;
        packetLossVariance = 0;
        packetThrottle = PEER_DEFAULT_PACKET_THROTTLE;
        packetThrottleLimit = PEER_PACKET_THROTTLE_SCALE;
        packetThrottleCounter = 0;
        packetThrottleEpoch = 0;
        packetThrottleAcceleration = PEER_PACKET_THROTTLE_ACCELERATION;
        packetThrottleDeceleration = PEER_PACKET_THROTTLE_DECELERATION;
        packetThrottleInterval = PEER_PACKET_THROTTLE_INTERVAL;
        pingInterval = PEER_PING_INTERVAL;
        timeoutLimit = PEER_TIMEOUT_LIMIT;
        timeoutMinimum = PEER_TIMEOUT_MINIMUM;
        timeoutMaximum = PEER_TIMEOUT_MAXIMUM;
        lastRoundTripTime = PEER_DEFAULT_ROUND_TRIP_TIME;
        lowestRoundTripTime = PEER_DEFAULT_ROUND_TRIP_TIME;
        lastRoundTripTimeVariance = 0;
        highestRoundTripTimeVariance = 0;
        roundTripTime = PEER_DEFAULT_ROUND_TRIP_TIME;
        roundTripTimeVariance = 0;
        peerMtu = mtu;
        reliableDataInTransit = 0;
        outgoingReliableSequenceNumber = 0;
        windowSize = MAXIMUM_WINDOW_SIZE;
        incomingUnsequencedGroup = 0;
        outgoingUnsequencedGroup = 0;
        eventData = 0;
        totalWaitingData = 0;
        flags = 0;
        java.util.Arrays.fill(unsequencedWindow, 0);
        peerResetQueues();
    }

    private void peerPing() {
        if (state != STATE_CONNECTED) return;
        Command command = new Command();
        command.command = COMMAND_PING | COMMAND_FLAG_ACKNOWLEDGE;
        command.channelID = 0xFF;
        peerQueueOutgoingCommand(command, null, 0, 0);
    }

    private void peerDisconnectNow(int data) {
        if (state == STATE_DISCONNECTED) return;
        if (state != STATE_ZOMBIE && state != STATE_DISCONNECTING) {
            peerResetQueues();
            Command command = new Command();
            command.command = COMMAND_DISCONNECT | COMMAND_FLAG_UNSEQUENCED;
            command.channelID = 0xFF;
            command.data = data;
            peerQueueOutgoingCommand(command, null, 0, 0);
            hostFlush();
        }
        resetPeer();
    }

    private void peerDisconnect(int data) {
        if (state == STATE_DISCONNECTING || state == STATE_DISCONNECTED
                || state == STATE_ACKNOWLEDGING_DISCONNECT || state == STATE_ZOMBIE)
            return;
        peerResetQueues();
        Command command = new Command();
        command.command = COMMAND_DISCONNECT;
        command.channelID = 0xFF;
        command.data = data;
        if (state == STATE_CONNECTED || state == STATE_DISCONNECT_LATER) command.command |= COMMAND_FLAG_ACKNOWLEDGE;
        else command.command |= COMMAND_FLAG_UNSEQUENCED;
        peerQueueOutgoingCommand(command, null, 0, 0);
        if (state == STATE_CONNECTED || state == STATE_DISCONNECT_LATER) {
            peerOnDisconnect();
            setState(STATE_DISCONNECTING);
        } else {
            hostFlush();
            resetPeer();
        }
    }

    private boolean peerHasOutgoingCommands() {
        return !(outgoingCommands.isEmpty() && outgoingSendReliableCommands.isEmpty() && sentReliableCommands.isEmpty());
    }

    private void peerQueueAcknowledgement(Command command, int sentTime) {
        if (command.channelID < channelCount) {
            Channel channel = channels[command.channelID];
            int reliableWindow = command.reliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
            int currentWindow = channel.incomingReliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
            if (command.reliableSequenceNumber < channel.incomingReliableSequenceNumber) reliableWindow += PEER_RELIABLE_WINDOWS;
            if (reliableWindow >= currentWindow + PEER_FREE_RELIABLE_WINDOWS - 1
                    && reliableWindow <= currentWindow + PEER_FREE_RELIABLE_WINDOWS)
                return;
        }
        Acknowledgement ack = new Acknowledgement();
        outgoingDataTotal += COMMAND_SIZES[COMMAND_ACKNOWLEDGE];
        ack.sentTime = sentTime;
        ack.command = command;
        EnetList.insert(acknowledgements.end(), ack);
    }

    private void peerSetupOutgoingCommand(OutgoingCommand oc) {
        outgoingDataTotal += commandSize(oc.command.command) + oc.fragmentLength;
        if (oc.command.channelID == 0xFF) {
            outgoingReliableSequenceNumber = (outgoingReliableSequenceNumber + 1) & 0xFFFF;
            oc.reliableSequenceNumber = outgoingReliableSequenceNumber;
            oc.unreliableSequenceNumber = 0;
        } else {
            Channel channel = channels[oc.command.channelID];
            if ((oc.command.command & COMMAND_FLAG_ACKNOWLEDGE) != 0) {
                channel.outgoingReliableSequenceNumber = (channel.outgoingReliableSequenceNumber + 1) & 0xFFFF;
                channel.outgoingUnreliableSequenceNumber = 0;
                oc.reliableSequenceNumber = channel.outgoingReliableSequenceNumber;
                oc.unreliableSequenceNumber = 0;
            } else if ((oc.command.command & COMMAND_FLAG_UNSEQUENCED) != 0) {
                outgoingUnsequencedGroup = (outgoingUnsequencedGroup + 1) & 0xFFFF;
                oc.reliableSequenceNumber = 0;
                oc.unreliableSequenceNumber = 0;
            } else {
                if (oc.fragmentOffset == 0)
                    channel.outgoingUnreliableSequenceNumber = (channel.outgoingUnreliableSequenceNumber + 1) & 0xFFFF;
                oc.reliableSequenceNumber = channel.outgoingReliableSequenceNumber;
                oc.unreliableSequenceNumber = channel.outgoingUnreliableSequenceNumber;
            }
        }
        oc.sendAttempts = 0;
        oc.sentTime = 0;
        oc.roundTripTimeout = 0;
        oc.command.reliableSequenceNumber = oc.reliableSequenceNumber;
        oc.queueTime = ++totalQueued;
        switch (oc.command.command & COMMAND_MASK) {
            case COMMAND_SEND_UNRELIABLE -> oc.command.unreliableSequenceNumber = oc.unreliableSequenceNumber;
            case COMMAND_SEND_UNSEQUENCED -> oc.command.unreliableSequenceNumber = outgoingUnsequencedGroup;
            default -> { }
        }
        if ((oc.command.command & COMMAND_FLAG_ACKNOWLEDGE) != 0 && oc.packet != null)
            EnetList.insert(outgoingSendReliableCommands.end(), oc);
        else
            EnetList.insert(outgoingCommands.end(), oc);
    }

    private OutgoingCommand peerQueueOutgoingCommand(Command command, Packet packet, int offset, int length) {
        OutgoingCommand oc = new OutgoingCommand();
        oc.command = command;
        oc.fragmentOffset = offset;
        oc.fragmentLength = length;
        oc.packet = packet;
        peerSetupOutgoingCommand(oc);
        return oc;
    }

    private void dispatchIncomingUnreliableCommands(Channel channel, IncomingCommand queuedCommand) {
        EnetList list = channel.incomingUnreliableCommands;
        Node droppedCommand, startCommand, currentCommand;
        for (droppedCommand = startCommand = currentCommand = list.begin();
             currentCommand != list.end();
             currentCommand = EnetList.next(currentCommand)) {
            IncomingCommand ic = (IncomingCommand) currentCommand;
            if ((ic.command.command & COMMAND_MASK) == COMMAND_SEND_UNSEQUENCED) continue;
            if (ic.reliableSequenceNumber == channel.incomingReliableSequenceNumber) {
                if (ic.fragmentsRemaining <= 0) {
                    channel.incomingUnreliableSequenceNumber = ic.unreliableSequenceNumber;
                    continue;
                }
                if (startCommand != currentCommand) {
                    EnetList.move(dispatchedCommands.end(), startCommand, EnetList.previous(currentCommand));
                    markNeedsDispatch();
                    droppedCommand = currentCommand;
                } else if (droppedCommand != currentCommand) {
                    droppedCommand = EnetList.previous(currentCommand);
                }
            } else {
                int reliableWindow = ic.reliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
                int currentWindow = channel.incomingReliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
                if (ic.reliableSequenceNumber < channel.incomingReliableSequenceNumber) reliableWindow += PEER_RELIABLE_WINDOWS;
                if (reliableWindow >= currentWindow && reliableWindow < currentWindow + PEER_FREE_RELIABLE_WINDOWS - 1) break;
                droppedCommand = EnetList.next(currentCommand);
                if (startCommand != currentCommand) {
                    EnetList.move(dispatchedCommands.end(), startCommand, EnetList.previous(currentCommand));
                    markNeedsDispatch();
                }
            }
            startCommand = EnetList.next(currentCommand);
        }
        if (startCommand != currentCommand) {
            EnetList.move(dispatchedCommands.end(), startCommand, EnetList.previous(currentCommand));
            markNeedsDispatch();
            droppedCommand = currentCommand;
        }
        // enet_peer_remove_incoming_commands(list, begin, droppedCommand, queuedCommand)
        for (Node c = list.begin(); c != droppedCommand; ) {
            Node n = EnetList.next(c);
            if (c != queuedCommand) {
                IncomingCommand ic = (IncomingCommand) c;
                EnetList.remove(c);
                if (ic.packet != null) totalWaitingData -= ic.packet.data.length;
            }
            c = n;
        }
    }

    private void dispatchIncomingReliableCommands(Channel channel, IncomingCommand queuedCommand) {
        EnetList list = channel.incomingReliableCommands;
        Node currentCommand;
        for (currentCommand = list.begin(); currentCommand != list.end(); currentCommand = EnetList.next(currentCommand)) {
            IncomingCommand ic = (IncomingCommand) currentCommand;
            if (ic.fragmentsRemaining > 0 || ic.reliableSequenceNumber != ((channel.incomingReliableSequenceNumber + 1) & 0xFFFF))
                break;
            channel.incomingReliableSequenceNumber = ic.reliableSequenceNumber;
            if (ic.fragmentCount > 0)
                channel.incomingReliableSequenceNumber = (channel.incomingReliableSequenceNumber + ic.fragmentCount - 1) & 0xFFFF;
        }
        if (currentCommand == list.begin()) return;
        channel.incomingUnreliableSequenceNumber = 0;
        EnetList.move(dispatchedCommands.end(), list.begin(), EnetList.previous(currentCommand));
        markNeedsDispatch();
        if (!channel.incomingUnreliableCommands.isEmpty()) dispatchIncomingUnreliableCommands(channel, queuedCommand);
    }

    private IncomingCommand queueIncomingCommand(Command command, ByteBuffer data, int dataOffset, int dataLength, int pflags, int fragmentCount) {
        Channel channel = channels[command.channelID];
        int unreliableSequenceNumber = 0, reliableSequenceNumber = 0;
        Node currentCommand = null;
        boolean discard = false;

        if (state == STATE_DISCONNECT_LATER) discard = true;
        else {
            int type = command.command & COMMAND_MASK;
            if (type != COMMAND_SEND_UNSEQUENCED) {
                reliableSequenceNumber = command.reliableSequenceNumber;
                int reliableWindow = reliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
                int currentWindow = channel.incomingReliableSequenceNumber / PEER_RELIABLE_WINDOW_SIZE;
                if (reliableSequenceNumber < channel.incomingReliableSequenceNumber) reliableWindow += PEER_RELIABLE_WINDOWS;
                if (reliableWindow < currentWindow || reliableWindow >= currentWindow + PEER_FREE_RELIABLE_WINDOWS - 1) discard = true;
            }
            if (!discard) {
                switch (type) {
                    case COMMAND_SEND_FRAGMENT, COMMAND_SEND_RELIABLE -> {
                        if (reliableSequenceNumber == channel.incomingReliableSequenceNumber) { discard = true; break; }
                        EnetList l = channel.incomingReliableCommands;
                        for (currentCommand = EnetList.previous(l.end()); currentCommand != l.end(); currentCommand = EnetList.previous(currentCommand)) {
                            IncomingCommand ic = (IncomingCommand) currentCommand;
                            if (reliableSequenceNumber >= channel.incomingReliableSequenceNumber) {
                                if (ic.reliableSequenceNumber < channel.incomingReliableSequenceNumber) continue;
                            } else if (ic.reliableSequenceNumber >= channel.incomingReliableSequenceNumber) break;
                            if (ic.reliableSequenceNumber <= reliableSequenceNumber) {
                                if (ic.reliableSequenceNumber < reliableSequenceNumber) break;
                                discard = true;
                                break;
                            }
                        }
                    }
                    case COMMAND_SEND_UNRELIABLE, COMMAND_SEND_UNRELIABLE_FRAGMENT -> {
                        unreliableSequenceNumber = command.unreliableSequenceNumber;
                        if (reliableSequenceNumber == channel.incomingReliableSequenceNumber
                                && unreliableSequenceNumber <= channel.incomingUnreliableSequenceNumber) { discard = true; break; }
                        EnetList l = channel.incomingUnreliableCommands;
                        for (currentCommand = EnetList.previous(l.end()); currentCommand != l.end(); currentCommand = EnetList.previous(currentCommand)) {
                            IncomingCommand ic = (IncomingCommand) currentCommand;
                            if ((command.command & COMMAND_MASK) == COMMAND_SEND_UNSEQUENCED) continue;
                            if (reliableSequenceNumber >= channel.incomingReliableSequenceNumber) {
                                if (ic.reliableSequenceNumber < channel.incomingReliableSequenceNumber) continue;
                            } else if (ic.reliableSequenceNumber >= channel.incomingReliableSequenceNumber) break;
                            if (ic.reliableSequenceNumber < reliableSequenceNumber) break;
                            if (ic.reliableSequenceNumber > reliableSequenceNumber) continue;
                            if (ic.unreliableSequenceNumber <= unreliableSequenceNumber) {
                                if (ic.unreliableSequenceNumber < unreliableSequenceNumber) break;
                                discard = true;
                                break;
                            }
                        }
                    }
                    case COMMAND_SEND_UNSEQUENCED -> currentCommand = channel.incomingUnreliableCommands.end();
                    default -> discard = true;
                }
            }
        }
        if (discard) {
            if (fragmentCount > 0) return null;
            return DUMMY_COMMAND;
        }
        if (totalWaitingData >= maximumWaitingData) return null;

        byte[] bytes = new byte[dataLength];
        if (data != null && dataLength > 0) data.get(dataOffset, bytes, 0, dataLength);
        IncomingCommand ic = new IncomingCommand();
        ic.reliableSequenceNumber = command.reliableSequenceNumber;
        ic.unreliableSequenceNumber = unreliableSequenceNumber & 0xFFFF;
        ic.command = command;
        ic.fragmentCount = fragmentCount;
        ic.fragmentsRemaining = fragmentCount;
        ic.packet = new Packet(bytes, pflags);
        if (fragmentCount > 0) {
            if (fragmentCount > MAXIMUM_FRAGMENT_COUNT) return null;
            ic.fragments = new int[(fragmentCount + 31) / 32];
        }
        totalWaitingData += bytes.length;

        if ((command.command & COMMAND_MASK) == COMMAND_SEND_UNSEQUENCED) {
            // Unsequenced packets carry no ordering; hand them out directly.
            EnetList.insert(dispatchedCommands.end(), ic);
            markNeedsDispatch();
            return ic;
        }
        EnetList.insert(EnetList.next(currentCommand), ic);
        switch (command.command & COMMAND_MASK) {
            case COMMAND_SEND_FRAGMENT, COMMAND_SEND_RELIABLE -> dispatchIncomingReliableCommands(channel, ic);
            default -> dispatchIncomingUnreliableCommands(channel, ic);
        }
        return ic;
    }

    // ================================================================== test hooks

    /** Statistics: bytes sent / received on the socket. */
    public long totalSentBytes() { return totalSentData; }

    public long totalReceivedBytes() { return totalReceivedData; }
}
