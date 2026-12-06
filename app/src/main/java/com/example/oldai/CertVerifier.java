package com.example.oldai;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.Provider;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.spongycastle.util.encoders.Base64;

/**
 * Проверка цепочки сертификатов сервера по собственному списку корневых сертификатов
 * (assets/cacert.pem, набор Mozilla). Системное хранилище Android 2.3 устарело
 * и не знает современных корней.
 *
 * Проверяется: имя сайта, срок действия, подписи по цепочке до доверенного корня,
 * что промежуточные сертификаты являются центрами сертификации.
 */
final class CertVerifier {

    static final class VerifyException extends Exception {
        VerifyException(String message) {
            super(message);
        }
    }

    private final CertificateFactory factory;
    /** DER имени субъекта (hex) -> DER корневых сертификатов с таким именем */
    private final Map<String, List<byte[]>> anchors = new HashMap<String, List<byte[]>>();

    CertVerifier(InputStream pem, Provider provider) throws IOException, CertificateException {
        this.factory = CertificateFactory.getInstance("X.509", provider);
        load(pem);
    }

    int anchorCount() {
        int n = 0;
        for (List<byte[]> l : anchors.values()) {
            n += l.size();
        }
        return n;
    }

    private void load(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int k;
        while ((k = in.read(buf)) >= 0) {
            bos.write(buf, 0, k);
        }
        String text = new String(bos.toByteArray(), "ISO-8859-1");
        String begin = "-----BEGIN CERTIFICATE-----";
        String end = "-----END CERTIFICATE-----";
        int pos = 0;
        while (true) {
            int b = text.indexOf(begin, pos);
            if (b < 0) {
                break;
            }
            int e = text.indexOf(end, b);
            if (e < 0) {
                break;
            }
            String b64 = text.substring(b + begin.length(), e).replaceAll("\\s", "");
            pos = e + end.length();
            try {
                byte[] der = Base64.decode(b64);
                String key = hex(subjectOf(der));
                List<byte[]> list = anchors.get(key);
                if (list == null) {
                    list = new ArrayList<byte[]>();
                    anchors.put(key, list);
                }
                list.add(der);
            } catch (Exception ex) {
                // битый сертификат в списке пропускаем
            }
        }
    }

    private static byte[] subjectOf(byte[] der) throws IOException {
        return org.spongycastle.asn1.x509.Certificate.getInstance(der).getSubject().getEncoded();
    }

    private static byte[] issuerOf(byte[] der) throws IOException {
        return org.spongycastle.asn1.x509.Certificate.getInstance(der).getIssuer().getEncoded();
    }

    private static String hex(byte[] b) {
        return new BigInteger(1, b).toString(16);
    }

    private X509Certificate parse(byte[] der) throws CertificateException {
        return (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(der));
    }

    /**
     * @param chainDer цепочка от сервера: первым идёт сертификат сайта
     * @param host     имя сайта, к которому подключались
     */
    void verify(List<byte[]> chainDer, String host, long nowMillis) throws VerifyException {
        if (chainDer == null || chainDer.isEmpty()) {
            throw new VerifyException("Сервер не прислал сертификат");
        }
        List<X509Certificate> chain = new ArrayList<X509Certificate>();
        try {
            for (byte[] der : chainDer) {
                chain.add(parse(der));
            }
        } catch (CertificateException e) {
            throw new VerifyException("Не удалось прочитать сертификат сервера: " + e.getMessage());
        }

        X509Certificate leaf = chain.get(0);
        if (!hostMatches(leaf, host)) {
            throw new VerifyException("Сертификат выдан не для " + host
                    + ". Возможна подмена соединения, отправка отменена.");
        }

        Date now = new Date(nowMillis);
        int curIdx = 0;
        try {
            for (int depth = 0; depth < 8; depth++) {
                X509Certificate cur = chain.get(curIdx);
                byte[] curDer = chainDer.get(curIdx);
                checkDates(cur, now);
                if (depth > 0 && cur.getBasicConstraints() < 0) {
                    throw new VerifyException("Промежуточный сертификат не является центром сертификации");
                }

                // 1) сам сертификат — доверенный корень
                List<byte[]> same = anchors.get(hex(subjectOf(curDer)));
                if (same != null) {
                    for (byte[] a : same) {
                        if (Arrays.equals(a, curDer)) {
                            return;
                        }
                    }
                }

                // 2) выдан доверенным корнем
                byte[] issuerName = issuerOf(curDer);
                List<byte[]> cands = anchors.get(hex(issuerName));
                if (cands != null) {
                    for (byte[] a : cands) {
                        X509Certificate anchor;
                        try {
                            anchor = parse(a);
                            cur.verify(anchor.getPublicKey());
                        } catch (GeneralSecurityException e) {
                            continue; // подпись не сошлась — пробуем следующий корень
                        }
                        checkDates(anchor, now);
                        return;
                    }
                }

                // 3) ищем издателя дальше в присланной цепочке
                int next = -1;
                String issuerKey = hex(issuerName);
                for (int i = 0; i < chain.size(); i++) {
                    if (i == curIdx) {
                        continue;
                    }
                    if (hex(subjectOf(chainDer.get(i))).equals(issuerKey)) {
                        try {
                            cur.verify(chain.get(i).getPublicKey());
                            next = i;
                            break;
                        } catch (GeneralSecurityException e) {
                            // не тот
                        }
                    }
                }
                if (next < 0) {
                    throw new VerifyException("Сертификат сервера не подтверждён доверенным центром ("
                            + cur.getSubjectX500Principal().getName() + "). Отправка отменена.");
                }
                curIdx = next;
            }
        } catch (IOException e) {
            throw new VerifyException("Ошибка разбора сертификата: " + e.getMessage());
        }
        throw new VerifyException("Слишком длинная цепочка сертификатов");
    }

    private static void checkDates(X509Certificate c, Date now) throws VerifyException {
        try {
            c.checkValidity(now);
        } catch (CertificateExpiredException e) {
            throw new VerifyException("Сертификат просрочен по часам телефона ("
                    + DateFormat.getDateTimeInstance().format(now)
                    + "). Проверь дату и время в настройках телефона.");
        } catch (CertificateNotYetValidException e) {
            throw new VerifyException("Сертификат ещё не действует по часам телефона ("
                    + DateFormat.getDateTimeInstance().format(now)
                    + "). Проверь дату и время в настройках телефона.");
        }
    }

    static boolean hostMatches(X509Certificate cert, String host) {
        host = host.toLowerCase(Locale.US);
        boolean hasDns = false;
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> entry : sans) {
                    if (entry.size() >= 2 && entry.get(0) instanceof Integer
                            && ((Integer) entry.get(0)).intValue() == 2
                            && entry.get(1) instanceof String) {
                        hasDns = true;
                        if (nameMatches((String) entry.get(1), host)) {
                            return true;
                        }
                    }
                }
            }
        } catch (CertificateException e) {
            // нет SAN — пробуем CN
        }
        if (hasDns) {
            return false;
        }
        Matcher m = Pattern.compile("(?i)(?:^|,)\\s*CN=([^,]+)")
                .matcher(cert.getSubjectX500Principal().getName("RFC2253"));
        return m.find() && nameMatches(m.group(1).trim(), host);
    }

    static boolean nameMatches(String pattern, String host) {
        pattern = pattern.toLowerCase(Locale.US);
        if (pattern.startsWith("*.")) {
            String suffix = pattern.substring(1); // ".example.com"
            return host.endsWith(suffix)
                    && host.length() > suffix.length()
                    && host.indexOf('.') == host.length() - suffix.length();
        }
        return pattern.equals(host);
    }
}
