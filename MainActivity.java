package com.example.chess;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class MainActivity extends Activity {
    static final int PORT = 47555;
    private WebView web;
    private volatile int session;
    private ServerSocket server;
    private Socket peer;
    private PrintWriter out;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(this, "Android");
        web.loadUrl("file:///android_asset/chess.html");
        setContentView(web);
    }

    @Override
    protected void onDestroy() {
        close();
        super.onDestroy();
    }

    private void emit(int id, String type, String data) {
        runOnUiThread(() -> {
            if (id == session) web.evaluateJavascript(
                "lanEvent(" + JSONObject.quote(type) + "," + JSONObject.quote(data) + ")", null);
        });
    }

    @JavascriptInterface
    public synchronized void close() {
        session++;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        try { if (peer != null) peer.close(); } catch (IOException ignored) {}
        server = null;
        peer = null;
        out = null;
    }

    @JavascriptInterface
    public synchronized void send(String text) {
        if (out != null) out.println(text);
    }

    @JavascriptInterface
    public void host(String code, int color) {
        close();
        final int id = session;
        new Thread(() -> {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(PORT));
                synchronized (this) {
                    if (id != session) { s.close(); return; }
                    server = s;
                }
                while (id == session) {
                    Socket c = s.accept();
                    BufferedReader in;
                    try {
                        c.setSoTimeout(3000);
                        in = reader(c);
                        if (!code.equals(in.readLine())) { c.close(); continue; }
                        writer(c).println("OK " + (-color));
                    } catch (IOException e) { c.close(); continue; }
                    s.close();
                    play(id, c, in, color);
                    return;
                }
            } catch (IOException e) {
                emit(id, "error", "Не удалось создать игру.");
            }
        }).start();
    }

    @JavascriptInterface
    public void join(String code) {
        close();
        final int id = session;
        new Thread(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(64);
            CompletionService<Object[]> done = new ExecutorCompletionService<>(pool);
            int count = 0;
            try {
                for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (n.isLoopback() || !n.isUp()) continue;
                    for (InetAddress a : Collections.list(n.getInetAddresses())) {
                        if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                        byte[] base = a.getAddress();
                        for (int i = 1; i < 255; i++) {
                            byte[] ip = base.clone();
                            ip[3] = (byte) i;
                            done.submit(() -> probe(InetAddress.getByAddress(ip), code));
                            count++;
                        }
                    }
                }
                Object[] found = null;
                for (int i = 0; i < count; i++) {
                    Object[] r = null;
                    try { r = done.take().get(); } catch (ExecutionException ignored) {}
                    if (r == null) continue;
                    if (found == null) { found = r; break; }
                }
                if (found == null) emit(id, "error", "Игра не найдена. Проверьте цифры и точку доступа.");
                else play(id, (Socket) found[0], (BufferedReader) found[1], (Integer) found[2]);
            } catch (Exception e) {
                emit(id, "error", "Не удалось подключиться.");
            } finally {
                pool.shutdownNow();
            }
        }).start();
    }

    private Object[] probe(InetAddress ip, String code) {
        Socket c = new Socket();
        try {
            c.connect(new InetSocketAddress(ip, PORT), 900);
            c.setSoTimeout(3000);
            writer(c).println(code);
            BufferedReader in = reader(c);
            String line = in.readLine();
            if (line != null && line.startsWith("OK "))
                return new Object[]{c, in, Integer.parseInt(line.substring(3))};
            c.close();
        } catch (Exception e) {
            try { c.close(); } catch (IOException ignored) {}
        }
        return null;
    }

    private void play(int id, Socket c, BufferedReader in, int color) throws IOException {
        synchronized (this) {
            if (id != session) { c.close(); return; }
            peer = c;
            out = writer(c);
        }
        c.setSoTimeout(0);
        c.setTcpNoDelay(true);
        emit(id, "open", String.valueOf(color));
        try {
            String line;
            while ((line = in.readLine()) != null) emit(id, "move", line);
        } catch (IOException ignored) {}
        emit(id, "lost", "");
    }

    private static BufferedReader reader(Socket c) throws IOException {
        return new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket c) throws IOException {
        return new PrintWriter(new OutputStreamWriter(c.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
