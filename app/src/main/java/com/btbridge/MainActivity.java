package com.btbridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity {

    public static final String STATUS_ACTION = "com.btbridge.STATUS";

    private static final int REQ_PROJECTION = 1001;
    private static final int REQ_PERMS = 1002;

    private LinearLayout content;
    private TextView statusView;
    private TextView volLabel;
    private String pendingTransport;
    private String pendingAddress;
    private String pendingName;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String msg = intent.getStringExtra("msg");
            if (msg != null) statusView.setText(msg);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = dp(10);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("BT 音频桥");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#80CBC4"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        statusView.setPadding(0, dp(2), 0, dp(4));
        statusView.setText("选择角色");
        root.addView(statusView);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        showHome();
        requestRuntimePerms();
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(STATUS_ACTION);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, f);
        }
        updateVolumeLabel();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try { unregisterReceiver(statusReceiver); } catch (Exception ignored) { }
    }

    // ---------------- UI ----------------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Button button(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        lp.setMargins(0, dp(1), 0, dp(1));
        b.setLayoutParams(lp);
        return b;
    }

    /** 设备按钮：高度自适应，保证两行文字完整显示 */
    private Button deviceButton(String line1, String line2, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(line1 + "\n" + line2);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(6), dp(6), dp(6));
        b.setMinHeight(dp(56));
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        b.setLayoutParams(lp);
        return b;
    }

    private Button smallButton(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setOnClickListener(listener);
        return b;
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.parseColor("#B0BEC5"));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setPadding(0, dp(6), 0, dp(2));
        return t;
    }

    private void showHome() {
        content.removeAllViews();
        content.addView(button("发送端（手机）", v -> showSenderPicker()));
        content.addView(button("接收端（手表）", v -> showReceiverPicker()));
        content.addView(button("停止全部", v -> stopAll()));
        content.addView(volumeRow());
    }

    private View volumeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        Button minus = smallButton("－", v -> changeVolume(-1));
        Button plus = smallButton("＋", v -> changeVolume(1));

        volLabel = new TextView(this);
        volLabel.setTextColor(Color.WHITE);
        volLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        volLabel.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, dp(40), 0.8f);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, dp(40), 1.6f);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, dp(40), 0.8f);
        p1.setMargins(dp(2), dp(4), dp(2), dp(2));
        p2.setMargins(dp(2), dp(4), dp(2), dp(2));
        p3.setMargins(dp(2), dp(4), dp(2), dp(2));

        row.addView(minus, p1);
        row.addView(volLabel, p2);
        row.addView(plus, p3);

        updateVolumeLabel();
        return row;
    }

    private void changeVolume(int delta) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int next = Math.max(0, Math.min(max, cur + delta));
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
        } catch (Exception ignored) { }
        updateVolumeLabel();
    }

    private void updateVolumeLabel() {
        if (volLabel == null) return;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        volLabel.setText("音量 " + cur + "/" + max);
    }

    private void showSenderPicker() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            toast("请先打开蓝牙");
            return;
        }
        Set<BluetoothDevice> bonded;
        try {
            bonded = adapter.getBondedDevices();
        } catch (SecurityException e) {
            toast("缺少蓝牙权限");
            return;
        }

        content.removeAllViews();
        content.addView(button("← 返回", v -> showHome()));

        Prefs prefs = new Prefs(this);
        final String lt = prefs.lastTransport();
        final String la = prefs.lastAddress();
        if (la != null) {
            String name = prefs.lastName();
            if (name.isEmpty()) name = la;
            final String fn = name;
            content.addView(deviceButton("上次：" + fn, "一键连接", v -> beginProjection(lt, la, fn)));
        }

        int count = bonded == null ? 0 : bonded.size();
        content.addView(label("已配对设备（" + count + "）"));

        if (count == 0) {
            content.addView(label("没有已配对设备，请先在系统设置里配对"));
        } else {
            for (BluetoothDevice d : bonded) {
                String name;
                try {
                    name = d.getName() == null ? "未知设备" : d.getName();
                } catch (SecurityException e) {
                    name = "未知设备";
                }
                final String mac = d.getAddress();
                final String dn = name;
                content.addView(deviceButton(name, mac, v -> beginProjection("bt", mac, dn)));
            }
        }
        content.addView(button("WiFi 模式（输入 IP）", v -> askIp()));
    }

    private void showReceiverPicker() {
        content.removeAllViews();
        content.addView(button("← 返回", v -> showHome()));
        content.addView(button("蓝牙接收", v -> startReceiver("bt")));
        content.addView(button("WiFi 接收", v -> startReceiver("tcp")));
        content.addView(label("本机 IP: " + localIp()));
        content.addView(volumeRow());
    }

    private void askIp() {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setText("192.168.1.100");
        new AlertDialog.Builder(this)
                .setTitle("输入手机 IP")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    String ip = et.getText().toString().trim();
                    beginProjection("tcp", ip, "WiFi " + ip);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 动作 ----------------

    private void beginProjection(String transport, String address, String name) {
        pendingTransport = transport;
        pendingAddress = address;
        pendingName = name;
        new Prefs(this).saveLast(transport, address, name);

        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            toast("系统不支持 MediaProjection");
            return;
        }
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PROJECTION) return;
        if (resultCode != RESULT_OK || data == null) {
            statusView.setText("已取消授权");
            return;
        }
        Intent svc = new Intent(this, AudioSenderService.class);
        svc.setAction(AudioSenderService.ACTION_START);
        svc.putExtra("resultCode", resultCode);
        svc.putExtra("data", data);
        svc.putExtra("transport", pendingTransport);
        svc.putExtra("address", pendingAddress);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        statusView.setText("发送端启动中…");
    }

    private void startReceiver(String transport) {
        Intent svc = new Intent(this, AudioReceiverService.class);
        svc.setAction(AudioReceiverService.ACTION_START);
        svc.putExtra("transport", transport);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        statusView.setText("接收端启动中…");
    }

    private void stopAll() {
        Intent i = new Intent(this, AudioSenderService.class);
        i.setAction(AudioSenderService.ACTION_STOP);
        startService(i);
        Intent j = new Intent(this, AudioReceiverService.class);
        j.setAction(AudioReceiverService.ACTION_STOP);
        startService(j);
        stopService(new Intent(this, AudioSenderService.class));
        stopService(new Intent(this, AudioReceiverService.class));
        statusView.setText("已停止");
    }

    // ---------------- 权限与工具 ----------------

    private void requestRuntimePerms() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.BLUETOOTH_SCAN);
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        statusView.setText(s);
    }

    public static String localIp() {
        try {
            List<NetworkInterface> list = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : list) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (ip != null && (ip.startsWith("192.168.") || ip.startsWith("10."))) {
                            return ip;
                        }
                    }
                }
            }
            for (NetworkInterface ni : list) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "未知";
    }
}
