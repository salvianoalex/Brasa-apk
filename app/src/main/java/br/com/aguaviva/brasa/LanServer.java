package br.com.aguaviva.brasa;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoWSD;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;

public class LanServer extends NanoWSD {
    private static final String TAG = "BrasaLAN";
    private final Context context;
    private final Object lock = new Object();
    private final Map<String, JSONObject> docs = new ConcurrentHashMap<>();
    private final Map<String, CopyOnWriteArraySet<Peer>> watchers = new ConcurrentHashMap<>();
    private final CopyOnWriteArraySet<Peer> peers = new CopyOnWriteArraySet<>();
    private final AtomicLong ids = new AtomicLong(1);

    public LanServer(Context context) throws IOException {
        super("0.0.0.0", 8765);
        this.context = context.getApplicationContext();
        load();
    }

    private void load() {
        try (InputStream in = context.openFileInput("brasa-lan-db.json")) {
            byte[] b = new byte[in.available()];
            int n = in.read(b);
            JSONObject root = new JSONObject(new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8));
            JSONArray names = root.names();
            if (names != null) for (int i=0;i<names.length();i++) {
                String k=names.getString(i); docs.put(k, root.getJSONObject(k));
            }
        } catch (Exception ignored) {}
    }

    private void persist() {
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String,JSONObject> e : docs.entrySet()) root.put(e.getKey(), e.getValue());
            try (java.io.FileOutputStream out = context.openFileOutput("brasa-lan-db.json", Context.MODE_PRIVATE)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) { Log.e(TAG, "persist", e); }
    }

    @Override protected WebSocket openWebSocket(IHTTPSession handshake) { return new Peer(handshake); }

    @Override protected Response serveHttp(IHTTPSession session) {
        String uri = session.getUri();
        if ("/health".equals(uri)) return newFixedLengthResponse(Response.Status.OK, "text/plain", "BRASA LAN OK");
        if ("/".equals(uri) || "/index.html".equals(uri)) {
            try (InputStream in = context.getAssets().open("index.html")) {
                byte[] b = new byte[in.available()]; int n=in.read(b);
                return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8",
                        new String(b,0,Math.max(0,n),StandardCharsets.UTF_8));
            } catch (IOException e) {
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Arquivo do jogo indisponível");
            }
        }
        return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found");
    }

    private JSONObject snapshot(String path) throws JSONException {
        JSONObject result = new JSONObject();
        JSONArray arr = new JSONArray();
        String prefix = path.endsWith("/") ? path : path + "/";
        for (Map.Entry<String,JSONObject> e : docs.entrySet()) {
            String k=e.getKey();
            if (!k.startsWith(prefix)) continue;
            String tail=k.substring(prefix.length());
            if (tail.isEmpty() || tail.contains("/")) continue;
            JSONObject item=new JSONObject(); item.put("id",tail); item.put("data",e.getValue()); arr.put(item);
        }
        result.put("docs",arr); return result;
    }

    private void notifyPath(String docPath) {
        int cut=docPath.lastIndexOf('/');
        if (cut<1) return;
        String collection=docPath.substring(0,cut);
        CopyOnWriteArraySet<Peer> set=watchers.get(collection);
        if (set==null) return;
        try {
            JSONObject packet=new JSONObject(); packet.put("event","snapshot"); packet.put("path",collection);
            packet.put("docs",snapshot(collection).getJSONArray("docs"));
            String payload=packet.toString();
            for (Peer p:set) try { p.send(payload); } catch(Exception ignored) {}
        } catch(Exception e) { Log.e(TAG,"notify",e); }
    }

    private class Peer extends WebSocket {
        private final IHTTPSession handshake;
        Peer(IHTTPSession handshake) { super(handshake); this.handshake=handshake; }
        @Override protected void onOpen() { peers.add(this); }
        @Override protected void onClose(WebSocketFrame.CloseCode code, String reason, boolean initiatedByRemote) {
            peers.remove(this);
            for (CopyOnWriteArraySet<Peer> set:watchers.values()) set.remove(this);
        }
        @Override protected void onMessage(WebSocketFrame frame) {
            try {
                JSONObject req=new JSONObject(frame.getTextPayload());
                String op=req.optString("op"), path=req.optString("path"), id=req.optString("id");
                JSONObject reply=new JSONObject(); reply.put("id",id); reply.put("ok",true);
                if ("watch".equals(op)) {
                    watchers.computeIfAbsent(path,k->new CopyOnWriteArraySet<>()).add(this);
                    JSONObject snap=snapshot(path); reply.put("docs",snap.getJSONArray("docs"));
                } else if ("unwatch".equals(op)) {
                    CopyOnWriteArraySet<Peer> set=watchers.get(path); if(set!=null)set.remove(this);
                } else if ("getDoc".equals(op)) {
                    JSONObject data=docs.get(path); reply.put("exists",data!=null);
                    if(data!=null)reply.put("data",data);
                } else if ("getCollection".equals(op)) {
                    JSONObject snap=snapshot(path); reply.put("docs",snap.getJSONArray("docs"));
                } else if ("set".equals(op)) {
                    JSONObject data=req.optJSONObject("data"); if(data==null)data=new JSONObject();
                    synchronized(lock){docs.put(path,new JSONObject(data.toString()));persist();}
                    reply.put("written",true); notifyPath(path);
                } else if ("delete".equals(op)) {
                    synchronized(lock){docs.remove(path);persist();}
                    reply.put("written",true); notifyPath(path);
                } else {
                    reply.put("ok",false); reply.put("error","Operação desconhecida");
                }
                send(reply.toString());
            } catch(Exception e) {
                try { JSONObject err=new JSONObject();err.put("ok",false);err.put("error",e.getMessage());send(err.toString()); }
                catch(Exception ignored) {}
            }
        }
        @Override protected void onPong(WebSocketFrame frame) {}
        @Override protected void onException(IOException e) { Log.w(TAG,"socket",e); }
    }
}