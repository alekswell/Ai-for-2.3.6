package com.example.oldai;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Запросы к нейросетям напрямую с телефона: Gemini, Claude и любые OpenAI-совместимые. */
final class AiClient {

    private static final String SYSTEM_PROMPT =
            "Отвечай на языке собеседника, кратко и по делу: экран у него маленький. "
                    + "Если на фото задача, текст или предмет — разберись и объясни.";
    private static final String DEFAULT_PHOTO_PROMPT =
            "Что на этом фото? Опиши и, если там задача или текст, реши или переведи.";

    private final CertVerifier verifier;
    private final Providers.P provider;
    /** Свой адрес вместо официального: имя сайта или IP, можно с http://, портом и путём. */
    private final String address;
    private final String proxyPass;

    AiClient(CertVerifier verifier, Providers.P provider, String address, String proxyPass) {
        this.verifier = verifier;
        this.provider = provider;
        this.address = cleanAddress(address);
        this.proxyPass = proxyPass == null ? "" : proxyPass.trim();
    }

    // ---------- адрес ----------

    /** Оставляет в адресе только допустимые символы, убирает пробелы и хвостовой слэш. */
    static String cleanAddress(String a) {
        if (a == null) {
            return "";
        }
        a = a.trim().replaceAll("[^A-Za-z0-9.:/_@-]", "");
        while (a.endsWith("/")) {
            a = a.substring(0, a.length() - 1);
        }
        return a;
    }

    /** Куда стучаться: узел, порт, шифрование, значение заголовка Host и путь (пусто — по умолчанию). */
    static final class Endpoint {
        boolean tls = true;
        String host;
        int port = 443;
        String hostHeader;
        String basePath = "";
        /** К какому узлу подключаться по сети. Обычно равен host, но может быть IP (формат IP@имя). */
        String connectHost;
    }

    static Endpoint parseEndpoint(String addr, String defaultHost) {
        Endpoint e = new Endpoint();
        addr = cleanAddress(addr);
        if (addr.length() == 0) {
            e.host = defaultHost;
            e.connectHost = defaultHost;
            e.hostHeader = defaultHost;
            return e;
        }
        boolean explicitScheme = false;
        if (addr.startsWith("http://")) {
            e.tls = false;
            explicitScheme = true;
            addr = addr.substring(7);
        } else if (addr.startsWith("https://")) {
            explicitScheme = true;
            addr = addr.substring(8);
        }
        int slash = addr.indexOf('/');
        if (slash >= 0) {
            e.basePath = addr.substring(slash);
            addr = addr.substring(0, slash);
        }
        // Формат IP@имя: подключаемся к IP, а имя используем для шифрования, сертификата и заголовка Host
        String connectPart = null;
        int at = addr.indexOf('@');
        if (at >= 0) {
            connectPart = addr.substring(0, at);
            addr = addr.substring(at + 1);
        }
        int explicitPort = -1;
        int colon = addr.lastIndexOf(':');
        if (colon >= 0) {
            explicitPort = parsePort(addr.substring(colon + 1));
            addr = addr.substring(0, colon);
        }
        String connect = addr;
        if (connectPart != null && connectPart.length() > 0) {
            int c2 = connectPart.lastIndexOf(':');
            if (c2 >= 0) {
                if (explicitPort < 0) {
                    explicitPort = parsePort(connectPart.substring(c2 + 1));
                }
                connectPart = connectPart.substring(0, c2);
            }
            if (connectPart.length() > 0) {
                connect = connectPart;
            }
        }
        e.host = addr;
        e.connectHost = connect;
        // У голого IP не бывает нормального сертификата, поэтому без схемы считаем его обычным HTTP
        if (!explicitScheme && connectPart == null && addr.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            e.tls = false;
        }
        int def = e.tls ? 443 : 80;
        e.port = explicitPort > 0 && explicitPort < 65536 ? explicitPort : def;
        e.hostHeader = e.port == def ? e.host : e.host + ":" + e.port;
        return e;
    }

