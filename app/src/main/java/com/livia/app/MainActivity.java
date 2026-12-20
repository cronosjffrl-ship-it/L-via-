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

    // A cada quanto tempo ela tem um pensamento (o "batimento" dela)
    private static final long THINK_EVERY = 60_000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout messages;
    private ScrollView scroll;
    private EditText input;
    private Button send;
    private TextView status;
    private TextView thoughtsView;
    private boolean showThoughts = false;
    private volatile boolean ready = false;
    private boolean busy = false;
    private boolean thinking = false;

    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            if (ready && !busy && !thinking) {
                thinking = true;
                worker.execute(() -> {
                    Brain.Thought t = Brain.think(getApplicationContext());
                    ui.post(() -> {
                        thinking = false;
                        if (t != null && t.speech != null) addBubble(t.speech, false);
                        updateThoughts();
                    });
                });
            }
            scheduleIdle();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        installCrashLogger();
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
                ui.post(() -> { renderHistory(); showLastCrash(); });
            } catch (Throwable e) {
                setStatus("Erro: " + e.getMessage());
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        Brain.appVisible = true;
        if (ready) { renderHistory(); updateThoughts(); } // mostra o que aconteceu com o app fechado
        scheduleIdle();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Brain.appVisible = false;
        ui.removeCallbacks(heartbeat); // tela apagada ou app fechado: ela descansa
    }

    /** Guarda o erro se o app fechar, para mostrar na próxima vez que abrir. */
    private void installCrashLogger() {
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        java.io.File crash = new java.io.File(getFilesDir(), "erro.txt");
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try (java.io.PrintWriter w = new java.io.PrintWriter(crash)) { e.printStackTrace(w); } catch (Exception ignored) {}
            if (old != null) old.uncaughtException(t, e);
        });
    }

    private void showLastCrash() {
        java.io.File crash = new java.io.File(getFilesDir(), "erro.txt");
        java.io.File flag = new java.io.File(getFilesDir(), "gerando.flag");
        String msg = null;
        try {
            if (crash.exists()) {
                String txt = new String(java.nio.file.Files.readAllBytes(crash.toPath()), StandardCharsets.UTF_8);
                msg = "⚠️ O app fechou da última vez. Erro:\n" + (txt.length() > 600 ? txt.substring(0, 600) : txt);
            } else if (flag.exists()) {
                msg = "⚠️ O app fechou da última vez enquanto a Lívia escrevia (erro no motor da IA).";
            }
        } catch (Exception ignored) {}
        crash.delete(); flag.delete();
        if (msg != null) addBubble(msg, false);
    }

    private void scheduleIdle() {
        ui.removeCallbacks(heartbeat);
        ui.postDelayed(heartbeat, THINK_EVERY);
    }

    private void updateThoughts() {
        if (!showThoughts) return;
        List<Brain.Msg> t = Brain.thoughtsSnapshot(getApplicationContext());
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, t.size() - 4); i < t.size(); i++) sb.append("💭 ").append(t.get(i).text).append("\n");
        thoughtsView.setText(sb.length() == 0 ? "💭 (ela ainda não pensou nada)" : sb.toString().trim());
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(14), dp(8), 0);
        TextView title = new TextView(this);
        title.setText("Lívia");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView peek = new TextView(this);
        peek.setText("💭");
        peek.setTextSize(22);
        peek.setPadding(dp(12), dp(4), dp(12), dp(4));
        top.addView(peek);
        root.addView(top);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#9A9AB0"));
        status.setTextSize(13);
        status.setPadding(dp(16), dp(2), dp(16), dp(10));
        root.addView(status);

        thoughtsView = new TextView(this);
        thoughtsView.setTextColor(Color.parseColor("#B8B0E8"));
        thoughtsView.setTextSize(13);
        thoughtsView.setTypeface(Typeface.defaultFromStyle(Typeface.ITALIC));
        thoughtsView.setBackground(round(Color.parseColor("#1C1A2E"), 12));
        thoughtsView.setPadding(dp(12), dp(8), dp(12), dp(8));
        thoughtsView.setVisibility(View.GONE);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(10); tp.rightMargin = dp(10); tp.bottomMargin = dp(6);
        root.addView(thoughtsView, tp);
        peek.setOnClickListener(v -> {
            showThoughts = !showThoughts;
            thoughtsView.setVisibility(showThoughts ? View.VISIBLE : View.GONE);
            updateThoughts();
        });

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
        ui.removeCallbacks(heartbeat);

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
