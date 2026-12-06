// Прокси для Gemini и DeepSeek на твоём ПК (Node.js, без установки пакетов).
// Телефон ходит на IP этого ПК по обычному HTTP, ПК пересылает запросы по HTTPS.
//
// Запуск:   node server.js
// Нужен Node.js 14 или новее: https://nodejs.org
//
// Настройки через переменные окружения (все необязательны, кроме пароля при хранении ключей на ПК):
//   PORT              порт, по умолчанию 8080
//   PROXY_PASS        пароль, который телефон шлёт в заголовке x-proxy-pass
//   GEMINI_API_KEY    ключ Gemini (тогда на телефоне ключ вводить не нужно)
//   DEEPSEEK_API_KEY  ключ DeepSeek
//
// Ключ с ПК подставляется только если задан PROXY_PASS и телефон его прислал.
// Связь телефон -> ПК идёт без шифрования, пользуйся только в домашней сети.

const http = require("http");
const https = require("https");
const { URL } = require("url");

const PORT = parseInt(process.env.PORT || "8080", 10);
const PASS = process.env.PROXY_PASS || "";
const GEMINI = process.env.GEMINI_UPSTREAM || "https://generativelanguage.googleapis.com";
const DEEPSEEK = process.env.DEEPSEEK_UPSTREAM || "https://api.deepseek.com";

function fail(res, status, message) {
  const body = JSON.stringify({ error: { message: message } });
  res.writeHead(status, {
    "Content-Type": "application/json; charset=UTF-8",
    "Content-Length": Buffer.byteLength(body),
  });
  res.end(body);
}

function route(pathname) {
  if (pathname.startsWith("/v1beta/")) {
    return {
      base: GEMINI,
      keyHeader: "x-goog-api-key",
      keyEnv: process.env.GEMINI_API_KEY || "",
    };
  }
  if (pathname === "/chat/completions" || pathname === "/models") {
    return {
      base: DEEPSEEK,
      keyHeader: "authorization",
      keyEnv: process.env.DEEPSEEK_API_KEY ? "Bearer " + process.env.DEEPSEEK_API_KEY : "",
    };
  }
  return null;
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, "http://localhost");
  const r = route(url.pathname);
  if (!r) {
    res.writeHead(200, { "Content-Type": "text/plain; charset=UTF-8" });
    res.end("OldAI proxy OK");
    return;
  }

  if (PASS && req.headers["x-proxy-pass"] !== PASS) {
    return fail(res, 401, "bad proxy password");
  }

  let key = req.headers[r.keyHeader] || "";
  if (!key) {
    if (!r.keyEnv) {
      return fail(res, 401, "No API key: впиши ключ в приложении или задай его на ПК");
    }
    if (!PASS) {
      return fail(res, 403, "proxy: задай PROXY_PASS, иначе ключ с ПК не используется");
    }
    key = r.keyEnv;
  }

  const chunks = [];
  let size = 0;
  req.on("data", (c) => {
    size += c.length;
    if (size > 16 * 1024 * 1024) {
      req.destroy();
      return;
    }
    chunks.push(c);
  });
  req.on("end", () => {
    const body = Buffer.concat(chunks);
    const target = new URL(r.base + url.pathname + url.search);
    const headers = {
      [r.keyHeader]: key,
      "content-type": req.headers["content-type"] || "application/json",
      accept: "application/json",
    };
    if (req.method !== "GET") {
      headers["content-length"] = body.length;
    }
    const mod = target.protocol === "http:" ? http : https;
    const up = mod.request(
      {
        hostname: target.hostname,
        port: target.port || (target.protocol === "http:" ? 80 : 443),
        path: target.pathname + target.search,
        method: req.method === "GET" ? "GET" : "POST",
        headers: headers,
      },
      (upRes) => {
        res.writeHead(upRes.statusCode, {
          "Content-Type": upRes.headers["content-type"] || "application/json; charset=UTF-8",
        });
        upRes.pipe(res);
      }
    );
    up.setTimeout(180000, () => up.destroy(new Error("timeout")));
    up.on("error", (e) => {
      if (!res.headersSent) {
        fail(res, 502, "proxy: не удалось связаться с сервером нейросети: " + e.message);
      } else {
        res.destroy();
      }
    });
    if (req.method !== "GET") {
      up.write(body);
    }
    up.end();
  });
});

server.listen(PORT, "0.0.0.0", () => {
  console.log("OldAI proxy слушает порт " + PORT);
  console.log("В приложении укажи адрес: <IP этого ПК>:" + PORT + " (IP смотри командой ipconfig / ip a)");
  if (!PASS) {
    console.log("Внимание: PROXY_PASS не задан, ключи с ПК использоваться не будут.");
  }
});
