package dev.viasauerbraten.enet;

import java.nio.ByteBuffer;

/**
 * ENet 1.3 wire protocol constants (enet/include/enet/protocol.h and enet.h) plus the
 * command "union" ({@link Command}) with exact big-endian (network order) serialization.
 */
public final class EnetProtocol {
    private EnetProtocol() {}

    public static final int MINIMUM_MTU = 576;
    public static final int MAXIMUM_MTU = 4096;
    public static final int MAXIMUM_PACKET_COMMANDS = 32;
    public static final int MINIMUM_WINDOW_SIZE = 4096;
    public static final int MAXIMUM_WINDOW_SIZE = 65536;
    public static final int MINIMUM_CHANNEL_COUNT = 1;
    public static final int MAXIMUM_CHANNEL_COUNT = 255;
    public static final int MAXIMUM_PEER_ID = 0xFFF;
    public static final int MAXIMUM_FRAGMENT_COUNT = 1024 * 1024;

    public static final int COMMAND_NONE = 0;
    public static final int COMMAND_ACKNOWLEDGE = 1;
    public static final int COMMAND_CONNECT = 2;
    public static final int COMMAND_VERIFY_CONNECT = 3;
    public static final int COMMAND_DISCONNECT = 4;
    public static final int COMMAND_PING = 5;
    public static final int COMMAND_SEND_RELIABLE = 6;
    public static final int COMMAND_SEND_UNRELIABLE = 7;
    public static final int COMMAND_SEND_FRAGMENT = 8;
    public static final int COMMAND_SEND_UNSEQUENCED = 9;
    public static final int COMMAND_BANDWIDTH_LIMIT = 10;
    public static final int COMMAND_THROTTLE_CONFIGURE = 11;
    public static final int COMMAND_SEND_UNRELIABLE_FRAGMENT = 12;
    public static final int COMMAND_COUNT = 13;
    public static final int COMMAND_MASK = 0x0F;

    public static final int COMMAND_FLAG_ACKNOWLEDGE = 1 << 7;
    public static final int COMMAND_FLAG_UNSEQUENCED = 1 << 6;

    public static final int HEADER_FLAG_COMPRESSED = 1 << 14;
    public static final int HEADER_FLAG_SENT_TIME = 1 << 15;
    public static final int HEADER_FLAG_MASK = HEADER_FLAG_COMPRESSED | HEADER_FLAG_SENT_TIME;
    public static final int HEADER_SESSION_MASK = 3 << 12;
    public static final int HEADER_SESSION_SHIFT = 12;

    /** sizeof(ENetProtocolHeader) (peerID + sentTime); without sentTime it is 2. */
    public static final int HEADER_SIZE = 4;

    /** sizeof() of each packed command struct, indexed by command number. */
    static final int[] COMMAND_SIZES = {
            0,  // NONE
            8,  // ACKNOWLEDGE
            48, // CONNECT
            44, // VERIFY_CONNECT
            8,  // DISCONNECT
            4,  // PING
            6,  // SEND_RELIABLE
            8,  // SEND_UNRELIABLE
            24, // SEND_FRAGMENT
            8,  // SEND_UNSEQUENCED
            12, // BANDWIDTH_LIMIT
            16, // THROTTLE_CONFIGURE
            24  // SEND_UNRELIABLE_FRAGMENT
    };

    public static int commandSize(int command) { return COMMAND_SIZES[command & COMMAND_MASK]; }

    // enet.h host / peer defaults
    static final int HOST_BANDWIDTH_THROTTLE_INTERVAL = 1000;
    static final int HOST_DEFAULT_MTU = 1392;
    static final int HOST_DEFAULT_MAXIMUM_PACKET_SIZE = 32 * 1024 * 1024;
    static final int HOST_DEFAULT_MAXIMUM_WAITING_DATA = 32 * 1024 * 1024;

    static final int PEER_DEFAULT_ROUND_TRIP_TIME = 500;
    static final int PEER_DEFAULT_PACKET_THROTTLE = 32;
    static final int PEER_PACKET_THROTTLE_SCALE = 32;
    static final int PEER_PACKET_THROTTLE_COUNTER = 7;
    static final int PEER_PACKET_THROTTLE_ACCELERATION = 2;
    static final int PEER_PACKET_THROTTLE_DECELERATION = 2;
    static final int PEER_PACKET_THROTTLE_INTERVAL = 5000;
    static final int PEER_PACKET_LOSS_SCALE = 1 << 16;
    static final int PEER_PACKET_LOSS_INTERVAL = 10000;
    static final int PEER_WINDOW_SIZE_SCALE = 64 * 1024;
    static final int PEER_TIMEOUT_LIMIT = 32;
    static final int PEER_TIMEOUT_MINIMUM = 5000;
    static final int PEER_TIMEOUT_MAXIMUM = 30000;
    static final int PEER_PING_INTERVAL = 500;
    static final int PEER_UNSEQUENCED_WINDOWS = 64;
    static final int PEER_UNSEQUENCED_WINDOW_SIZE = 1024;
    static final int PEER_FREE_UNSEQUENCED_WINDOWS = 32;
    static final int PEER_RELIABLE_WINDOWS = 16;
    static final int PEER_RELIABLE_WINDOW_SIZE = 0x1000;
    static final int PEER_FREE_RELIABLE_WINDOWS = 8;

