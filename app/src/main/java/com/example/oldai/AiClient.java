package com.example.oldai;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Запросы к Gemini и DeepSeek напрямую с телефона. */
final class AiClient {

    static final String GEMINI_HOST = "generativelanguage.googleapis.com";
    static final String DEEPSEEK_HOST = "api.deepseek.com";

    private static final String SYSTEM_PROMPT =
            "Отвечай на языке собеседника, кратко и по делу: экран у него маленький. "
                    + "Если на фото задача, текст или предмет — разберись и объясни.";
    private static final String DEFAULT_PHOTO_PROMPT =
            "Что на этом фото? Опиши и, если там задача или текст, реши или переведи.";

    private final CertVerifier verifier;
    /** Адрес прокси (например oldai.name.workers.dev) или пусто — тогда напрямую в Google. */
    private final String proxyHost;
    private final String proxyPass;

    AiClient(CertVerifier verifier) {
        this(verifier, "", "");
    }

    AiClient(CertVerifier verifier, String proxyHost, String proxyPass) {
        this.verifier = verifier;
        this.proxyHost = cleanHost(proxyHost);
        this.proxyPass = proxyPass == null ? "" : proxyPass.trim();
    }

    /** Оставляет только имя сайта: убирает https://, путь и пробелы. */
    static String cleanHost(String h) {
        if (h == null) {
            return "";
        }
        h = h.trim();
        int i = h.indexOf("://");
        if (i >= 0) {
            h = h.substring(i + 3);
        }
        int slash = h.indexOf('/');
        if (slash >= 0) {
            h = h.substring(0, slash);
        }
        return h.replaceAll("[^A-Za-z0-9.-]", "");
    }

    private String geminiHost() {
        return proxyHost.length() > 0 ? proxyHost : GEMINI_HOST;
    }

    /** Заголовки Gemini: ключ (если он есть) и пароль прокси (если он задан). */
    private String[] geminiHeaders(String key, boolean json) {
        List<String> h = new ArrayList<String>();
        if (key != null && key.length() > 0) {
            h.add("x-goog-api-key");
            h.add(key);
        }
        if (proxyHost.length() > 0 && proxyPass.length() > 0) {
            h.add("x-proxy-pass");
            h.add(proxyPass);
        }
        if (json) {
            h.add("Content-Type");
            h.add("application/json; charset=UTF-8");
        }
        return h.toArray(new String[h.size()]);
    }

    // ---------- Gemini ----------

