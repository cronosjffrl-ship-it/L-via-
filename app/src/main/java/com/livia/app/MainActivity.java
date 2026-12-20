package com.livia.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int BG = Color.parseColor("#121218");
    private static final int USER_BUBBLE = Color.parseColor("#6C4CE0");
    private static final int AI_BUBBLE = Color.parseColor("#26263A");
    private static final String ONLINE = "Online no seu celular • sem internet";

    // Quanto tempo de silêncio até ela pensar em falar algo (vai aumentando se ninguém responde)
    private static final long[] IDLE_DELAYS = {90_000, 4 * 60_000, 10 * 60_000, 30 * 60_000};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout messages;
    private ScrollView scroll;
    private EditText input;
    private Button send;
    private TextView status;
    private volatile boolean ready = false;
    private boolean busy = false;
    private int idleStep = 0;

    private final Runnable idleThought = new Runnable() {
        @Override public void run() {
            if (!ready || busy) { scheduleIdle(); return; }
            worker.execute(() -> {
                String msg = Brain.think(getApplicationContext());
                if (msg != null) ui.post(() -> addBubble(msg, false));
            });
            idleStep = Math.min(idleStep + 1, IDLE_DELAYS.length - 1);
            scheduleIdle();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        getWindow().setStatusBarColor(BG);
        buildUi();
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        ThinkJob.schedule(this);
        worker.execute(() -> {
            try {
                Brain.ensureModel(getApplicationContext(), this::setStatus);
                ready = true;
                setStatus(ONLINE);
                ui.post(this::renderHistory);
            } catch (Throwable e) {
                setStatus("Erro: " + e.getMessage());
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        Brain.appVisible = true;
        if (ready) renderHistory(); // mostra o que ela mandou enquanto o app estava fechado
        idleStep = 0;
        scheduleIdle();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Brain.appVisible = false;
        ui.removeCallbacks(idleThought);
    }

    private void scheduleIdle() {
        ui.removeCallbacks(idleThought);
        ui.postDelayed(idleThought, IDLE_DELAYS[idleStep]);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);

        TextView title = new TextView(this);
        title.setText("Lívia");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(16), dp(14), dp(16), 0);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#9A9AB0"));
        status.setTextSize(13);
        status.setPadding(dp(16), dp(2), dp(16), dp(10));
        root.addView(status);

        scroll = new ScrollView(this);
        messages = new LinearLayout(this);
        messages.setOrientation(LinearLayout.VERTICAL);
        messages.setPadding(dp(10), dp(4), dp(10), dp(10));
        scroll.addView(messages);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(this);
        input.setHint("Fale com a Lívia...");
        input.setHintTextColor(Color.parseColor("#77778A"));
        input.setTextColor(Color.WHITE);
        input.setMaxLines(4);
        input.setBackground(round(AI_BUBBLE, 22));
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        bar.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        send = new Button(this);
        send.setText("Enviar");
        send.setTextColor(Color.WHITE);
        send.setBackground(round(USER_BUBBLE, 22));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        sp.leftMargin = dp(8);
        bar.addView(send, sp);
        root.addView(bar);

        send.setOnClickListener(v -> onSend());
        setContentView(root);
        setStatus("Preparando a Lívia (só na primeira vez demora)...");
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private void setStatus(String s) { ui.post(() -> status.setText(s)); }

    private void renderHistory() {
        if (busy) return;
        messages.removeAllViews();
        List<Brain.Msg> h = Brain.snapshot(getApplicationContext());
        if (h.isEmpty()) addBubble("Oi! Eu sou a Lívia. Como posso te ajudar?", false);
        for (Brain.Msg m : h) addBubble(m.text, m.role.equals("user"));
    }

    private TextView addBubble(String text, boolean user) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(16);
        t.setTextIsSelectable(true);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setBackground(round(user ? USER_BUBBLE : AI_BUBBLE, 18));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        lp.gravity = user ? Gravity.END : Gravity.START;
        if (user) lp.leftMargin = dp(48); else lp.rightMargin = dp(48);
        messages.addView(t, lp);
        scrollDown();
        return t;
    }

    private void scrollDown() { scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN)); }

    private void onSend() {
        if (busy) { Llama.stop(); return; }
        String text = input.getText().toString().trim();
        if (text.isEmpty() || !ready) return;
        input.setText("");
        addBubble(text, true);
        TextView bubble = addBubble("...", false);
        busy = true;
        send.setText("Parar");
        setStatus("Lívia está escrevendo...");
        idleStep = 0;
        ui.removeCallbacks(idleThought);

        worker.execute(() -> {
            StringBuilder live = new StringBuilder();
            String reply = Brain.reply(getApplicationContext(), text, utf8 -> {
                live.append(new String(utf8, StandardCharsets.UTF_8));
                String now = live.toString();
                ui.post(() -> { bubble.setText(now); scrollDown(); });
            });
            ui.post(() -> {
                bubble.setText(reply);
                busy = false;
                send.setText("Enviar");
                status.setText(ONLINE);
                scheduleIdle();
            });
        });
    }
}