    static final int BUFFER_MAXIMUM = 1 + 2 * MAXIMUM_PACKET_COMMANDS;

    // ENetPacketFlag
    public static final int PACKET_FLAG_RELIABLE = 1;
    public static final int PACKET_FLAG_UNSEQUENCED = 1 << 1;
    public static final int PACKET_FLAG_UNRELIABLE_FRAGMENT = 1 << 3;

    /**
     * Mutable representation of the ENetProtocol union. Only the fields relevant for
     * {@link #command} are meaningful. All 16/32-bit values are stored as unsigned ints
     * (16 bit values masked to 0xFFFF). {@code connectID} is copied verbatim (ENet does
     * not byte-swap it either).
     */
    static final class Command {
        int command;      // command number | flags
        int channelID;    // 0..255
        int reliableSequenceNumber;

        // acknowledge
        int receivedReliableSequenceNumber, receivedSentTime;
        // connect / verify connect
        int outgoingPeerID, incomingSessionID, outgoingSessionID;
        int mtu, windowSize, channelCount, incomingBandwidth, outgoingBandwidth;
        int packetThrottleInterval, packetThrottleAcceleration, packetThrottleDeceleration;
        int connectID, data;
        // send unreliable / unsequenced / fragment
        int unreliableSequenceNumber; // also unsequencedGroup and fragment startSequenceNumber (same offset)
        int dataLength;
        int fragmentCount, fragmentNumber, totalLength, fragmentOffset;

        Command copy() {
            Command c = new Command();
            c.command = command; c.channelID = channelID; c.reliableSequenceNumber = reliableSequenceNumber;
            c.receivedReliableSequenceNumber = receivedReliableSequenceNumber; c.receivedSentTime = receivedSentTime;
            c.outgoingPeerID = outgoingPeerID; c.incomingSessionID = incomingSessionID; c.outgoingSessionID = outgoingSessionID;
            c.mtu = mtu; c.windowSize = windowSize; c.channelCount = channelCount;
            c.incomingBandwidth = incomingBandwidth; c.outgoingBandwidth = outgoingBandwidth;
            c.packetThrottleInterval = packetThrottleInterval; c.packetThrottleAcceleration = packetThrottleAcceleration;
            c.packetThrottleDeceleration = packetThrottleDeceleration; c.connectID = connectID; c.data = data;
            c.unreliableSequenceNumber = unreliableSequenceNumber; c.dataLength = dataLength;
            c.fragmentCount = fragmentCount; c.fragmentNumber = fragmentNumber; c.totalLength = totalLength;
            c.fragmentOffset = fragmentOffset;
            return c;
        }

        int type() { return command & COMMAND_MASK; }

        /** Writes the packed struct (commandSize(command) bytes). */
        void write(ByteBuffer b) {
            b.put((byte) command);
            b.put((byte) channelID);
            b.putShort((short) reliableSequenceNumber);
            switch (type()) {
                case COMMAND_ACKNOWLEDGE -> {
                    b.putShort((short) receivedReliableSequenceNumber);
                    b.putShort((short) receivedSentTime);
                }
                case COMMAND_CONNECT, COMMAND_VERIFY_CONNECT -> {
                    b.putShort((short) outgoingPeerID);
                    b.put((byte) incomingSessionID);
                    b.put((byte) outgoingSessionID);
                    b.putInt(mtu);
                    b.putInt(windowSize);
                    b.putInt(channelCount);
                    b.putInt(incomingBandwidth);
                    b.putInt(outgoingBandwidth);
                    b.putInt(packetThrottleInterval);
                    b.putInt(packetThrottleAcceleration);
                    b.putInt(packetThrottleDeceleration);
                    b.putInt(connectID);
                    if (type() == COMMAND_CONNECT) b.putInt(data);
                }
                case COMMAND_DISCONNECT -> b.putInt(data);
                case COMMAND_PING -> { }
                case COMMAND_SEND_RELIABLE -> b.putShort((short) dataLength);
                case COMMAND_SEND_UNRELIABLE, COMMAND_SEND_UNSEQUENCED -> {
                    b.putShort((short) unreliableSequenceNumber);
                    b.putShort((short) dataLength);
                }
                case COMMAND_SEND_FRAGMENT, COMMAND_SEND_UNRELIABLE_FRAGMENT -> {
                    b.putShort((short) unreliableSequenceNumber);
                    b.putShort((short) dataLength);
                    b.putInt(fragmentCount);
                    b.putInt(fragmentNumber);
                    b.putInt(totalLength);
                    b.putInt(fragmentOffset);
                }
                case COMMAND_BANDWIDTH_LIMIT -> {
                    b.putInt(incomingBandwidth);
                    b.putInt(outgoingBandwidth);
                }
                case COMMAND_THROTTLE_CONFIGURE -> {
                    b.putInt(packetThrottleInterval);
                    b.putInt(packetThrottleAcceleration);
                    b.putInt(packetThrottleDeceleration);
                }
                default -> throw new IllegalStateException("bad command " + command);
            }
        }

