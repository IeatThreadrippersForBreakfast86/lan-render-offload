package org.lanrender.offlinekit;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_PICK = 100;
    private static final int REQ_NOTIFY = 101;

    private TextView statusView;
    private TextView detailView;
    private ProgressBar progressBar;
    private Button createButton;
    private Button cancelButton;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poller = new Runnable() {
        public void run() {
            updateUi();
            if (KitState.running || KitState.launching) {
                handler.postDelayed(this, 500);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        updateUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poller);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.parseColor("#F7F9F7"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(22);
        root.setPadding(p, p, p, p);
        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("LAN Render offline kit");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#1B5E20"));
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText("Your Lubuntu laptop has no internet. This app downloads Minecraft 1.21.1, NeoForge 21.1.268, assets, Java 21 and LanRender 0.2.0 on this phone, then writes one ZIP (about 1 GB).\n\n"
                + "1. Tap Create kit ZIP and choose a place, for example Downloads.\n"
                + "2. Keep Wi-Fi on and keep this app open or in the background until the ZIP is saved.\n"
                + "3. Copy the ZIP to the Windows 11 PC, unzip it, then double-click START-HERE.bat.\n"
                + "4. On the Lubuntu laptop (A8), run the one-line pairing command shown in the Windows 11 PC window.\n\n"
                + "The ZIP holds the offline Prism package for the Lubuntu laptop, the Windows package server, the LanRender receiver and the mod. The Lubuntu laptop needs no internet. It builds the last few NeoForge files locally with Java 21.");
        intro.setTextSize(14);
        intro.setTextColor(Color.parseColor("#263238"));
        intro.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.topMargin = dp(12);
        root.addView(intro, ip);

        statusView = new TextView(this);
        statusView.setTextSize(18);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        statusView.setTextColor(Color.parseColor("#1B5E20"));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(20);
        root.addView(statusView, sp);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
        pp.topMargin = dp(8);
        root.addView(progressBar, pp);

        detailView = new TextView(this);
        detailView.setTextSize(14);
        detailView.setTextColor(Color.parseColor("#37474F"));
        detailView.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams dp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp1.topMargin = dp(10);
        root.addView(detailView, dp1);

        createButton = new Button(this);
        createButton.setText("Create kit ZIP");
        createButton.setAllCaps(false);
        createButton.setTextSize(16);
        createButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                onStartClicked();
            }
        });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        bp.topMargin = dp(18);
        root.addView(createButton, bp);

        cancelButton = new Button(this);
        cancelButton.setText("Cancel");
        cancelButton.setAllCaps(false);
        cancelButton.setTextSize(16);
        cancelButton.setVisibility(View.GONE);
        cancelButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                KitState.cancelRequested = true;
                cancelButton.setEnabled(false);
                cancelButton.setText("Cancelling...");
            }
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        cp.topMargin = dp(8);
        root.addView(cancelButton, cp);

        TextView note = new TextView(this);
        note.setText("Downloads come from Prism, Mojang, NeoForge and Adoptium. No account is needed. Nothing is uploaded.");
        note.setTextSize(12);
        note.setTextColor(Color.parseColor("#607D8B"));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(16);
        root.addView(note, np);
        return scroll;
    }

    private void onStartClicked() {
        if (KitState.running) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            return;
        }
        launchPicker();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFY) {
            launchPicker();
        }
    }

    private void launchPicker() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, "lanrender-offline-kit.zip");
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            statusView.setText("No file manager found.");
            detailView.setText("Install a file manager (Files) so the app can save the ZIP, then try again.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        KitState.reset();
        KitState.launching = true;
        KitState.phase = "Starting...";
        Intent svc = new Intent(this, KitService.class);
        svc.setAction(KitService.ACTION_START);
        svc.setData(uri);
        try {
            startForegroundService(svc);
        } catch (Exception e) {
            KitState.finishError("Could not start the download service: " + e.getMessage());
        }
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    private void updateUi() {
        if (statusView == null) {
            return;
        }
        if (KitState.running || KitState.launching) {
            statusView.setText("Working...");
            progressBar.setVisibility(View.VISIBLE);
            if (KitState.totalBytes > 0) {
                progressBar.setIndeterminate(false);
                int permille = (int) Math.min(1000L, (KitState.doneBytes * 1000L) / KitState.totalBytes);
                progressBar.setProgress(permille);
            } else {
                progressBar.setIndeterminate(true);
            }
            StringBuilder sb = new StringBuilder();
            sb.append(KitState.phase.isEmpty() ? "Starting..." : KitState.phase);
            if (KitState.totalFiles > 0) {
                sb.append("\n").append(KitState.doneFiles).append(" / ").append(KitState.totalFiles).append(" files");
            }
            if (KitState.totalBytes > 0) {
                sb.append("\n").append(mib(KitState.doneBytes)).append(" / ").append(mib(KitState.totalBytes)).append(" MiB downloaded");
            }
            if (KitState.cancelRequested) {
                sb.append("\n\nCancelling...");
            } else if (KitState.launching) {
                sb.append("\n\nStarting the download...");
            } else {
                sb.append("\n\nKeep Wi-Fi on. Keep this app open or in the background. Do not close it.");
            }
            detailView.setText(sb.toString());
            createButton.setEnabled(false);
            cancelButton.setVisibility(View.VISIBLE);
            cancelButton.setEnabled(!KitState.cancelRequested && !KitState.launching);
            cancelButton.setText(KitState.cancelRequested ? "Cancelling..." : "Cancel");
        } else if (KitState.finished) {
            progressBar.setIndeterminate(false);
            progressBar.setVisibility(View.VISIBLE);
            if (KitState.success) {
                statusView.setText("Kit ZIP saved.");
                progressBar.setProgress(1000);
                detailView.setText("Copy lanrender-offline-kit.zip to the Windows 11 PC.\n\n"
                        + "1. Unzip the whole ZIP.\n"
                        + "2. Double-click START-HERE.bat and keep the window open.\n"
                        + "3. On the Lubuntu laptop (A8, same LAN), run the one-line pairing command shown in the Windows 11 PC window.\n\n"
                        + "The Lubuntu laptop needs no internet. README.txt in the ZIP has the full steps.");
            } else {
                statusView.setText("Kit ZIP was not created.");
                detailView.setText(KitState.error + "\n\nCheck Wi-Fi and free space, then tap Create kit ZIP again.");
            }
            createButton.setEnabled(true);
            createButton.setText("Create kit ZIP again");
            cancelButton.setVisibility(View.GONE);
        } else {
            statusView.setText("Ready.");
            progressBar.setVisibility(View.GONE);
            progressBar.setIndeterminate(false);
            detailView.setText("Tap Create kit ZIP, then choose where to save it (for example Downloads).\n\nThe ZIP is about 1 GB. The phone needs Wi-Fi and extra free space for the temporary download files.");
            createButton.setEnabled(true);
            createButton.setText("Create kit ZIP");
            cancelButton.setVisibility(View.GONE);
        }
    }

    private static String mib(long bytes) {
        return String.format(Locale.US, "%.0f", bytes / 1048576.0);
    }
}
