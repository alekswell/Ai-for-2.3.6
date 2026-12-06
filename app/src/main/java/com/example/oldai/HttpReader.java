package com.example.oldai;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Разбор HTTP/1.1-ответа из потока: заголовки, Content-Length, chunked и чтение до конца. */
final class HttpReader {

    static final class Response {
        int status;
        final Map<String, String> headers = new HashMap<String, String>();
        byte[] body = new byte[0];

        String bodyText() {
            try {
                return new String(body, "UTF-8");
            } catch (UnsupportedEncodingException e) {
                return new String(body);
            }
        }
    }

    private HttpReader() {
    }

    static Response read(InputStream in, int maxBody) throws IOException {
        Response r = new Response();

        // Пропускаем промежуточные ответы 1xx (например, 100 Continue)
        while (true) {
            String statusLine = readLine(in);
            if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                throw new IOException("Сервер вернул пустой или непонятный ответ");
            }
            String[] parts = statusLine.split(" ", 3);
            if (parts.length < 2) {
                throw new IOException("Непонятная строка статуса: " + statusLine);
            }
            try {
                r.status = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException e) {
                throw new IOException("Непонятный статус: " + statusLine);
            }
            r.headers.clear();
            String line;
            while ((line = readLine(in)) != null && line.length() > 0) {
                int i = line.indexOf(':');
                if (i > 0) {
                    r.headers.put(line.substring(0, i).trim().toLowerCase(Locale.US),
                            line.substring(i + 1).trim());
                }
            }
            if (r.status >= 100 && r.status < 200) {
                continue;
            }
            break;
        }

        if (r.status == 204 || r.status == 304) {
            return r;
        }

        String te = r.headers.get("transfer-encoding");
        String cl = r.headers.get("content-length");
        if (te != null && te.toLowerCase(Locale.US).indexOf("chunked") >= 0) {
            r.body = readChunked(in, maxBody);
        } else if (cl != null) {
            long n;
            try {
                n = Long.parseLong(cl.trim());
            } catch (NumberFormatException e) {
                throw new IOException("Неверный Content-Length: " + cl);
            }
            if (n < 0 || n > maxBody) {
                throw new IOException("Ответ слишком большой: " + n + " байт");
            }
            r.body = readExactly(in, (int) n);
        } else {
            r.body = readToEnd(in, maxBody);
        }
        return r;
    }

    private static byte[] readChunked(InputStream in, int maxBody) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) {
                throw new EOFException("Ответ оборвался посреди передачи");
            }
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) {
                sizeLine = sizeLine.substring(0, semi);
            }
            sizeLine = sizeLine.trim();
            if (sizeLine.length() == 0) {
                continue; // пустая строка между чанками
            }
            long size;
            try {
                size = Long.parseLong(sizeLine, 16);
            } catch (NumberFormatException e) {
                throw new IOException("Неверный размер блока: " + sizeLine);
            }
            if (size == 0) {
                // трейлеры до пустой строки
                String t;
                while ((t = readLine(in)) != null && t.length() > 0) {
                    // игнорируем
                }
                break;
            }
            if (size < 0 || out.size() + size > maxBody) {
                throw new IOException("Ответ слишком большой");
            }
            byte[] chunk = readExactly(in, (int) size);
            out.write(chunk, 0, chunk.length);
        }
        return out.toByteArray();
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int k = in.read(buf, off, n - off);
            if (k < 0) {
                throw new EOFException("Ответ оборвался: получено " + off + " из " + n + " байт");
            }
            off += k;
        }
        return buf;
    }

    private static byte[] readToEnd(InputStream in, int maxBody) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try {
            while (true) {
                int k = in.read(buf);
                if (k < 0) {
                    break;
                }
                out.write(buf, 0, k);
                if (out.size() > maxBody) {
                    throw new IOException("Ответ слишком большой");
                }
            }
        } catch (EOFException e) {
            // сервер закрыл соединение без close_notify — считаем это концом
        }
        return out.toByteArray();
    }

    /** Читает строку до \n, убирает \r. Возвращает null, если поток закончился сразу. */
    static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        while (true) {
            int c = in.read();
            if (c < 0) {
                return any ? sb.toString() : null;
            }
            any = true;
            if (c == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') {
                    sb.setLength(len - 1);
                }
                return sb.toString();
            }
            sb.append((char) c);
            if (sb.length() > 65536) {
                throw new IOException("Слишком длинная строка заголовка");
            }
        }
    }
}
