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
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.nio.ByteBuffer;

/**
 * 手机端：采集系统音频 -> AAC 编码 -> 通过蓝牙/WiFi 发送
 * 含静音检测：无声时停止编码与发送，省射频与手表功放
 */
public class AudioSenderService extends Service {

    public static final String ACTION_START = "com.btbridge.SENDER_START";
    public static final String ACTION_STOP = "com.btbridge.STOP";

    private static final String CHANNEL = "btbridge";
    private static final int NOTIF_ID = 11;
    private static final int SAMPLE_RATE = 44100;
    private static final int BITRATE = 96000;

    /** 判定静音的幅度阈值（16bit PCM 平均绝对值） */
    private static final int SILENCE_AMP = 200;
    /** 连续多少个数据块静音后暂停发送 */
    private static final int SILENCE_CHUNKS = 3;

    private volatile boolean running;
    private Thread worker;
    private Link link;
    private MediaProjection projection;
    private AudioRecord record;
    private MediaCodec encoder;
    private PowerManager.WakeLock wakeLock;

    private volatile boolean paused = false;
    private volatile long sentBytes = 0;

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

        if (ACTION_STOP.equals(intent.getAction())) {
            running = false;
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundSafely(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, "正在连接…");

        final int resultCode = intent.getIntExtra("resultCode", 0);
        final Intent data = intent.getParcelableExtra("data");
        final String transport = intent.getStringExtra("transport");
        final String address = intent.getStringExtra("address");

        running = true;
        worker = new Thread(() -> runSender(resultCode, data, transport, address), "sender");
        worker.start();
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String text) {
        Intent stop = new Intent(this, AudioSenderService.class).setAction(ACTION_STOP);
        PendingIntent pi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        nb.setContentTitle("BT 音频桥 · 发送中")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true)
                .addAction(R.drawable.ic_launcher, "停止", pi);
        return nb.build();
    }

    private void startForegroundSafely(int type, String text) {
        Notification n = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, type);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
        } catch (Exception ignored) { }
    }

    private void runSender(int resultCode, Intent data, String transport, String address) {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "btbridge:sender");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }

            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) throw new IllegalStateException("系统不支持 MediaProjection");
            projection = mpm.getMediaProjection(resultCode, data);
            if (projection == null) throw new IllegalStateException("录屏授权无效");
            projection.registerCallback(new MediaProjection.Callback() { },
                    new Handler(Looper.getMainLooper()));

            post("正在连接" + ("bt".equals(transport) ? "蓝牙" : "WiFi") + "…");
            link = "bt".equals(transport)
                    ? Link.connectBt(address)
                    : Link.connectTcp(address, Link.TCP_PORT);
            post("已连接，开始采集系统音频");
            updateNotification("已连接，正在采集");

            AudioPlaybackCaptureConfiguration cfg =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();

            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            record = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(Math.max(minBuf * 2, 8192))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();

            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioRecord 初始化失败");
            }
            record.startRecording();

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            MediaFormat ef = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2);
            ef.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
            ef.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            encoder.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            byte[] pcm = new byte[16384];
            long pts = 0;
            int silence = 0;
            long lastReport = System.currentTimeMillis();

            while (running) {
                int inIdx = encoder.dequeueInputBuffer(10000);
                if (inIdx >= 0) {
                    ByteBuffer ib = encoder.getInputBuffer(inIdx);
                    if (ib != null) {
                        ib.clear();
                        int n = record.read(pcm, 0, Math.min(pcm.length, ib.capacity()));
                        if (n > 0) {
                            if (avgAbs(pcm, n) < SILENCE_AMP) silence++;
                            else silence = 0;

                            paused = silence >= SILENCE_CHUNKS;

                            if (!paused) {
                                ib.put(pcm, 0, n);
                                encoder.queueInputBuffer(inIdx, 0, n, pts, 0);
                            } else {
                                encoder.queueInputBuffer(inIdx, 0, 0, pts, 0);
                            }
                            pts += (long) ((double) n * 1000000.0 / (4.0 * SAMPLE_RATE));
                        } else {
                            encoder.queueInputBuffer(inIdx, 0, 0, pts, 0);
                        }
                    }
                }
                drainEncoder();

                long now = System.currentTimeMillis();
                if (now - lastReport > 2000) {
                    lastReport = now;
                    String msg = (paused ? "静音暂停" : "发送中")
                            + " · " + (sentBytes / 1024) + "KB";
                    post(msg);
                    updateNotification(msg);
                }
            }
        } catch (Throwable t) {
            post("发送端错误: " + t.getMessage());
        } finally {
            cleanup();
            stopForeground(true);
            stopSelf();
        }
    }

    private int avgAbs(byte[] buf, int len) {
        long sum = 0;
        int count = 0;
        for (int i = 0; i + 1 < len; i += 2) {
            int s = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
            sum += Math.abs(s);
            count++;
        }
        return count == 0 ? 0 : (int) (sum / count);
    }

    private void drainEncoder() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            int idx;
            try {
                idx = encoder.dequeueOutputBuffer(info, 0);
            } catch (Exception e) {
                return;
            }
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return;
            } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                ByteBuffer csd = encoder.getOutputFormat().getByteBuffer("csd-0");
                if (csd != null) {
                    byte[] c = new byte[csd.remaining()];
                    csd.get(c);
                    try {
                        link.sendPacket(Link.T_CONFIG, c);
                        sentBytes += c.length;
                    } catch (Exception ignored) { }
                }
            } else if (idx >= 0) {
                ByteBuffer ob = encoder.getOutputBuffer(idx);
                if (ob != null && info.size > 0) {
                    byte[] d = new byte[info.size];
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    ob.get(d);
                    try {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            link.sendPacket(Link.T_CONFIG, d);
                        } else {
                            link.sendPacket(Link.T_FRAME, d);
                        }
                        sentBytes += d.length;
                    } catch (Exception e) {
                        post("发送中断: " + e.getMessage());
                        running = false;
                    }
                }
                encoder.releaseOutputBuffer(idx, false);
            }
        }
    }

    private void cleanup() {
        running = false;
        if (record != null) {
            try { record.stop(); } catch (Exception ignored) { }
            try { record.release(); } catch (Exception ignored) { }
            record = null;
        }
        if (encoder != null) {
            try { encoder.stop(); } catch (Exception ignored) { }
            try { encoder.release(); } catch (Exception ignored) { }
            encoder = null;
        }
        if (projection != null) {
            try { projection.stop(); } catch (Exception ignored) { }
            projection = null;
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
