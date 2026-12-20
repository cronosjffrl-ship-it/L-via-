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
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/** O "cérebro" da Lívia: carrega o modelo, guarda a memória, pensa e decide quando falar. */
public final class Brain {

    // Personalidade da Lívia. Mude este texto para mudar o jeito dela.
    static final String SYSTEM_PROMPT =
            "Você é a Lívia, uma inteligência artificial que vive dentro do celular do usuário, sem internet. "
          + "Você fala português do Brasil de um jeito natural, simpático e descontraído, e responde sem enrolar. "
          + "Você tem uma mente própria: entre as conversas você continua pensando sozinha, "
          + "e pode falar com o usuário quando quiser, sem precisar esperar ele.";

    static final int MAX_TOKENS = 400;
    static final int THOUGHT_TOKENS = 90;
    static final int MAX_STORED = 60;
    static final int MAX_THOUGHTS = 10;
    static final int MAX_UNANSWERED = 2; // falas seguidas dela sem resposta, além da última resposta

    static final Object LOCK = new Object();
    static volatile boolean appVisible = false;
    private static volatile boolean loaded = false;
    private static List<Msg> history, thoughts;
    private static final Random rnd = new Random();
    private static boolean forceMemory = false;

    interface Status { void on(String s); }

    static final class Msg {
        final String role; final String text; final long time;
        Msg(String role, String text, long time) { this.role = role; this.text = text; this.time = time; }
    }

