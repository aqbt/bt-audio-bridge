package com.btbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * 手表端：接收 AAC 数据 -> 解码 -> 扬声器播放
 * 通知栏可调音量、停止
 */
public class AudioReceiverService extends Service {

    public static final String ACTION_START = "com.btbridge.RECEIVER_START";
    public static final String ACTION_STOP = "com.btbridge.STOP";
    public static final String ACTION_VOL_UP = "com.btbridge.VOL_UP";
    public static final String ACTION_VOL_DOWN = "com.btbridge.VOL_DOWN";

    private static final String CHANNEL = "btbridge";
    private static final int NOTIF_ID = 12;

    private volatile boolean running;
    private Thread worker;
    private Link link;
    private MediaCodec decoder;
    private AudioTrack track;
    private PowerManager.WakeLock wakeLock;

    private volatile long receivedBytes = 0;
    private volatile String stateText = "等待连接";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL, "BT音频桥", NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;

        String action = intent.getAction();

        if (ACTION_STOP.equals(action)) {
            running = false;
            Link.abortAccept();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_VOL_UP.equals(action) || ACTION_VOL_DOWN.equals(action)) {
            if (!running) {
                stopSelf();
                return START_NOT_STICKY;
            }
            adjustVolume(ACTION_VOL_UP.equals(action) ? 1 : -1);
            return START_NOT_STICKY;
        }

        startForegroundSafely(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);

        final String transport = intent.getStringExtra("transport");
        running = true;
        worker = new Thread(() -> runReceiver(transport), "receiver");
        worker.start();
        return START_NOT_STICKY;
    }

    private int volIndex() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return 0;
        return am.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    private int volMax() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return 0;
        return am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
    }

    private void adjustVolume(int delta) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int next = Math.max(0, Math.min(max, cur + delta));
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
        } catch (Exception ignored) { }
        refreshNotification();
    }

    private Notification buildNotification() {
        Intent stop = new Intent(this, AudioReceiverService.class).setAction(ACTION_STOP);
        PendingIntent piStop = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent up = new Intent(this, AudioReceiverService.class).setAction(ACTION_VOL_UP);
        PendingIntent piUp = PendingIntent.getService(this, 3, up,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent down = new Intent(this, AudioReceiverService.class).setAction(ACTION_VOL_DOWN);
        PendingIntent piDown = PendingIntent.getService(this, 4, down,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        nb.setContentTitle("BT 音频桥 · 接收端")
                .setContentText(stateText + " · 音量 " + volIndex() + "/" + volMax())
                .setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true)
                .addAction(R.drawable.ic_launcher, "音量－", piDown)
                .addAction(R.drawable.ic_launcher, "音量＋", piUp)
                .addAction(R.drawable.ic_launcher, "停止", piStop);
        return nb.build();
    }

    private void startForegroundSafely(int type) {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, type);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) { }
    }

    private void runReceiver(String transport) {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "btbridge:receiver");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }

            stateText = "等待连接";
            post("等待手机连接" + ("bt".equals(transport) ? "(蓝牙)" : "(WiFi)") + "…");
            refreshNotification();

            link = "bt".equals(transport) ? Link.acceptBt() : Link.acceptTcp(Link.TCP_PORT);
            if (!running) return;

            stateText = "已连接";
            post("已连接，等待音频数据…");
            refreshNotification();

            int[] type = new int[1];
            byte[] cfg = link.readPacket(type);
            if (cfg == null) throw new IOException("连接已断开");
            if (type[0] != Link.T_CONFIG) throw new IOException("协议不匹配");

            MediaFormat fmt = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2);
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(cfg));

            decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            decoder.configure(fmt, null, null, 0);
            decoder.start();

            stateText = "播放中";
            post("正在播放");
            refreshNotification();

            long pts = 0;
            long lastReport = System.currentTimeMillis();

            while (running) {
                byte[] frame = link.readPacket(type);
                if (frame == null) {
                    stateText = "已断开";
                    post("连接已断开");
                    refreshNotification();
                    break;
                }
                if (type[0] != Link.T_FRAME) continue;

                receivedBytes += frame.length;

                int idx = decoder.dequeueInputBuffer(20000);
                if (idx < 0) continue;
                ByteBuffer ib = decoder.getInputBuffer(idx);
                if (ib == null) continue;
                ib.clear();
                ib.put(frame);
                decoder.queueInputBuffer(idx, 0, frame.length, pts, 0);
                pts += 23220L;

                drainDecoder();

                long now = System.currentTimeMillis();
                if (now - lastReport > 2000) {
                    lastReport = now;
                    post("播放中 · 已接收 " + (receivedBytes / 1024) + "KB");
                }
            }
        } catch (Throwable t) {
            stateText = "错误";
            post("接收端错误: " + t.getMessage());
            refreshNotification();
        } finally {
            cleanup();
            stopForeground(true);
            stopSelf();
        }
    }

    private void drainDecoder() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int idx;
            try {
                idx = decoder.dequeueOutputBuffer(info, 0);
            } catch (Exception e) {
                return;
            }
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return;
            } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat of = decoder.getOutputFormat();
                int rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                int ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                createTrack(rate, ch);
            } else if (idx >= 0) {
                ByteBuffer ob = decoder.getOutputBuffer(idx);
                if (ob != null && info.size > 0 && track != null) {
                    byte[] d = new byte[info.size];
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    ob.get(d);
                    try {
                        track.write(d, 0, d.length);
                    } catch (Exception ignored) { }
                }
                decoder.releaseOutputBuffer(idx, false);
            }
        }
    }

    private void createTrack(int rate, int channels) {
        if (track != null) {
            try { track.stop(); track.release(); } catch (Exception ignored) { }
            track = null;
        }
        int mask = channels >= 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
        int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(mask)
                        .build())
                .setBufferSizeInBytes(Math.max(min * 2, 16384))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        track.play();
        post("正在播放 " + rate + "Hz/" + channels + "ch");
    }

    private void cleanup() {
        running = false;
        if (track != null) {
            try { track.stop(); } catch (Exception ignored) { }
            try { track.release(); } catch (Exception ignored) { }
            track = null;
        }
        if (decoder != null) {
            try { decoder.stop(); } catch (Exception ignored) { }
            try { decoder.release(); } catch (Exception ignored) { }
            decoder = null;
        }
        if (link != null) {
            link.close();
            link = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) { }
        }
    }

    private void post(String msg) {
        Intent i = new Intent(MainActivity.STATUS_ACTION);
        i.setPackage(getPackageName());
        i.putExtra("msg", msg);
        sendBroadcast(i);
    }
}
