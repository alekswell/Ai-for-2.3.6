// Прокси для Gemini на Cloudflare Workers (бесплатно, свой сервер не нужен).
// Телефон шлёт запрос сюда, Worker пересылает его в Google и возвращает ответ.
//
// Настройки (Workers → твой Worker → Settings → Variables and Secrets):
//   GEMINI_API_KEY    (Secret) — ключ Gemini; тогда на телефоне ключ вводить не нужно
//   DEEPSEEK_API_KEY  (Secret) — то же для DeepSeek
//   PROXY_PASS        (Secret) — пароль, который телефон шлёт в заголовке x-proxy-pass
//
// Без PROXY_PASS ключ из GEMINI_API_KEY не используется: иначе любой, кто узнает адрес,
// тратил бы твою квоту.

const GEMINI = "https://generativelanguage.googleapis.com";
const DEEPSEEK = "https://api.deepseek.com";

function fail(status, message) {
  return new Response(JSON.stringify({ error: { message: message } }), {
    status: status,
    headers: { "Content-Type": "application/json; charset=UTF-8" },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    let upstreamBase, keyHeader, keyEnv;
    if (url.pathname.startsWith("/v1beta/")) {
      upstreamBase = GEMINI;
      keyHeader = "x-goog-api-key";
      keyEnv = env.GEMINI_API_KEY;
    } else if (url.pathname === "/chat/completions" || url.pathname === "/models") {
      upstreamBase = DEEPSEEK;
      keyHeader = "authorization";
      keyEnv = env.DEEPSEEK_API_KEY ? "Bearer " + env.DEEPSEEK_API_KEY : "";
    } else {
      return new Response("OldAI proxy OK", { status: 200 });
    }

    const pass = env.PROXY_PASS || "";
    if (pass && request.headers.get("x-proxy-pass") !== pass) {
      return fail(401, "bad proxy password");
    }

    let key = request.headers.get(keyHeader) || "";
    if (!key) {
      if (!keyEnv) {
        return fail(401, "No API key: впиши ключ в приложении или добавь его в прокси");
      }
      if (!pass) {
        return fail(403, "proxy: задай PROXY_PASS, иначе ключ из прокси не используется");
      }
      key = keyEnv;
    }

    const headers = new Headers();
    headers.set(keyHeader, key);
    headers.set("Content-Type", request.headers.get("Content-Type") || "application/json");

    const method = request.method === "GET" ? "GET" : "POST";
    let upstream;
    try {
      upstream = await fetch(upstreamBase + url.pathname + url.search, {
        method: method,
        headers: headers,
        body: method === "GET" ? undefined : request.body,
      });
    } catch (e) {
      return fail(502, "proxy: не удалось связаться с сервером нейросети: " + e);
    }

    return new Response(upstream.body, {
      status: upstream.status,
      headers: {
        "Content-Type": upstream.headers.get("Content-Type") || "application/json; charset=UTF-8",
      },
    });
  },
};
