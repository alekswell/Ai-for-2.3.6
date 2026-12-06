// Прокси для Gemini на Cloudflare Workers (бесплатно, свой сервер не нужен).
// Телефон шлёт запрос сюда, Worker пересылает его в Google и возвращает ответ.
//
// Настройки (Workers → твой Worker → Settings → Variables and Secrets):
//   GEMINI_API_KEY  (Secret)  — ключ Gemini; тогда на телефоне ключ вводить не нужно
//   PROXY_PASS      (Secret)  — пароль, который телефон шлёт в заголовке x-proxy-pass
//
// Без PROXY_PASS ключ из GEMINI_API_KEY не используется: иначе любой, кто узнает адрес,
// тратил бы твою квоту.

const UPSTREAM = "https://generativelanguage.googleapis.com";

function fail(status, message) {
  return new Response(JSON.stringify({ error: { message: message } }), {
    status: status,
    headers: { "Content-Type": "application/json; charset=UTF-8" },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (!url.pathname.startsWith("/v1beta/")) {
      return new Response("OldAI proxy OK", { status: 200 });
    }

    const pass = env.PROXY_PASS || "";
    if (pass && request.headers.get("x-proxy-pass") !== pass) {
      return fail(401, "bad proxy password");
    }

    let key = request.headers.get("x-goog-api-key") || "";
    if (!key) {
      if (!env.GEMINI_API_KEY) {
        return fail(401, "No API key: впиши ключ в приложении или добавь GEMINI_API_KEY в прокси");
      }
      if (!pass) {
        return fail(403, "proxy: задай PROXY_PASS, иначе ключ из прокси не используется");
      }
      key = env.GEMINI_API_KEY;
    }

    const headers = new Headers();
    headers.set("x-goog-api-key", key);
    headers.set("Content-Type", request.headers.get("Content-Type") || "application/json");

    const method = request.method === "GET" ? "GET" : "POST";
    let upstream;
    try {
      upstream = await fetch(UPSTREAM + url.pathname + url.search, {
        method: method,
        headers: headers,
        body: method === "GET" ? undefined : request.body,
      });
    } catch (e) {
      return fail(502, "proxy: не удалось связаться с Google: " + e);
    }

    return new Response(upstream.body, {
      status: upstream.status,
      headers: {
        "Content-Type": upstream.headers.get("Content-Type") || "application/json; charset=UTF-8",
      },
    });
  },
};
