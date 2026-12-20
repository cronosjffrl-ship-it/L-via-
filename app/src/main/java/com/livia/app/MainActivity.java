package com.livia.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    // Personalidade da Lívia. Mude este texto para mudar o jeito dela.
    private static final String SYSTEM_PROMPT =
            "Você é a Lívia, uma inteligência artificial que roda direto no celular, sem internet. "
          + "Você fala português do Brasil de um jeito natural, simpático e descontraído. "
          + "Responda de forma clara e sem enrolar.";

    private static final int MAX_TOKENS = 400;
    private static final int BG = Color.parseColor("#121218");
    private static final int USER_BUBBLE = Color.parseColor("#6C4CE0");
    private static final int AI_BUBBLE = Color.parseColor("#26263A");

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String[]> history = new ArrayList<>();

    private LinearLayout messages;
    private ScrollView scroll;
    private EditText input;
    private Button send;
    private TextView status;
    private boolean ready = false, busy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        getWindow().setStatusBarColor(BG);
        buildUi();
        worker.execute(this::prepareModel);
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

    /** Copia o modelo de dentro do APK para a memória do celular e carrega. */
    private void prepareModel() {
        try {
            File model = new File(getFilesDir(), "model.gguf");
            long size = getAssets().openFd("model.gguf").getLength();
            if (!model.exists() || model.length() != size) {
                File tmp = new File(getFilesDir(), "model.tmp");
                try (InputStream in = getAssets().open("model.gguf");
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 20];
                    long done = 0; int r, lastPct = -1;
                    while ((r = in.read(buf)) > 0) {
                        out.write(buf, 0, r);
                        done += r;
                        int pct = (int) (done * 100 / size);
                        if (pct != lastPct) { lastPct = pct; setStatus("Instalando a Lívia: " + pct + "%"); }
                    }
                }
                if (!tmp.renameTo(model)) throw new Exception("não consegui salvar o modelo");
            }
            setStatus("Acordando a Lívia...");
            int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() - 2));
            if (!Llama.load(model.getAbsolutePath(), threads)) throw new Exception("não consegui carregar o modelo");
            ready = true;
            setStatus("Online no seu celular • sem internet");
            ui.post(() -> addBubble("Oi! Eu sou a Lívia. Como posso te ajudar?", false));
        } catch (Throwable e) {
            setStatus("Erro: " + e.getMessage());
        }
    }

    private void onSend() {
        if (busy) { Llama.stop(); return; }
        String text = input.getText().toString().trim();
        if (text.isEmpty() || !ready) return;
        input.setText("");
        addBubble(text, true);
        history.add(new String[]{"user", text});
        TextView bubble = addBubble("...", false);
        busy = true;
        send.setText("Parar");
        setStatus("Lívia está escrevendo...");

        worker.execute(() -> {
            StringBuilder reply = new StringBuilder();
            int result = -3;
            while (result == -3 && history.size() > 0) {
                result = Llama.generate(buildPrompt().getBytes(StandardCharsets.UTF_8), MAX_TOKENS, utf8 -> {
                    reply.append(new String(utf8, StandardCharsets.UTF_8));
                    String now = reply.toString();
                    ui.post(() -> { bubble.setText(now); scrollDown(); });
                });
                if (result == -3 && history.size() > 2) {
                    history.remove(0); history.remove(0); // esquece as mensagens mais antigas
                } else if (result == -3) break;
            }
            String finalText = reply.toString().trim();
            if (finalText.isEmpty()) finalText = result < 0 ? "Desculpa, tive um problema (" + result + ")." : "...";
            history.add(new String[]{"assistant", finalText});
            String shown = finalText;
            ui.post(() -> {
                bubble.setText(shown);
                busy = false;
                send.setText("Enviar");
                status.setText("Online no seu celular • sem internet");
            });
        });
    }

    /** Monta a conversa no formato que o modelo Qwen entende. */
    private String buildPrompt() {
        StringBuilder sb = new StringBuilder();
        sb.append("<|im_start|>system\n").append(SYSTEM_PROMPT).append("<|im_end|>\n");
        for (String[] m : history) {
            sb.append("<|im_start|>").append(m[0]).append('\n').append(m[1]).append("<|im_end|>\n");
        }
        sb.append("<|im_start|>assistant\n");
        return sb.toString();
    }
}