    private static int parsePort(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** suffix — часть после базового пути, например /chat/completions. */
    private HttpReader.Response call(String method, String suffix, String[] headers, byte[] body,
                                     int timeoutMs) throws Exception {
        Endpoint e = parseEndpoint(address, provider.host);
        if (e.host.length() == 0) {
            throw new Exception("Для этой нейросети нужен адрес. Пример: api.example.com/v1 "
                    + "или 192.168.1.5:11434/v1");
        }
        if (e.connectHost.length() == 0) {
            throw new Exception("Адрес указан неверно. Пример: имя.workers.dev или 104.21.5.10@имя.workers.dev");
        }
        String base = e.basePath.length() > 0 ? e.basePath : provider.basePath;
        return TlsHttp.request(method, e.connectHost, e.host, e.port, e.tls, e.hostHeader, base + suffix,
                headers, body, verifier, timeoutMs);
    }

    private String[] headers(String key, boolean json) {
        List<String> h = new ArrayList<String>();
        if (key != null && key.length() > 0) {
            if (Providers.FMT_GEMINI.equals(provider.format)) {
                h.add("x-goog-api-key");
                h.add(key);
            } else if (Providers.FMT_ANTHROPIC.equals(provider.format)) {
                h.add("x-api-key");
                h.add(key);
            } else {
                h.add("Authorization");
                h.add("Bearer " + key);
            }
        }
        if (Providers.FMT_ANTHROPIC.equals(provider.format)) {
            h.add("anthropic-version");
            h.add("2023-06-01");
        }
        if (address.length() > 0 && proxyPass.length() > 0) {
            h.add("x-proxy-pass");
            h.add(proxyPass);
        }
        if (json) {
            h.add("Content-Type");
            h.add("application/json; charset=UTF-8");
        }
        return h.toArray(new String[h.size()]);
    }

    // ---------- чат ----------

    /** history: пары {"user"|"model", текст}. jpeg может быть null. */
    String chat(String key, String model, List<String[]> history, String prompt, byte[] jpeg)
            throws Exception {
        if (model.trim().length() == 0) {
            throw new Exception("Не указана модель. В «Настройках» нажми «Список моделей» и выбери одну.");
        }
        String text = prompt.length() == 0 ? DEFAULT_PHOTO_PROMPT : prompt;
        if (Providers.FMT_GEMINI.equals(provider.format)) {
            return gemini(key, model, history, text, jpeg);
        }
        if (Providers.FMT_ANTHROPIC.equals(provider.format)) {
            return anthropic(key, model, history, text, jpeg);
        }
        return openai(key, model, history, text, jpeg);
    }

    private String gemini(String key, String model, List<String[]> history, String text, byte[] jpeg)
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
        parts.put(new JSONObject().put("text", text));
        contents.put(new JSONObject().put("role", "user").put("parts", parts));

        JSONObject root = new JSONObject();
        root.put("contents", contents);
        root.put("system_instruction", new JSONObject().put("parts",
                new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT))));

        HttpReader.Response r = call("POST", "/models/" + cleanModel(model) + ":generateContent",
                headers(key, true), root.toString().getBytes("UTF-8"), 120000);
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

    private String openai(String key, String model, List<String[]> history, String text, byte[] jpeg)
            throws Exception {
        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", SYSTEM_PROMPT));
        for (String[] m : history) {
            msgs.put(new JSONObject().put("role", "model".equals(m[0]) ? "assistant" : "user")
                    .put("content", m[1]));
        }
        if (jpeg != null) {
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("type", "text").put("text", text));
            JSONObject url = new JSONObject().put("url",
                    "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP));
            parts.put(new JSONObject().put("type", "image_url").put("image_url", url));
            msgs.put(new JSONObject().put("role", "user").put("content", parts));
        } else {
            msgs.put(new JSONObject().put("role", "user").put("content", text));
        }

        JSONObject root = new JSONObject();
        root.put("model", model.trim());
        root.put("messages", msgs);
        root.put("stream", false);

        HttpReader.Response r = call("POST", "/chat/completions", headers(key, true),
                root.toString().getBytes("UTF-8"), 180000);
        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        JSONArray choices = j == null ? null : j.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new Exception("Ответа нет");
        }
        JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
        String out = msg == null ? "" : msg.optString("content", "");
        if (out.length() == 0 || out.equals("null")) {
            throw new Exception("Пустой ответ");
        }
        return out.trim();
    }

    private String anthropic(String key, String model, List<String[]> history, String text, byte[] jpeg)
            throws Exception {
        JSONArray msgs = new JSONArray();
        for (String[] m : history) {
            msgs.put(new JSONObject().put("role", "model".equals(m[0]) ? "assistant" : "user")
                    .put("content", m[1]));
        }
        if (jpeg != null) {
            JSONArray parts = new JSONArray();
            JSONObject src = new JSONObject();
            src.put("type", "base64");
            src.put("media_type", "image/jpeg");
            src.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            parts.put(new JSONObject().put("type", "image").put("source", src));
            parts.put(new JSONObject().put("type", "text").put("text", text));
            msgs.put(new JSONObject().put("role", "user").put("content", parts));
        } else {
            msgs.put(new JSONObject().put("role", "user").put("content", text));
        }

        JSONObject root = new JSONObject();
        root.put("model", model.trim());
        root.put("max_tokens", 2048);
        root.put("system", SYSTEM_PROMPT);
        root.put("messages", msgs);

        HttpReader.Response r = call("POST", "/messages", headers(key, true),
                root.toString().getBytes("UTF-8"), 180000);
        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        JSONArray content = j == null ? null : j.optJSONArray("content");
        StringBuilder sb = new StringBuilder();
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject p = content.getJSONObject(i);
                if ("text".equals(p.optString("type"))) {
                    sb.append(p.optString("text", ""));
                }
            }
        }
        if (sb.length() == 0) {
            throw new Exception("Пустой ответ");
        }
        return sb.toString().trim();
    }

    // ---------- список моделей ----------

    String[] models(String key) throws Exception {
        boolean gem = Providers.FMT_GEMINI.equals(provider.format);
        HttpReader.Response r = call("GET", gem ? "/models?pageSize=100" : "/models",
                headers(key, false), null, 60000);
        JSONObject j = parseOrNull(r.bodyText());
        if (r.status != 200) {
            throw new Exception(errorText(r.status, j));
        }
        List<String> out = new ArrayList<String>();
        JSONArray arr = j == null ? null : j.optJSONArray(gem ? "models" : "data");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                if (gem) {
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
                } else {
                    String id = m.optString("id", "");
                    if (id.length() > 0) {
                        out.add(id);
                    }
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
            } else if (j.optString("error", "").length() > 0) {
                msg = j.optString("error");
            }
        }
        String hint;
        if (status == 401 && msg != null && msg.indexOf("proxy") >= 0) {
            hint = "Пароль адреса не совпал. Проверь поле «Пароль адреса» в настройках.";
        } else if (status == 401 || status == 403) {
            hint = "Проверь ключ API в настройках.";
        } else if (status == 404) {
            hint = "Не найдено: неверная модель или адрес. В настройках нажми «Список моделей».";
        } else if (status == 429) {
            hint = "Превышен лимит запросов или квота. Подожди или выбери другую модель.";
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
