package com.btbridge;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.UUID;

/**
 * 统一传输层：蓝牙 RFCOMM 与 WiFi TCP 共用同一套帧协议。
 * 帧格式: [1字节类型][4字节大端长度][负载]
 */
public class Link implements Closeable {

    public static final UUID UUID_SPP = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66");
    public static final int TCP_PORT = 8899;

    public static final int T_CONFIG = 1;
    public static final int T_FRAME = 2;

    private static final String SDP_NAME = "BtAudioBridge";
    private static final int MAX_PACKET = 1 << 20;

    private static volatile Closeable ACTIVE_LISTENER;

    /** 关闭正在阻塞的 accept()，用于停止接收端 */
    public static void abortAccept() {
        Closeable c = ACTIVE_LISTENER;
        ACTIVE_LISTENER = null;
        if (c != null) {
            try { c.close(); } catch (Exception ignored) { }
        }
    }

    public final InputStream in;
    public final OutputStream out;
    private final Closeable socket;

    private Link(Closeable socket, InputStream in, OutputStream out) {
        this.socket = socket;
        this.in = in;
        this.out = out;
    }

    public static Link connectBt(String mac) throws IOException {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) throw new IOException("设备不支持蓝牙");
        BluetoothDevice dev = adapter.getRemoteDevice(mac);
        adapter.cancelDiscovery();
        BluetoothSocket s = dev.createRfcommSocketToServiceRecord(UUID_SPP);
        s.connect();
        return new Link(s, s.getInputStream(), s.getOutputStream());
    }

    public static Link connectTcp(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 8000);
        s.setTcpNoDelay(true);
        return new Link(s, s.getInputStream(), s.getOutputStream());
    }

    public static Link acceptBt() throws IOException {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) throw new IOException("设备不支持蓝牙");
        BluetoothServerSocket ss = adapter.listenUsingRfcommWithServiceRecord(SDP_NAME, UUID_SPP);
        ACTIVE_LISTENER = ss;
        try {
            BluetoothSocket s = ss.accept();
            return new Link(s, s.getInputStream(), s.getOutputStream());
        } finally {
            ACTIVE_LISTENER = null;
            try { ss.close(); } catch (IOException ignored) { }
        }
    }

    public static Link acceptTcp(int port) throws IOException {
        ServerSocket ss = new ServerSocket(port);
        ACTIVE_LISTENER = ss;
        try {
            Socket s = ss.accept();
            s.setTcpNoDelay(true);
            return new Link(s, s.getInputStream(), s.getOutputStream());
        } finally {
            ACTIVE_LISTENER = null;
            try { ss.close(); } catch (IOException ignored) { }
        }
    }

    public synchronized void sendPacket(int type, byte[] payload) throws IOException {
        byte[] h = new byte[5];
        h[0] = (byte) type;
        int len = payload.length;
        h[1] = (byte) (len >>> 24);
        h[2] = (byte) (len >>> 16);
        h[3] = (byte) (len >>> 8);
        h[4] = (byte) len;
        out.write(h);
        if (len > 0) out.write(payload);
        out.flush();
    }

    public byte[] readPacket(int[] typeOut) throws IOException {
        byte[] h = new byte[5];
        if (!readFully(in, h, 5)) return null;
        typeOut[0] = h[0] & 0xFF;
        int len = ((h[1] & 0xFF) << 24) | ((h[2] & 0xFF) << 16)
                | ((h[3] & 0xFF) << 8) | (h[4] & 0xFF);
        if (len < 0 || len > MAX_PACKET) throw new IOException("帧长度非法: " + len);
        byte[] p = new byte[len];
        if (len > 0 && !readFully(in, p, len)) return null;
        return p;
    }

    private static boolean readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n <= 0) return false;
            off += n;
        }
        return true;
    }

    @Override
    public void close() {
        try { socket.close(); } catch (Exception ignored) { }
    }
}