        /** Reads a packed struct; caller guarantees commandSize bytes are available. */
        static Command read(ByteBuffer b) {
            Command c = new Command();
            c.command = b.get() & 0xFF;
            c.channelID = b.get() & 0xFF;
            c.reliableSequenceNumber = b.getShort() & 0xFFFF;
            switch (c.type()) {
                case COMMAND_ACKNOWLEDGE -> {
                    c.receivedReliableSequenceNumber = b.getShort() & 0xFFFF;
                    c.receivedSentTime = b.getShort() & 0xFFFF;
                }
                case COMMAND_CONNECT, COMMAND_VERIFY_CONNECT -> {
                    c.outgoingPeerID = b.getShort() & 0xFFFF;
                    c.incomingSessionID = b.get() & 0xFF;
                    c.outgoingSessionID = b.get() & 0xFF;
                    c.mtu = b.getInt();
                    c.windowSize = b.getInt();
                    c.channelCount = b.getInt();
                    c.incomingBandwidth = b.getInt();
                    c.outgoingBandwidth = b.getInt();
                    c.packetThrottleInterval = b.getInt();
                    c.packetThrottleAcceleration = b.getInt();
                    c.packetThrottleDeceleration = b.getInt();
                    c.connectID = b.getInt();
                    if (c.type() == COMMAND_CONNECT) c.data = b.getInt();
                }
                case COMMAND_DISCONNECT -> c.data = b.getInt();
                case COMMAND_PING -> { }
                case COMMAND_SEND_RELIABLE -> c.dataLength = b.getShort() & 0xFFFF;
                case COMMAND_SEND_UNRELIABLE, COMMAND_SEND_UNSEQUENCED -> {
                    c.unreliableSequenceNumber = b.getShort() & 0xFFFF;
                    c.dataLength = b.getShort() & 0xFFFF;
                }
                case COMMAND_SEND_FRAGMENT, COMMAND_SEND_UNRELIABLE_FRAGMENT -> {
                    c.unreliableSequenceNumber = b.getShort() & 0xFFFF;
                    c.dataLength = b.getShort() & 0xFFFF;
                    c.fragmentCount = b.getInt();
                    c.fragmentNumber = b.getInt();
                    c.totalLength = b.getInt();
                    c.fragmentOffset = b.getInt();
                }
                case COMMAND_BANDWIDTH_LIMIT -> {
                    c.incomingBandwidth = b.getInt();
                    c.outgoingBandwidth = b.getInt();
                }
                case COMMAND_THROTTLE_CONFIGURE -> {
                    c.packetThrottleInterval = b.getInt();
                    c.packetThrottleAcceleration = b.getInt();
                    c.packetThrottleDeceleration = b.getInt();
                }
                default -> { }
            }
            return c;
        }
    }

    // ---------------------------------------------------------------- ENet time helpers (uint32)

    static final int TIME_OVERFLOW = 86400000;

    static boolean timeLess(int a, int b) { return Integer.compareUnsigned(a - b, TIME_OVERFLOW) >= 0; }

    static boolean timeGreater(int a, int b) { return Integer.compareUnsigned(b - a, TIME_OVERFLOW) >= 0; }

    static boolean timeLessEqual(int a, int b) { return !timeGreater(a, b); }

    static boolean timeGreaterEqual(int a, int b) { return !timeLess(a, b); }

    /** ENET_TIME_DIFFERENCE, returned as unsigned value in a long. */
    static long timeDifference(int a, int b) {
        int d = Integer.compareUnsigned(a - b, TIME_OVERFLOW) >= 0 ? b - a : a - b;
        return Integer.toUnsignedLong(d);
    }
}
