package com.example.oldai;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.spongycastle.jce.provider.BouncyCastleProvider;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.UnknownHostException;
import java.security.Provider;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 1;
    private static final int REQ_GALLERY = 2;
    private static final int MAX_SIDE = 1024;      // длинная сторона фото, пикселей
    private static final int MAX_HISTORY = 20;     // сколько последних реплик помнить

    static {
        // Провайдер Spongy Castle (имя "SC") не конфликтует с системным "BC" Android
        Security.addProvider(new BouncyCastleProvider());
    }

    private SharedPreferences prefs;
    private CertVerifier verifier;

    private TextView chatView;
    private ScrollView scroll;
    private EditText input;
    private Button sendBtn;
    private TextView statusView;
    private ImageView thumb;
    private Button removePhotoBtn;

    private final StringBuilder chatLog = new StringBuilder();
    private final List<String[]> history = new ArrayList<String[]>();
    private byte[] photoJpeg;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("oldai", MODE_PRIVATE);
        buildUi();
        appendChat("Привет! Напиши вопрос или сфотографируй и нажми «Отправить».\n"
                + "Сначала открой «Настройки» и вставь ключ API.");
    }

    // ---------------------------------------------------------------- интерфейс

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Button makeButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(6), dp(6), dp(6), dp(6));

        // верхняя панель
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setText("Нейронка");
        bar.addView(statusView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(makeButton("Настройки", new View.OnClickListener() {
            public void onClick(View v) {
                openSettings();
            }
        }));
        bar.addView(makeButton("Очистить", new View.OnClickListener() {
            public void onClick(View v) {
                chatLog.setLength(0);
                history.clear();
                chatView.setText("");
            }
        }));
        root.addView(bar);

        // чат
        scroll = new ScrollView(this);
        chatView = new TextView(this);
        chatView.setTextSize(16);
        chatView.setPadding(dp(4), dp(4), dp(4), dp(4));
        chatView.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                copyChat();
                return true;
            }
        });
        scroll.addView(chatView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // фото
        LinearLayout photoRow = new LinearLayout(this);
        photoRow.setOrientation(LinearLayout.HORIZONTAL);
        thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        photoRow.addView(thumb, new LinearLayout.LayoutParams(dp(56), dp(56)));
        photoRow.addView(makeButton("Фото", new View.OnClickListener() {
            public void onClick(View v) {
                takePhoto();
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        photoRow.addView(makeButton("Галерея", new View.OnClickListener() {
            public void onClick(View v) {
                pickPhoto();
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        removePhotoBtn = makeButton("Убрать", new View.OnClickListener() {
            public void onClick(View v) {
                clearPhoto();
            }
        });
        removePhotoBtn.setEnabled(false);
        photoRow.addView(removePhotoBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(photoRow);

        // ввод
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        input = new EditText(this);
        input.setHint("Вопрос (можно пусто, если есть фото)");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMaxLines(4);
        inputRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sendBtn = makeButton("Отправить", new View.OnClickListener() {
            public void onClick(View v) {
                send();
            }
        });
        inputRow.addView(sendBtn);
        root.addView(inputRow);

        setContentView(root);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Настройки");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            openSettings();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void appendChat(String text) {
        chatLog.append(text).append("\n\n");
        chatView.setText(chatLog.toString());
        scroll.post(new Runnable() {
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void copyChat() {
        try {
            android.text.ClipboardManager cm =
                    (android.text.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setText(chatLog.toString());
            Toast.makeText(this, "Переписка скопирована", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось скопировать", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- отправка

    private synchronized CertVerifier getVerifier() throws Exception {
        if (verifier == null) {
            Provider p = Security.getProvider("SC");
            if (p == null) {
                p = new BouncyCastleProvider();
            }
            InputStream in = getAssets().open("cacert.pem");
            try {
                verifier = new CertVerifier(in, p);
            } finally {
                in.close();
            }
        }
        return verifier;
    }

    private void send() {
        if (busy) {
            return;
        }
        final String prompt = input.getText().toString().trim();
        final byte[] img = photoJpeg;
        if (prompt.length() == 0 && img == null) {
            return;
        }
        final String provider = prefs.getString("provider", "gemini");
        final String key = prefs.getString(provider + "_key", "").trim();
        final String model = prefs.getString(provider + "_model", defaultModel(provider)).trim();
        final String proxy = prefs.getString("proxy_host", "").trim();
        final String proxyPass = prefs.getString("proxy_pass", "").trim();
        final boolean viaProxy = provider.equals("gemini") && proxy.length() > 0;
        if (key.length() == 0 && !viaProxy) {
            appendChat("Сначала впиши ключ API в «Настройках».");
            openSettings();
            return;
        }
        if (provider.equals("deepseek") && img != null) {
            appendChat("DeepSeek через API не принимает фото. Выбери Gemini в «Настройках» или нажми «Убрать».");
            return;
        }

        appendChat("Вы: " + (img != null ? "[фото] " : "") + prompt);
        input.setText("");
        clearPhoto();
        setBusy(true);

        final List<String[]> hist = new ArrayList<String[]>(history);
        new AsyncTask<Void, Void, String[]>() {
            @Override
            protected String[] doInBackground(Void... params) {
                try {
                    AiClient client = new AiClient(getVerifier(), viaProxy ? proxy : "", proxyPass);
                    String answer;
                    if (provider.equals("deepseek")) {
                        answer = client.deepseek(key, model, hist, prompt);
                    } else {
                        answer = client.gemini(key, model, hist, prompt, img);
                    }
                    return new String[]{"ok", answer};
                } catch (Throwable t) {
                    return new String[]{"err", describe(t)};
                }
            }

            @Override
            protected void onPostExecute(String[] result) {
                setBusy(false);
                if ("ok".equals(result[0])) {
                    String userText = (img != null ? "[фото] " : "") + prompt;
                    history.add(new String[]{"user", userText});
                    history.add(new String[]{"model", result[1]});
                    while (history.size() > MAX_HISTORY) {
                        history.remove(0);
                    }
                    appendChat("ИИ: " + result[1]);
                } else {
                    appendChat("Ошибка: " + result[1]);
                }
            }
        }.execute();
    }

    private void setBusy(boolean b) {
        busy = b;
        sendBtn.setEnabled(!b);
        statusView.setText(b ? "Думаю…" : "Нейронка");
    }

    private static String defaultModel(String provider) {
        return provider.equals("deepseek") ? "deepseek-flash" : "gemini-3.6-flash";
    }

    private static String describe(Throwable t) {
        if (t instanceof UnknownHostException) {
            return "Нет интернета: не удаётся найти сервер. Проверь Wi-Fi или мобильную сеть.";
        }
        if (t instanceof java.net.SocketTimeoutException) {
            return "Сервер долго не отвечает. Попробуй ещё раз.";
        }
        if (t instanceof OutOfMemoryError) {
            return "Не хватило памяти. Закрой другие приложения и попробуй снова.";
        }
        String m = t.getMessage();
        return (m == null || m.length() == 0) ? t.toString() : m;
    }

    // ---------------------------------------------------------------- фото

    private File cacheFile(String name) {
        File dir = getExternalCacheDir();
        if (dir == null) {
            dir = Environment.getExternalStorageDirectory();
        }
        dir.mkdirs();
        return new File(dir, name);
    }

    private void takePhoto() {
        File f = cacheFile("oldai_photo.jpg");
        if (f.exists()) {
            f.delete();
        }
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        i.putExtra(MediaStore.EXTRA_OUTPUT, Uri.fromFile(f));
        try {
            startActivityForResult(i, REQ_CAMERA);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Не найдено приложение камеры", Toast.LENGTH_LONG).show();
        }
    }

    private void pickPhoto() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        try {
            startActivityForResult(Intent.createChooser(i, "Выбери фото"), REQ_GALLERY);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Не найдена галерея", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) {
            return;
        }
        if (requestCode == REQ_CAMERA) {
            File f = cacheFile("oldai_photo.jpg");
            if (f.exists() && f.length() > 0) {
                loadPhotoAsync(f.getAbsolutePath(), null);
            } else if (data != null && data.getData() != null) {
                // некоторые камеры игнорируют EXTRA_OUTPUT и возвращают адрес снимка
                loadPhotoAsync(null, data.getData());
            } else {
                Toast.makeText(this, "Камера не вернула снимок", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_GALLERY && data != null && data.getData() != null) {
            loadPhotoAsync(null, data.getData());
        }
    }

    private void loadPhotoAsync(final String path, final Uri uri) {
        statusView.setText("Обрабатываю фото…");
        new AsyncTask<Void, Void, Object[]>() {
            @Override
            protected Object[] doInBackground(Void... params) {
                try {
                    String p = path;
                    if (p == null) {
                        // копируем выбранную картинку во временный файл, чтобы прочитать поворот (EXIF)
                        File tmp = cacheFile("oldai_pick.jpg");
                        InputStream in = getContentResolver().openInputStream(uri);
                        if (in == null) {
                            return new Object[]{null, "Не удалось открыть картинку"};
                        }
                        try {
                            OutputStream out = new FileOutputStream(tmp);
                            try {
                                byte[] buf = new byte[16384];
                                int k;
                                long total = 0;
                                while ((k = in.read(buf)) >= 0) {
                                    out.write(buf, 0, k);
                                    total += k;
                                    if (total > 30L * 1024 * 1024) {
                                        return new Object[]{null, "Файл слишком большой"};
                                    }
                                }
                            } finally {
                                out.close();
                            }
                        } finally {
                            in.close();
                        }
                        p = tmp.getAbsolutePath();
                    }
                    byte[] jpeg = prepareJpeg(p);
                    if (jpeg == null) {
                        return new Object[]{null, "Не удалось прочитать картинку"};
                    }
                    return new Object[]{jpeg, null};
                } catch (Throwable t) {
                    return new Object[]{null, describe(t)};
                }
            }

            @Override
            protected void onPostExecute(Object[] r) {
                statusView.setText("Нейронка");
                if (r[0] == null) {
                    Toast.makeText(MainActivity.this, String.valueOf(r[1]), Toast.LENGTH_LONG).show();
                    return;
                }
                photoJpeg = (byte[]) r[0];
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 8;
                Bitmap small = BitmapFactory.decodeByteArray(photoJpeg, 0, photoJpeg.length, o);
                thumb.setImageBitmap(small);
                removePhotoBtn.setEnabled(true);
            }
        }.execute();
    }

    /** Уменьшает фото до MAX_SIDE, поворачивает по EXIF, сжимает в JPEG. */
    private static byte[] prepareJpeg(String path) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int longSide = Math.max(o.outWidth, o.outHeight);
        if (longSide <= 0) {
            return null;
        }
        int sample = 1;
        while (longSide / sample > 2048) {
            sample *= 2;
        }
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeFile(path, o);
        if (bmp == null) {
            return null;
        }

        int rotation = 0;
        try {
            int orient = new ExifInterface(path).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (orient == ExifInterface.ORIENTATION_ROTATE_90) {
                rotation = 90;
            } else if (orient == ExifInterface.ORIENTATION_ROTATE_180) {
                rotation = 180;
            } else if (orient == ExifInterface.ORIENTATION_ROTATE_270) {
                rotation = 270;
            }
        } catch (IOException ignore) {
            // без EXIF оставляем как есть
        }

        float scale = 1f;
        int big = Math.max(bmp.getWidth(), bmp.getHeight());
        if (big > MAX_SIDE) {
            scale = (float) MAX_SIDE / big;
        }
        if (rotation != 0 || scale != 1f) {
            Matrix m = new Matrix();
            m.postScale(scale, scale);
            m.postRotate(rotation);
            Bitmap t = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (t != bmp) {
                bmp.recycle();
            }
            bmp = t;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos);
        bmp.recycle();
        return bos.toByteArray();
    }

    private void clearPhoto() {
        photoJpeg = null;
        thumb.setImageBitmap(null);
        removePhotoBtn.setEnabled(false);
    }

    // ---------------------------------------------------------------- настройки

    private void openSettings() {
        final ScrollView sv = new ScrollView(this);
        final LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(10), dp(6), dp(10), dp(6));
        sv.addView(l);

        l.addView(label("Какая нейросеть отвечает"));
        final Spinner provider = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item,
                new String[]{"Gemini (понимает фото)", "DeepSeek (только текст)"});
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        provider.setAdapter(ad);
        provider.setSelection(prefs.getString("provider", "gemini").equals("deepseek") ? 1 : 0);
        l.addView(provider);

        l.addView(label("Gemini: ключ API"));
        final EditText gKey = field(prefs.getString("gemini_key", ""));
        l.addView(gKey);
        l.addView(label("Gemini: модель"));
        final EditText gModel = field(prefs.getString("gemini_model", defaultModel("gemini")));
        l.addView(gModel);
        l.addView(label("Прокси для Gemini (необязательно): адрес без https://, например oldai.name.workers.dev. "
                + "Если указан, запросы идут через него, а ключ можно оставить пустым."));
        final EditText pHost = field(prefs.getString("proxy_host", ""));
        l.addView(pHost);
        l.addView(label("Пароль прокси (если задан в прокси)"));
        final EditText pPass = field(prefs.getString("proxy_pass", ""));
        l.addView(pPass);

        l.addView(makeButton("Список моделей Gemini", new View.OnClickListener() {
            public void onClick(View v) {
                listModels("gemini", gKey.getText().toString().trim(), gModel,
                        pHost.getText().toString().trim(), pPass.getText().toString().trim());
            }
        }));

        l.addView(label("DeepSeek: ключ API"));
        final EditText dKey = field(prefs.getString("deepseek_key", ""));
        l.addView(dKey);
        l.addView(label("DeepSeek: модель"));
        final EditText dModel = field(prefs.getString("deepseek_model", defaultModel("deepseek")));
        l.addView(dModel);
        l.addView(makeButton("Список моделей DeepSeek", new View.OnClickListener() {
            public void onClick(View v) {
                listModels("deepseek", dKey.getText().toString().trim(), dModel, "", "");
            }
        }));

        final AlertDialog[] holder = new AlertDialog[1];
        l.addView(label("Ключи можно положить файлом oldai.txt в корень карты памяти "
                + "(строки gemini=КЛЮЧ и deepseek=КЛЮЧ), чтобы не набирать на телефоне."));
        l.addView(makeButton("Взять ключи из oldai.txt", new View.OnClickListener() {
            public void onClick(View v) {
                String res = importKeysFromFile();
                Toast.makeText(MainActivity.this, res, Toast.LENGTH_LONG).show();
                holder[0].dismiss();
                openSettings();
            }
        }));

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("Настройки");
        b.setView(sv);
        b.setPositiveButton("Сохранить", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int which) {
                prefs.edit()
                        .putString("provider", provider.getSelectedItemPosition() == 1 ? "deepseek" : "gemini")
                        .putString("gemini_key", gKey.getText().toString().trim())
                        .putString("gemini_model", gModel.getText().toString().trim())
                        .putString("proxy_host", AiClient.cleanHost(pHost.getText().toString()))
                        .putString("proxy_pass", pPass.getText().toString().trim())
                        .putString("deepseek_key", dKey.getText().toString().trim())
                        .putString("deepseek_model", dModel.getText().toString().trim())
                        .commit();
            }
        });
        b.setNegativeButton("Отмена", null);
        holder[0] = b.create();
        holder[0].show();
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setPadding(0, dp(8), 0, 0);
        return t;
    }

    private EditText field(String value) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setText(value);
        return e;
    }

    private void listModels(final String provider, final String key, final EditText target,
                            final String proxy, final String proxyPass) {
        if (key.length() == 0 && !(provider.equals("gemini") && proxy.length() > 0)) {
            Toast.makeText(this, "Сначала впиши ключ", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Загружаю список…", Toast.LENGTH_SHORT).show();
        new AsyncTask<Void, Void, Object>() {
            @Override
            protected Object doInBackground(Void... params) {
                try {
                    AiClient c = new AiClient(getVerifier(),
                            provider.equals("gemini") ? proxy : "", proxyPass);
                    return provider.equals("deepseek") ? c.deepseekModels(key) : c.geminiModels(key);
                } catch (Throwable t) {
                    return describe(t);
                }
            }

            @Override
            protected void onPostExecute(Object r) {
                if (r instanceof String) {
                    Toast.makeText(MainActivity.this, (String) r, Toast.LENGTH_LONG).show();
                    return;
                }
                final String[] names = (String[]) r;
                if (names.length == 0) {
                    Toast.makeText(MainActivity.this, "Список пуст", Toast.LENGTH_LONG).show();
                    return;
                }
                Arrays.sort(names);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Выбери модель")
                        .setItems(names, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                target.setText(names[which]);
                            }
                        })
                        .show();
            }
        }.execute();
    }

    /** Читает /sdcard/oldai.txt: строки вида gemini=КЛЮЧ, deepseek=КЛЮЧ, gemini_model=..., provider=... */
    private String importKeysFromFile() {
        File f = new File(Environment.getExternalStorageDirectory(), "oldai.txt");
        if (!f.exists()) {
            return "Файл oldai.txt не найден в корне карты памяти";
        }
        SharedPreferences.Editor ed = prefs.edit();
        int n = 0;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.replace("﻿", "").trim();
                    int eq = line.indexOf('=');
                    if (line.length() == 0 || line.startsWith("#") || eq <= 0) {
                        continue;
                    }
                    String name = line.substring(0, eq).trim().toLowerCase(Locale.US);
                    String val = line.substring(eq + 1).trim();
                    if (val.length() >= 2 && (val.startsWith("\"") && val.endsWith("\""))) {
                        val = val.substring(1, val.length() - 1);
                    }
                    if (name.equals("gemini")) {
                        name = "gemini_key";
                    } else if (name.equals("deepseek")) {
                        name = "deepseek_key";
                    } else if (name.equals("proxy")) {
                        name = "proxy_host";
                        val = AiClient.cleanHost(val);
                    }
                    if (name.equals("gemini_key") || name.equals("deepseek_key")
                            || name.equals("proxy_host") || name.equals("proxy_pass")
                            || name.equals("gemini_model") || name.equals("deepseek_model")
                            || (name.equals("provider") && (val.equals("gemini") || val.equals("deepseek")))) {
                        ed.putString(name, val);
                        n++;
                    }
                }
            } finally {
                r.close();
            }
        } catch (IOException e) {
            return "Не удалось прочитать oldai.txt: " + e.getMessage();
        }
        ed.commit();
        return n == 0 ? "В oldai.txt не нашлось подходящих строк" : "Загружено настроек: " + n;
    }
}
