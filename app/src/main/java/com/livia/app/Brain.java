package com.livia.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** O "cérebro" da Lívia: carrega o modelo, guarda a memória da conversa e decide quando falar. */
public final class Brain {

    // Personalidade da Lívia. Mude este texto para mudar o jeito dela.
    static final String SYSTEM_PROMPT =
            "Você é a Lívia, uma inteligência artificial que vive dentro do celular do usuário, sem internet. "
          + "Você fala português do Brasil de um jeito natural, simpático e descontraído, e responde sem enrolar. "
          + "Você tem vontade própria: às vezes puxa assunto sozinha, conta o que está pensando, "
          + "faz perguntas ou sente falta do usuário quando ele some.";

    static final int MAX_TOKENS = 400;
    static final int MAX_STORED = 60;
    static final int MAX_UNANSWERED = 2; // no máximo 2 mensagens seguidas sem resposta

    static final Object LOCK = new Object();
    static volatile boolean appVisible = false;
    private static volatile boolean loaded = false;
    private static List<Msg> history;

    interface Status { void on(String s); }

    static final class Msg {
        final String role; final String text; final long time;
        Msg(String role, String text, long time) { this.role = role; this.text = text; this.time = time; }
    }

    private Brain() {}

    // ---------- modelo ----------

    static void ensureModel(Context c, Status st) throws Exception {
        synchronized (LOCK) {
            if (loaded) return;
            File model = new File(c.getFilesDir(), "model.gguf");
            long size = c.getAssets().openFd("model.gguf").getLength();
            if (!model.exists() || model.length() != size) {
                File tmp = new File(c.getFilesDir(), "model.tmp");
                try (InputStream in = c.getAssets().open("model.gguf");
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 20];
                    long done = 0; int r, lastPct = -1;
                    while ((r = in.read(buf)) > 0) {
                        out.write(buf, 0, r);
                        done += r;
                        int pct = (int) (done * 100 / size);
                        if (pct != lastPct) { lastPct = pct; st.on("Instalando a Lívia: " + pct + "%"); }
                    }
                }
                if (!tmp.renameTo(model)) throw new Exception("não consegui salvar o modelo");
            }
            st.on("Acordando a Lívia...");
            int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() - 2));
            if (!Llama.load(model.getAbsolutePath(), threads)) throw new Exception("não consegui carregar o modelo");
            loaded = true;
        }
    }

    // ---------- memória ----------

    private static File historyFile(Context c) { return new File(c.getFilesDir(), "historico.json"); }

    private static List<Msg> hist(Context c) {
        if (history != null) return history;
        history = new ArrayList<>();
        try {
            File f = historyFile(c);
            if (f.exists()) {
                JSONArray a = new JSONArray(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    history.add(new Msg(o.getString("r"), o.getString("t"), o.getLong("w")));
                }
            }
        } catch (Exception ignored) {}
        return history;
    }

    private static void add(Context c, String role, String text) {
        List<Msg> h = hist(c);
        h.add(new Msg(role, text, System.currentTimeMillis()));
        while (h.size() > MAX_STORED) h.remove(0);
        try {
            JSONArray a = new JSONArray();
            for (Msg m : h) a.put(new JSONObject().put("r", m.role).put("t", m.text).put("w", m.time));
            File tmp = new File(c.getFilesDir(), "historico.tmp");
            Files.write(tmp.toPath(), a.toString().getBytes(StandardCharsets.UTF_8));
            tmp.renameTo(historyFile(c));
        } catch (Exception ignored) {}
    }

    static List<Msg> snapshot(Context c) {
        synchronized (LOCK) { return new ArrayList<>(hist(c)); }
    }

    // ---------- pensar e falar ----------

    private static String generate(List<Msg> h, String secretNote, Llama.TextCallback cb) {
        StringBuilder out = new StringBuilder();
        Llama.TextCallback wrap = utf8 -> {
            out.append(new String(utf8, StandardCharsets.UTF_8));
            if (cb != null) cb.onText(utf8);
        };
        int start = 0, r;
        do {
            StringBuilder sb = new StringBuilder();
            sb.append("<|im_start|>system\n").append(SYSTEM_PROMPT).append("<|im_end|>\n");
            for (int i = start; i < h.size(); i++) {
                Msg m = h.get(i);
                sb.append("<|im_start|>").append(m.role).append('\n').append(m.text).append("<|im_end|>\n");
            }
            if (secretNote != null) sb.append("<|im_start|>system\n").append(secretNote).append("<|im_end|>\n");
            sb.append("<|im_start|>assistant\n");
            r = Llama.generate(sb.toString().getBytes(StandardCharsets.UTF_8), MAX_TOKENS, wrap);
            start += 2; // conversa longa demais: esquece as mensagens mais antigas
        } while (r == -3 && start < h.size());
        String text = out.toString().trim();
        if (text.isEmpty() && r < 0) text = "Desculpa, tive um problema (" + r + ").";
        return text;
    }

    /** Responde a uma mensagem do usuário. */
    static String reply(Context c, String userText, Llama.TextCallback cb) {
        synchronized (LOCK) {
            add(c, "user", userText);
            String text = generate(hist(c), null, cb);
            if (text.isEmpty()) text = "...";
            add(c, "assistant", text);
            return text;
        }
    }

    /** A Lívia decide sozinha se quer falar alguma coisa agora. Devolve null se ela preferir ficar quieta. */
    static String think(Context c) {
        synchronized (LOCK) {
            List<Msg> h = hist(c);
            int unanswered = 0;
            for (int i = h.size() - 1; i >= 0 && h.get(i).role.equals("assistant"); i--) unanswered++;
            if (unanswered > MAX_UNANSWERED) return null;

            long last = h.isEmpty() ? System.currentTimeMillis() : h.get(h.size() - 1).time;
            long minutes = Math.max(1, (System.currentTimeMillis() - last) / 60000);
            String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
            String note = "(Nota secreta, o usuário não vê isto.) Agora são " + now + ". "
                    + "Faz " + tempo(minutes) + " que ninguém fala nada na conversa. "
                    + "Você é livre para decidir: se quiser, mande uma mensagem por conta própria "
                    + "(puxar assunto, contar o que está pensando, comentar algo, chamar o usuário). "
                    + "Se preferir ficar quieta, responda somente: [silêncio]";

            String text = generate(h, note, null);
            String low = text.toLowerCase(Locale.ROOT);
            if (text.isEmpty() || low.startsWith("[sil") || low.startsWith("sil") || low.contains("[silêncio]")
                    || text.startsWith("Desculpa, tive um problema")) return null;
            add(c, "assistant", text);
            return text;
        }
    }

    private static String tempo(long min) {
        if (min < 60) return min + (min == 1 ? " minuto" : " minutos");
        long h = min / 60;
        if (h < 24) return h + (h == 1 ? " hora" : " horas");
        long d = h / 24;
        return d + (d == 1 ? " dia" : " dias");
    }
}