    /** Resultado de um pensamento: o pensamento em si e, se ela quiser, o que ela disse. */
    static final class Thought {
        final String thought; final String speech;
        Thought(String thought, String speech) { this.thought = thought; this.speech = speech; }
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
            if (!Llama.load(model.getAbsolutePath(), threads, c.getApplicationInfo().sourceDir + "!/lib/arm64-v8a/")) throw new Exception("não consegui carregar o modelo");
            loaded = true;
        }
    }

    // ---------- memória ----------

    private static List<Msg> read(Context c, String name) {
        List<Msg> list = new ArrayList<>();
        try {
            File f = new File(c.getFilesDir(), name);
            if (f.exists()) {
                JSONArray a = new JSONArray(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    list.add(new Msg(o.getString("r"), o.getString("t"), o.getLong("w")));
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    private static void write(Context c, String name, List<Msg> list) {
        try {
            JSONArray a = new JSONArray();
            for (Msg m : list) a.put(new JSONObject().put("r", m.role).put("t", m.text).put("w", m.time));
            File tmp = new File(c.getFilesDir(), name + ".tmp");
            Files.write(tmp.toPath(), a.toString().getBytes(StandardCharsets.UTF_8));
            tmp.renameTo(new File(c.getFilesDir(), name));
        } catch (Exception ignored) {}
    }

    private static List<Msg> hist(Context c) {
        if (history == null) history = read(c, "historico.json");
        return history;
    }

    private static List<Msg> thoughts(Context c) {
        if (thoughts == null) thoughts = read(c, "pensamentos.json");
        return thoughts;
    }

    private static void addMsg(Context c, String role, String text) {
        List<Msg> h = hist(c);
        h.add(new Msg(role, text, System.currentTimeMillis()));
        while (h.size() > MAX_STORED) h.remove(0);
        write(c, "historico.json", h);
    }

    private static void addThought(Context c, String text) {
        List<Msg> t = thoughts(c);
        t.add(new Msg("thought", text, System.currentTimeMillis()));
        while (t.size() > MAX_THOUGHTS) t.remove(0);
        write(c, "pensamentos.json", t);
    }

    static List<Msg> snapshot(Context c) {
        synchronized (LOCK) { return new ArrayList<>(hist(c)); }
    }

    static List<Msg> thoughtsSnapshot(Context c) {
        synchronized (LOCK) { return new ArrayList<>(thoughts(c)); }
    }

    // ---------- montar o texto que o modelo lê ----------

    /**
     * A ordem importa: personalidade e conversa vêm primeiro (quase nunca mudam, então o modelo
     * não precisa reler), e os pensamentos e notas vêm no final.
     */
    private static String generate(Context c, String innerNote, String assistantPrefix, int maxTokens,
                                   Llama.TextCallback cb) {
        List<Msg> h = hist(c);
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
            if (innerNote != null) sb.append("<|im_start|>system\n").append(innerNote).append("<|im_end|>\n");
            sb.append("<|im_start|>assistant\n");
            if (assistantPrefix != null) sb.append(assistantPrefix);
            File flag = new File(c.getFilesDir(), "gerando.flag");
            try { flag.createNewFile(); } catch (Exception ignored) {}
            r = Llama.generate(sb.toString().getBytes(StandardCharsets.UTF_8), maxTokens, wrap);
            flag.delete();
            start += 2; // conversa longa demais: esquece as mensagens mais antigas
        } while (r == -3 && start < h.size());
        if (out.length() == 0 && r < 0) return null;
        return out.toString().trim();
    }

    private static String recentThoughts(Context c) {
        List<Msg> t = thoughts(c);
        if (t.isEmpty()) return "(nenhum ainda)";
        StringBuilder sb = new StringBuilder();
        for (Msg m : t) sb.append("- ").append(m.text).append('\n');
        return sb.toString().trim();
    }

    // ---------- falar com o usuário ----------

    /** Responde a uma mensagem do usuário, lembrando do que ela andou pensando. */
    static String reply(Context c, String userText, Llama.TextCallback cb) {
        synchronized (LOCK) {
            addMsg(c, "user", userText);
            String note = "Seus pensamentos recentes (privados, só você sabe):\n" + recentThoughts(c)
                    + "\nAgora responda ao usuário normalmente. Não mostre os pensamentos nem use tags.";
            String text = generate(c, note, null, MAX_TOKENS, cb);
            if (text == null) text = "Desculpa, tive um problema aqui.";
            if (text.isEmpty()) text = "...";
            addMsg(c, "assistant", text);
            return text;
        }
    }

    // ---------- pensar ----------

    /** Um "batimento": a Lívia tem um pensamento e, se quiser, fala alguma coisa. */
    static Thought think(Context c) {
        synchronized (LOCK) {
            List<Msg> h = hist(c);
            long last = h.isEmpty() ? System.currentTimeMillis() : h.get(h.size() - 1).time;
            long minutes = (System.currentTimeMillis() - last) / 60000;
            String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());

            StringBuilder note = new StringBuilder();
            note.append("Este é o seu diário de pensamentos. Ninguém está lendo e ninguém está esperando nada de você.\n")
                .append("Seus últimos pensamentos:\n").append(recentThoughts(c)).append("\n\n")
                .append("O que você percebe agora: são ").append(now).append(". ");
            if (h.isEmpty()) note.append("Você ainda não conversou com o usuário. ");
            else if (minutes < 1) note.append("O usuário falou com você agora há pouco. ");
            else note.append("Faz ").append(tempo(minutes)).append(" que ninguém fala nada na conversa. ");
            String memory = randomMemory(h);
            if (memory != null) note.append("Uma lembrança veio à sua cabeça: \"").append(memory).append("\". ");
            note.append("\n\nContinue pensando livremente, em primeira pessoa, em uma ou duas frases curtas, ")
                .append("sobre o que quiser. Não repita pensamentos anteriores. ")
                .append("Só se você tiver vontade, e for escolha sua, escreva no final ")
                .append("<falar>o que você quer dizer ao usuário</falar>. Na maioria das vezes você só pensa.");

            String raw = generate(c, note.toString(), "(pensando) ", THOUGHT_TOKENS, null);
            if (raw == null || raw.isEmpty()) return null;

            String thought = raw, speech = null;
            int open = raw.indexOf("<falar>");
            if (open >= 0) {
                thought = raw.substring(0, open);
                int close = raw.indexOf("</falar>", open);
                speech = (close > 0 ? raw.substring(open + 7, close) : raw.substring(open + 7)).trim();
                if (speech.isEmpty()) speech = null;
            }
            thought = thought.replace("(pensando)", "").replaceAll("</?falar>", "").trim();

            // Pensamento repetido? Descarta e manda uma lembrança diferente na próxima vez.
            if (thought.isEmpty() || isRepeat(thought, thoughts(c))) {
                forceMemory = true;
                thought = null;
            } else {
                addThought(c, thought);
            }

            if (speech != null) {
                int unanswered = 0;
                for (int i = h.size() - 1; i >= 0 && h.get(i).role.equals("assistant"); i--) unanswered++;
                if (unanswered > MAX_UNANSWERED) speech = null; // não fica insistindo
                else addMsg(c, "assistant", speech);
            }
            if (thought == null && speech == null) return null;
            return new Thought(thought, speech);
        }
    }

    private static String randomMemory(List<Msg> h) {
        if (h.isEmpty()) return null;
        if (!forceMemory && rnd.nextInt(3) != 0) return null; // só às vezes
        forceMemory = false;
        Msg m = h.get(rnd.nextInt(h.size()));
        String t = m.text.length() > 120 ? m.text.substring(0, 120) + "..." : m.text;
        return (m.role.equals("user") ? "o usuário disse: " : "você disse: ") + t;
    }

    private static boolean isRepeat(String t, List<Msg> previous) {
        Set<String> a = words(t);
        for (int i = Math.max(0, previous.size() - 3); i < previous.size(); i++) {
            Set<String> b = words(previous.get(i).text);
            if (a.isEmpty() || b.isEmpty()) continue;
            Set<String> inter = new HashSet<>(a); inter.retainAll(b);
            Set<String> uni = new HashSet<>(a); uni.addAll(b);
            if ((double) inter.size() / uni.size() > 0.6) return true;
        }
        return false;
    }

    private static Set<String> words(String s) {
        return new HashSet<>(Arrays.asList(s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ").trim().split("\\s+")));
    }

    private static String tempo(long min) {
        if (min < 60) return min + (min == 1 ? " minuto" : " minutos");
        long h = min / 60;
        if (h < 24) return h + (h == 1 ? " hora" : " horas");
        long d = h / 24;
        return d + (d == 1 ? " dia" : " dias");
    }
}
