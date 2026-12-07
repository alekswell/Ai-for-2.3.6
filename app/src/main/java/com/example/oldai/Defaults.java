package com.example.oldai;

/**
 * Адрес по умолчанию, вшитый в приложение. Чтобы не вводить его на телефоне, впиши его сюда и пересобери APK.
 *
 * Допустимые значения (пусто — ходить напрямую к нейросети):
 *   "имя.workers.dev"                      прокси на Cloudflare Workers
 *   "192.168.1.5:8080"                     прокси на ПК в домашней сети (обычный HTTP)
 *   "104.21.5.10@имя.workers.dev"          подключение к IP Cloudflare, имя нужно для шифрования
 *
 * Пароль сюда не вписывай: репозиторий и APK публичные. Пароль вводится в настройках один раз.
 * Прокси из proxy/ умеет Gemini и DeepSeek, поэтому адрес подставляется только им.
 * Если в «Настройках» стереть адрес и нажать «Сохранить», приложение будет ходить напрямую.
 */
final class Defaults {

    static final String PROXY = "";

    private Defaults() {
    }

    static String addrFor(String providerId) {
        if (providerId.equals("gemini") || providerId.equals("deepseek")) {
            return PROXY;
        }
        return "";
    }
}
