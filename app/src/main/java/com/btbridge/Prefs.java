package com.btbridge;

import android.content.Context;
import android.content.SharedPreferences;

/** 记住上次连接的目标设备，实现一键重连 */
public class Prefs {

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences("btbridge", Context.MODE_PRIVATE);
    }

    public String lastTransport() {
        return sp.getString("t", null);
    }

    public String lastAddress() {
        return sp.getString("a", null);
    }

    public String lastName() {
        return sp.getString("n", "");
    }

    public void saveLast(String transport, String address, String name) {
        sp.edit()
                .putString("t", transport)
                .putString("a", address)
                .putString("n", name == null ? "" : name)
                .apply();
    }
}