    /** history: пары {"user"|"model", текст} */
    String gemini(String key, String model, List<String[]> history, String prompt, byte[] jpeg)
            throws Exception {
        JSONArray contents = new JSONArray();
        for (String[] m : history) {
            contents.put(new JSONObject().put("role", m[0])
                    .put("parts", new JSONArray().put(new JSONObject().put("text", m[1]))));
        }
        JSONArray parts = new JSONArray();
        if (jpeg != null) {
            JSONObject inline = new JSONObject();
            inline.put("mime_type", "image/jpeg");
            inline.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            parts.put(new JSONObject().put("inline_data", inline));
        }
        parts.put(new JSONObject().put("text", prompt.length() == 0 ? DEFAULT_PHOTO_PROMPT : prompt));
        contents.put(new JSONObject().put("role", "user").put("parts", parts));

        JSONObject root = new JSONObject();
        root.put("contents", contents);
        root.put("system_instruction", new JSONObject().put("parts",
                new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT))));
        byte[] body = root.toString().getBytes("UTF-8");

        HttpReader.Response r = TlsHttp.request("POST", geminiHost(),
                "/v1beta/models/" + cleanModel(model) + ":generateContent",
                geminiHeaders(key, true), body, verifier, 120000);

        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        if (j == null) {
            throw new Exception("Сервер вернул не JSON");
        }
        JSONArray cands = j.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            JSONObject pf = j.optJSONObject("promptFeedback");
            throw new Exception("Ответа нет"
                    + (pf != null ? " (" + pf.optString("blockReason", "запрос заблокирован") + ")" : ""));
        }
        JSONObject c0 = cands.getJSONObject(0);
        StringBuilder sb = new StringBuilder();
        JSONObject content = c0.optJSONObject("content");
        JSONArray rp = content == null ? null : content.optJSONArray("parts");
        if (rp != null) {
            for (int i = 0; i < rp.length(); i++) {
                JSONObject p = rp.getJSONObject(i);
                if (p.optBoolean("thought", false)) {
                    continue;
                }
                sb.append(p.optString("text", ""));
            }
        }
        if (sb.length() == 0) {
            throw new Exception("Пустой ответ (" + c0.optString("finishReason", "причина неизвестна") + ")");
        }
        return sb.toString().trim();
    }

    String[] geminiModels(String key) throws Exception {
        HttpReader.Response r = TlsHttp.request("GET", geminiHost(), "/v1beta/models?pageSize=100",
                geminiHeaders(key, false), null, verifier, 60000);
        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        List<String> out = new ArrayList<String>();
        JSONArray arr = j == null ? null : j.optJSONArray("models");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                boolean ok = false;
                if (methods != null) {
                    for (int k = 0; k < methods.length(); k++) {
                        if ("generateContent".equals(methods.optString(k))) {
                            ok = true;
                        }
                    }
                }
                String name = m.optString("name", "");
                if (name.startsWith("models/")) {
                    name = name.substring(7);
                }
                if (ok && name.length() > 0) {
                    out.add(name);
                }
            }
        }
        return out.toArray(new String[out.size()]);
    }

    // ---------- DeepSeek (только текст) ----------

    String deepseek(String key, String model, List<String[]> history, String prompt) throws Exception {
        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", SYSTEM_PROMPT));
        for (String[] m : history) {
            msgs.put(new JSONObject().put("role", "model".equals(m[0]) ? "assistant" : "user")
                    .put("content", m[1]));
        }
        msgs.put(new JSONObject().put("role", "user").put("content", prompt));

        JSONObject root = new JSONObject();
        root.put("model", model.trim());
        root.put("messages", msgs);
        root.put("stream", false);

        HttpReader.Response r = TlsHttp.request("POST", DEEPSEEK_HOST, "/chat/completions",
                new String[]{"Authorization", "Bearer " + key,
                        "Content-Type", "application/json; charset=UTF-8"},
                root.toString().getBytes("UTF-8"), verifier, 180000);

        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        JSONArray choices = j == null ? null : j.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new Exception("Ответа нет");
        }
        String text = choices.getJSONObject(0).getJSONObject("message").optString("content", "");
        if (text.length() == 0) {
            throw new Exception("Пустой ответ");
        }
        return text.trim();
    }

    String[] deepseekModels(String key) throws Exception {
        HttpReader.Response r = TlsHttp.request("GET", DEEPSEEK_HOST, "/models",
                new String[]{"Authorization", "Bearer " + key}, null, verifier, 60000);
        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        List<String> out = new ArrayList<String>();
        JSONArray arr = j == null ? null : j.optJSONArray("data");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String id = arr.getJSONObject(i).optString("id", "");
                if (id.length() > 0) {
                    out.add(id);
                }
            }
        }
        return out.toArray(new String[out.size()]);
    }

    // ---------- общее ----------

    private static String cleanModel(String model) {
        String m = model.trim();
        if (m.startsWith("models/")) {
            m = m.substring(7);
        }
        return m.replaceAll("[^A-Za-z0-9._-]", "");
    }

    private static JSONObject parseOrNull(String text) {
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            return null;
        }
    }

    private static String errorText(int status, JSONObject j) {
        String msg = null;
        if (j != null) {
            JSONObject err = j.optJSONObject("error");
            if (err != null) {
                msg = err.optString("message", null);
            }
        }
        String hint;
        if (status == 401 && msg != null && msg.indexOf("proxy") >= 0) {
            hint = "Пароль прокси не совпал. Проверь поле «Пароль прокси» в настройках.";
        } else if (status == 401 || status == 403) {
            hint = "Проверь ключ API в настройках.";
        } else if (status == 404) {
            hint = "Такой модели нет. В настройках нажми «Список моделей» и выбери из списка.";
        } else if (status == 429) {
            hint = "Превышен лимит запросов или бесплатная квота. Подожди или выбери другую модель.";
        } else if (status == 400 && msg != null && msg.toLowerCase().indexOf("api key") >= 0) {
            hint = "Ключ API не подходит. Проверь, что он вставлен целиком.";
        } else {
            hint = null;
        }
        StringBuilder sb = new StringBuilder("Ошибка сервера " + status);
        if (msg != null) {
            sb.append(": ").append(msg);
        }
        if (hint != null) {
            sb.append("\n").append(hint);
        }
        return sb.toString();
    }
}
