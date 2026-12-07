package com.example.oldai;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.googlecode.tesseract.android.TessBaseAPI;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Распознавание текста на фото прямо на телефоне (Tesseract). Работает без интернета.
 * Языковые файлы лежат в assets/tessdata, их кладёт туда сборка (см. .github/workflows/build.yml).
 */
final class Ocr {

    private static final int MAX_CHARS = 6000;

    private Ocr() {
    }

    /** Копирует языковые файлы из assets в память приложения (один раз). */
    private static void prepareData(Context ctx, String lang) throws IOException {
        File dir = new File(ctx.getFilesDir(), "tessdata");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Не удалось создать папку для данных распознавания");
        }
        String[] langs = lang.split("\\+");
        for (int i = 0; i < langs.length; i++) {
            String name = langs[i] + ".traineddata";
            File out = new File(dir, name);
            if (out.exists() && out.length() > 0) {
                continue;
            }
            InputStream in;
            try {
                in = ctx.getAssets().open("tessdata/" + name);
            } catch (IOException e) {
                throw new IOException("В приложении нет языковых данных " + name
                        + ". Скачай свежий APK из GitHub Releases.");
            }
            File tmp = new File(dir, name + ".tmp");
            try {
                OutputStream os = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[32768];
                    int k;
                    while ((k = in.read(buf)) >= 0) {
                        os.write(buf, 0, k);
                    }
                } finally {
                    os.close();
                }
            } finally {
                in.close();
            }
            if (!tmp.renameTo(out)) {
                tmp.delete();
                throw new IOException("Не удалось сохранить данные распознавания");
            }
        }
    }

    /** Возвращает распознанный текст (пустая строка, если текста нет). Вызывать не в основном потоке. */
    static String recognize(Context ctx, byte[] jpeg, String lang) throws IOException {
        prepareData(ctx, lang);
        Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bmp == null) {
            throw new IOException("Не удалось прочитать фото");
        }
        TessBaseAPI api = new TessBaseAPI();
        try {
            if (!api.init(ctx.getFilesDir().getAbsolutePath(), lang, TessBaseAPI.OEM_TESSERACT_ONLY)) {
                throw new IOException("Не удалось запустить распознавание");
            }
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO);
            api.setImage(bmp);
            String text = api.getUTF8Text();
            if (text == null) {
                return "";
            }
            text = text.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
            if (text.length() > MAX_CHARS) {
                text = text.substring(0, MAX_CHARS);
            }
            return text;
        } finally {
            api.end();
            bmp.recycle();
        }
    }
}
