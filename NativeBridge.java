package com.jajali.business;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * index.html ka window.Native bridge:
 *   Native.dial(tel, simIndex)  -> seedhe call (0 = SIM 1, 1 = SIM 2)
 *   window.onCallEnd(num, dur)  -> call khatam hone par JS ko bulaya jata hai
 */
public class NativeBridge {
    private final Activity act;
    private final WebView web;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean wasActive = false;
    private String pendingTel = null;
    private int pendingSim = 0;

    public NativeBridge(Activity act, WebView web) {
        this.act = act;
        this.web = web;
        IntentFilter f = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
        ContextCompat.registerReceiver(act, new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String st = i.getStringExtra(TelephonyManager.EXTRA_STATE);
                if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(st)) {
                    wasActive = true;
                } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(st) && wasActive) {
                    wasActive = false;
                    // call log mein entry aane ka thoda intezar
                    handler.postDelayed(() -> reportLastCall(), 1500);
                }
            }
        }, f, ContextCompat.RECEIVER_EXPORTED);
    }

    private boolean has(String perm) {
        return ContextCompat.checkSelfPermission(act, perm) == PackageManager.PERMISSION_GRANTED;
    }

    @JavascriptInterface
    public void dial(String tel, int sim) {
        final String n = tel == null ? "" : tel.replaceAll("[^0-9+*#]", "");
        if (n.isEmpty()) return;
        act.runOnUiThread(() -> {
            if (!has(Manifest.permission.CALL_PHONE)) {
                // permission milte hi call apne aap lagegi (MainActivity resumePending bulata hai)
                pendingTel = n;
                pendingSim = sim;
                ActivityCompat.requestPermissions(act, new String[]{
                        Manifest.permission.CALL_PHONE,
                        Manifest.permission.READ_CALL_LOG,
                        Manifest.permission.READ_PHONE_STATE
                }, 11);
                return;
            }
            Uri uri = Uri.fromParts("tel", n, null);
            try {
                TelecomManager tm = (TelecomManager) act.getSystemService(Context.TELECOM_SERVICE);
                Bundle extras = new Bundle();
                if (has(Manifest.permission.READ_PHONE_STATE)) {
                    List<PhoneAccountHandle> l = tm.getCallCapablePhoneAccounts();
                    if (l != null && l.size() > sim && sim >= 0) {
                        extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, l.get(sim));
                    }
                }
                tm.placeCall(uri, extras);
            } catch (Exception e) {
                try {
                    act.startActivity(new Intent(Intent.ACTION_CALL, uri));
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** SIM ke naam, usi order mein jisme dial() SIM chunta hai: ["Jio","Airtel"] */
    @JavascriptInterface
    public String sims() {
        JSONArray a = new JSONArray();
        try {
            if (has(Manifest.permission.READ_PHONE_STATE)) {
                TelecomManager tm = (TelecomManager) act.getSystemService(Context.TELECOM_SERVICE);
                List<PhoneAccountHandle> l = tm.getCallCapablePhoneAccounts();
                if (l != null) {
                    for (PhoneAccountHandle h : l) {
                        PhoneAccount pa = tm.getPhoneAccount(h);
                        CharSequence lb = pa == null ? null : pa.getLabel();
                        a.put(lb == null ? "" : lb.toString());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return a.toString();
    }

    /** Permission dialog ke baad: allow hua to ruki hui call lagao */
    public void resumePending() {
        final String t = pendingTel;
        final int s = pendingSim;
        pendingTel = null;
        if (t != null && has(Manifest.permission.CALL_PHONE)) dial(t, s);
    }

    private void reportLastCall() {
        if (!has(Manifest.permission.READ_CALL_LOG)) return;
        String num = "";
        int dur = 0;
        try (Cursor c = act.getContentResolver().query(
                CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.NUMBER, CallLog.Calls.DURATION},
                null, null, CallLog.Calls.DATE + " DESC")) {
            if (c != null && c.moveToFirst()) {
                num = c.getString(0) == null ? "" : c.getString(0).replaceAll("[^0-9+]", "");
                dur = c.getInt(1);
            }
        } catch (Exception ignored) {
        }
        final String js = "window.onCallEnd&&window.onCallEnd('" + num + "'," + dur + ")";
        web.post(() -> web.evaluateJavascript(js, null));
    }
}
