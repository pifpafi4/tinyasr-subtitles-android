package com.tinyasr.overlay.testplayer;

import android.app.Activity;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.IOException;

/**
 * Development-only helper app (a separate package, so a separate UID): plays a
 * Russian speech sample as USAGE_MEDIA on a loop. AudioPlaybackCapture does not
 * capture an app's own playback, so this second app is used to verify the
 * overlay end-to-end on a device.
 */
public class MainActivity extends Activity {
    private MediaPlayer player;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status = new TextView(this);
        status.setText("Тестовый плеер\n\nИграет sample-ru (USAGE_MEDIA) по кругу.\n\n"
                + "1. Запустите субтитры в приложении «Субтитры поверх окон».\n"
                + "2. Вернитесь сюда — субтитры должны появиться поверх этого экрана.");
        status.setTextColor(Color.WHITE);
        status.setTextSize(18f);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(Color.rgb(20, 28, 42));
        status.setPadding(48, 48, 48, 48);
        setContentView(status);
    }

    @Override
    protected void onStart() {
        super.onStart();
        startPlayback();
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopPlayback();
    }

    private void startPlayback() {
        if (player != null) return;
        MediaPlayer mp = new MediaPlayer();
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
        mp.setAudioAttributes(attrs);
        try (AssetFileDescriptor afd = getAssets().openFd("sample-ru.m4a")) {
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            mp.setLooping(true);
            mp.prepare();
            mp.start();
            player = mp;
        } catch (IOException e) {
            mp.release();
            status.setText("Ошибка воспроизведения: " + e);
        }
    }

    private void stopPlayback() {
        if (player == null) return;
        try {
            player.stop();
        } catch (IllegalStateException ignored) {
        }
        player.release();
        player = null;
    }
}
