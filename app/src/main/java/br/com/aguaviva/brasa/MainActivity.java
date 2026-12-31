package br.com.aguaviva.brasa;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import fi.iki.elonen.NanoHTTPD;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.util.Collections;

public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQUEST = 4107;
    private ValueCallback<Uri[]> fileCallback;
    private WebView web;
    private LanServer lanServer;
    private boolean lanServerStarted = false;
    private String lanServerError = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try {
            lanServer = new LanServer(this);
            lanServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
            lanServerStarted = true;
        } catch (Exception e) {
            lanServerError = e.getMessage() == null ? e.toString() : e.getMessage();
            android.util.Log.e("BrasaLAN", "Não foi possível iniciar o servidor local", e);
            lanServer = null;
        }
        web = new WebView(this);
        setContentView(web);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setBlockNetworkImage(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                    FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), FILE_CHOOSER_REQUEST);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });
        web.loadUrl(lanServerStarted ? "http://127.0.0.1:8765/" : "file:///android_asset/index.html");
        web.postDelayed(this::showLanAddress, 1200);
    }

    private void showLanAddress() {
        if (!lanServerStarted) {
            new AlertDialog.Builder(this)
                .setTitle("Falha ao iniciar a conexão local")
                .setMessage("O servidor do BRASA não conseguiu iniciar. Feche outros aplicativos que possam usar a porta 8765 e abra o Água-Viva novamente.\\n\\nDetalhe: " + lanServerError)
                .setPositiveButton("Entendi", null).show();
            return;
        }
        String ip = localIp();
        new AlertDialog.Builder(this)
            .setTitle("Servidor BRASA disponível")
            .setMessage("Mantenha este aplicativo aberto e conecte os outros aparelhos à mesma rede Wi-Fi ou ao roteador Wi-Fi deste celular.\\n\\nNo navegador deles, abra:\\nhttp://" + ip + ":8765\\n\\nO mestre cria a sala no aplicativo. Os jogadores entram pelo código.")
            .setPositiveButton("Entendi", null).show();
    }

    private String localIp() {
        try {
            java.util.List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            java.util.Collections.sort(all, (a, b) -> Integer.compare(interfacePriority(a), interfacePriority(b)));
            for (NetworkInterface ni : all) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return "IP-DO-CELULAR";
    }

    private int interfacePriority(NetworkInterface ni) {
        String n = ni.getName().toLowerCase(java.util.Locale.ROOT);
        String d = ni.getDisplayName().toLowerCase(java.util.Locale.ROOT);
        if (n.contains("wlan") || n.contains("ap") || n.contains("swlan") ||
                n.contains("softap") || d.contains("wi-fi") || d.contains("wifi")) return 0;
        if (n.contains("eth")) return 1;
        if (n.contains("rmnet") || n.contains("ccmni") || n.contains("pdp")) return 3;
        return 2;
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST && fileCallback != null) {
            Uri[] result = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }
    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
    @Override protected void onDestroy() {
        if (fileCallback != null) { fileCallback.onReceiveValue(null); fileCallback = null; }
        if (lanServer != null) lanServer.stop();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}