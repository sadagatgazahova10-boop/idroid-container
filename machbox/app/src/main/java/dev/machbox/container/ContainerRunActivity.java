// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen container execution screen hosting ContainerPanelView, DisplayLink,
 * PanelLink, AudioLink, and live kernel/GPU log inspection.
 */
public final class ContainerRunActivity extends AppCompatActivity implements PanelLink.Listener {
    static final String EXTRA_CONTAINER_ID = "container_id";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ContainerPanelView panelView;
    private TextView txtTitle;
    private TextView txtStatus;
    private ScrollView scrollLog;
    private TextView txtLog;

    private RuntimeManager runtime;
    private PanelLink panelLink;
    private AudioLink audioLink;
    private boolean logsVisible;

    private final Runnable logPoller = new Runnable() {
        @Override
        public void run() {
            if (logsVisible && runtime != null) {
                txtLog.setText(ContainerKernel.readLogs(runtime));
            }
            if (!isFinishing()) {
                mainHandler.postDelayed(this, 1000);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_container_run);

        panelView = findViewById(R.id.panel_view);
        txtTitle = findViewById(R.id.txt_run_title);
        txtStatus = findViewById(R.id.txt_run_status);
        scrollLog = findViewById(R.id.scroll_run_log);
        txtLog = findViewById(R.id.txt_run_log);
        MaterialButton btnLogs = findViewById(R.id.btn_run_logs);
        MaterialButton btnStop = findViewById(R.id.btn_run_stop);

        ContainerStore store = new ContainerStore(this);
        runtime = new RuntimeManager(this);

        String id = getIntent().getStringExtra(EXTRA_CONTAINER_ID);
        ContainerRecord record = store.findById(id);
        if (record == null) {
            finish();
            return;
        }

        txtTitle.setText(record.displayName);
        txtStatus.setText("Запуск контейнера…");

        btnLogs.setOnClickListener(v -> {
            logsVisible = !logsVisible;
            scrollLog.setVisibility(logsVisible ? View.VISIBLE : View.GONE);
            if (logsVisible) {
                txtLog.setText(ContainerKernel.readLogs(runtime));
            }
        });

        btnStop.setOnClickListener(v -> stopAndFinish());

        executor.execute(() -> {
            ContainerKernel.LaunchResult res = ContainerKernel.start(this, record, store, runtime);
            runOnUiThread(() -> {
                if (!res.started) {
                    txtStatus.setText("Ошибка: " + res.message);
                    logsVisible = true;
                    scrollLog.setVisibility(View.VISIBLE);
                    txtLog.setText(res.message + "\n\n" + ContainerKernel.readLogs(runtime));
                    return;
                }
                txtStatus.setText(res.message);
                panelLink = new PanelLink(this, res.gpuActive);
                panelView.attachPanelLink(panelLink);
                panelLink.start(res.panelPort);
                audioLink = new AudioLink();
                audioLink.start(res.panelPort + 1);
            });
        });

        mainHandler.postDelayed(logPoller, 1000);
    }

    private void stopAndFinish() {
        mainHandler.removeCallbacks(logPoller);
        if (panelLink != null) panelLink.stop();
        if (audioLink != null) audioLink.stop();
        executor.execute(ContainerKernel::stopAll);
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(logPoller);
        if (panelLink != null) panelLink.stop();
        if (audioLink != null) audioLink.stop();
        ContainerKernel.stopAll();
        executor.shutdownNow();
    }

    @Override
    public void onFrame(int width, int height, ByteBuffer pixels) {
        panelView.onSoftwareFrame(width, height, pixels);
    }

    @Override
    public void onPower(boolean on) {
        runOnUiThread(() -> panelView.setPower(on));
    }

    @Override
    public void onRefreshRate(int hz) {
        runOnUiThread(() -> panelView.setGuestRefreshRate(hz));
    }

    @Override
    public void onConnection(boolean connected) {
        runOnUiThread(() -> {
            if (connected) {
                txtStatus.setText("Контейнер подключён (активный дисплей)");
            } else if (!ContainerKernel.isAlive()) {
                txtStatus.setText("Контейнер завершил работу — откройте Логи");
            }
        });
    }
}
