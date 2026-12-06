package com.example.oldai;

/** Список нейросетей. Любую другую с OpenAI-совместимым API можно добавить через «Другая». */
final class Providers {

    static final String FMT_OPENAI = "openai";
    static final String FMT_GEMINI = "gemini";
    static final String FMT_ANTHROPIC = "anthropic";

    static final class P {
        final String id;
        final String title;
        final String format;
        final String host;      // официальный узел; пусто — адрес обязателен
        final String basePath;  // путь по умолчанию, например /v1
        final String model;     // модель по умолчанию (можно сменить кнопкой «Список моделей»)
        final boolean vision;   // понимает ли фото

        P(String id, String title, String format, String host, String basePath, String model,
          boolean vision) {
            this.id = id;
            this.title = title;
            this.format = format;
            this.host = host;
            this.basePath = basePath;
            this.model = model;
            this.vision = vision;
        }
    }

    static final P[] ALL = new P[]{
            new P("gemini", "Gemini (Google)", FMT_GEMINI,
                    "generativelanguage.googleapis.com", "/v1beta", "gemini-3.6-flash", true),
            new P("deepseek", "DeepSeek", FMT_OPENAI,
                    "api.deepseek.com", "", "deepseek-flash", false),
            new P("openai", "OpenAI (ChatGPT)", FMT_OPENAI,
                    "api.openai.com", "/v1", "", true),
            new P("anthropic", "Claude (Anthropic)", FMT_ANTHROPIC,
                    "api.anthropic.com", "/v1", "claude-sonnet-5-5", true),
            new P("openrouter", "OpenRouter", FMT_OPENAI,
                    "openrouter.ai", "/api/v1", "", true),
            new P("groq", "Groq", FMT_OPENAI,
                    "api.groq.com", "/openai/v1", "", true),
            new P("custom", "Другая (любая с OpenAI-совместимым API)", FMT_OPENAI,
                    "", "/v1", "", true),
    };

    private Providers() {
    }

    static P byId(String id) {
        for (int i = 0; i < ALL.length; i++) {
            if (ALL[i].id.equals(id)) {
                return ALL[i];
            }
        }
        return ALL[0];
    }

    static int indexOf(String id) {
        for (int i = 0; i < ALL.length; i++) {
            if (ALL[i].id.equals(id)) {
                return i;
            }
        }
        return 0;
    }

    /** Ключ в настройках для адреса. Для gemini и deepseek сохранены прежние имена. */
    static String addrKey(String id) {
        if (id.equals("gemini")) {
            return "proxy_host";
        }
        if (id.equals("deepseek")) {
            return "deepseek_proxy";
        }
        return id + "_addr";
    }
}
