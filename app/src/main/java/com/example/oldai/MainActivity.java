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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 1;
    private static final int REQ_GALLERY = 2;
    private static final int MAX_SIDE = 1600;      // длинная сторона фото, пикселей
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
        final Providers.P prov = Providers.byId(prefs.getString("provider", "gemini"));
        final String key = prefs.getString(prov.id + "_key", "").trim();
        final String model = prefs.getString(prov.id + "_model", prov.model).trim();
        final String proxy = prefs.getString(Providers.addrKey(prov.id), Defaults.addrFor(prov.id)).trim();
        final String proxyPass = prefs.getString("proxy_pass", "").trim();
        if (prov.host.length() == 0 && proxy.length() == 0) {
            appendChat("Для «" + prov.title + "» впиши адрес в «Настройках».");
            openSettings();
            return;
        }
        if (key.length() == 0 && proxy.length() == 0) {
            appendChat("Сначала впиши ключ API в «Настройках».");
            openSettings();
            return;
        }
        // Нейросеть без зрения (DeepSeek): текст с фото распознаётся на телефоне и уходит ей как текст
        final boolean viaOcr = img != null && !prov.vision;

        appendChat("Вы: " + (img != null ? "[фото] " : "") + prompt);
        if (viaOcr) {
            appendChat("(Текст с фото распознаётся на телефоне, это может занять до минуты. "
                    + "Отвечает " + prov.title + ".)");
            statusView.setText("Распознаю текст…");
        }
        input.setText("");
        clearPhoto();
        setBusy(true);

        final List<String[]> hist = new ArrayList<String[]>(history);
        new AsyncTask<Void, Void, String[]>() {
            @Override
            protected String[] doInBackground(Void... params) {
                try {
                    String text = prompt;
                    byte[] photo = img;
                    String recognized = "";
                    if (viaOcr) {
                        try {
                            recognized = Ocr.recognize(MainActivity.this, img, "rus+eng");
                        } catch (Throwable t) {
                            return new String[]{"err", "Не удалось распознать текст на фото: " + describe(t)};
                        }
                        if (recognized.length() == 0) {
                            return new String[]{"err", "Текст на фото не найден. Сфотографируй ближе, ровно и при "
                                    + "хорошем свете, чтобы текст занимал почти весь кадр."};
                        }
                        text = "[К сообщению приложено фото. Текст, распознанный на нём программой "
                                + "(возможны ошибки в буквах и цифрах):\n" + recognized + "\n]\n"
                                + (prompt.length() == 0
                                ? "Реши задачу или переведи этот текст." : prompt);
                        photo = null;
                    }
                    AiClient client = new AiClient(getVerifier(), prov, proxy, proxyPass);
                    return new String[]{"ok", client.chat(key, model, hist, text, photo), text, recognized};
                } catch (Throwable t) {
                    return new String[]{"err", describe(t)};
                }
            }

            @Override
            protected void onPostExecute(String[] result) {
                setBusy(false);
                if ("ok".equals(result[0])) {
                    String userText = result.length > 2 ? result[2] : (img != null ? "[фото] " : "") + prompt;
                    history.add(new String[]{"user", userText});
                    history.add(new String[]{"model", result[1]});
                    while (history.size() > MAX_HISTORY) {
                        history.remove(0);
                    }
                    if (result.length > 3 && result[3].length() > 0) {
                        appendChat("Распознано с фото:\n" + result[3]);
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

    private String[] loadEdit(String id) {
        Providers.P p = Providers.byId(id);
        return new String[]{
                prefs.getString(id + "_key", ""),
                prefs.getString(id + "_model", p.model),
                prefs.getString(Providers.addrKey(id), Defaults.addrFor(id))};
    }

    private static String addrHint(Providers.P p) {
        if (p.host.length() == 0) {
            return "Адрес (обязателен): например api.example.com/v1 или 192.168.1.5:11434/v1 "
                    + "(Ollama на ПК). IP без https:// идёт обычным HTTP.";
        }
        return "Свой адрес вместо официального (необязательно): имя сайта или IP, например "
                + "oldai.name.workers.dev, 192.168.1.5:8080 или 104.21.5.10@oldai.name.workers.dev "
                + "(IP Cloudflare и имя). Если указан, запросы идут туда, "
                + "а ключ можно оставить пустым, если он задан на том конце.";
    }

    private void openSettings() {
        final ScrollView sv = new ScrollView(this);
        final LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(10), dp(6), dp(10), dp(6));
        sv.addView(l);

        l.addView(label("Какая нейросеть отвечает"));
        final Spinner spin = new Spinner(this);
        String[] titles = new String[Providers.ALL.length];
        for (int i = 0; i < titles.length; i++) {
            titles[i] = Providers.ALL[i].title + (Providers.ALL[i].vision ? "" : " (с фото: распознаёт текст)");
        }
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, titles);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spin.setAdapter(ad);
        final String startId = Providers.byId(prefs.getString("provider", "gemini")).id;
        spin.setSelection(Providers.indexOf(startId));
        l.addView(spin);

        final String[] cur = {startId};
        final HashMap<String, String[]> edits = new HashMap<String, String[]>();
        String[] first = loadEdit(startId);

        l.addView(label("Ключ API"));
        final EditText keyF = field(first[0]);
        l.addView(keyF);
        l.addView(label("Модель (или выбери из списка кнопкой ниже)"));
        final EditText modelF = field(first[1]);
        l.addView(modelF);
        final TextView addrLabel = label(addrHint(Providers.byId(startId)));
        l.addView(addrLabel);
        final EditText addrF = field(first[2]);
        l.addView(addrF);
        l.addView(label("Пароль адреса (общий, нужен только если задан на том конце)"));
        final EditText pPass = field(prefs.getString("proxy_pass", ""));
        l.addView(pPass);

        l.addView(makeButton("Список моделей", new View.OnClickListener() {
            public void onClick(View v) {
                listModels(Providers.byId(cur[0]), keyF.getText().toString().trim(), modelF,
                        addrF.getText().toString().trim(), pPass.getText().toString().trim());
            }
        }));

        spin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                String newId = Providers.ALL[pos].id;
                if (newId.equals(cur[0])) {
                    return;
                }
                edits.put(cur[0], new String[]{keyF.getText().toString(), modelF.getText().toString(),
                        addrF.getText().toString()});
                cur[0] = newId;
                String[] v = edits.get(newId);
                if (v == null) {
                    v = loadEdit(newId);
                }
                keyF.setText(v[0]);
                modelF.setText(v[1]);
                addrF.setText(v[2]);
                addrLabel.setText(addrHint(Providers.byId(newId)));
            }

            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        final AlertDialog[] holder = new AlertDialog[1];
        l.addView(label("Ключи можно положить файлом oldai.txt в корень карты памяти, чтобы не набирать "
                + "на телефоне. Строки: provider=openai, openai_key=КЛЮЧ, openai_model=МОДЕЛЬ, "
                + "openai_addr=АДРЕС (вместо openai: gemini, deepseek, anthropic, openrouter, groq, custom)."));
        l.addView(makeButton("Взять настройки из oldai.txt", new View.OnClickListener() {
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
                edits.put(cur[0], new String[]{keyF.getText().toString(), modelF.getText().toString(),
                        addrF.getText().toString()});
                SharedPreferences.Editor ed = prefs.edit();
                ed.putString("provider", cur[0]);
                ed.putString("proxy_pass", pPass.getText().toString().trim());
                for (java.util.Map.Entry<String, String[]> en : edits.entrySet()) {
                    String id = en.getKey();
                    String[] v = en.getValue();
                    ed.putString(id + "_key", v[0].trim());
                    ed.putString(id + "_model", v[1].trim());
                    ed.putString(Providers.addrKey(id), AiClient.cleanAddress(v[2]));
                }
                ed.commit();
                String addr = AiClient.cleanAddress(addrF.getText().toString());
                if (addr.length() > 0 && !AiClient.parseEndpoint(addr, "x").tls) {
                    Toast.makeText(MainActivity.this,
                            "Внимание: связь с этим адресом без шифрования, ключ и вопросы видны в сети. "
                                    + "Используй только в своей домашней сети.", Toast.LENGTH_LONG).show();
                }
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

    private void listModels(final Providers.P prov, final String key, final EditText target,
                            final String proxy, final String proxyPass) {
        if (prov.host.length() == 0 && proxy.length() == 0) {
            Toast.makeText(this, "Сначала впиши адрес", Toast.LENGTH_SHORT).show();
            return;
        }
        if (key.length() == 0 && proxy.length() == 0) {
            Toast.makeText(this, "Сначала впиши ключ", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Загружаю список…", Toast.LENGTH_SHORT).show();
        new AsyncTask<Void, Void, Object>() {
            @Override
            protected Object doInBackground(Void... params) {
                try {
                    return new AiClient(getVerifier(), prov, proxy, proxyPass).models(key);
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

    /** Имя настройки для строки из oldai.txt или null, если такой нет. */
    private static String prefName(String name) {
        if (name.equals("proxy_pass") || name.equals("provider")) {
            return name;
        }
        // прежние имена
        if (name.equals("proxy") || name.equals("proxy_host")) {
            return "proxy_host";
        }
        if (name.equals("deepseek_proxy")) {
            return "deepseek_proxy";
        }
        for (int i = 0; i < Providers.ALL.length; i++) {
            String id = Providers.ALL[i].id;
            if (name.equals(id) || name.equals(id + "_key")) {
                return id + "_key";
            }
            if (name.equals(id + "_model")) {
                return id + "_model";
            }
            if (name.equals(id + "_addr")) {
                return Providers.addrKey(id);
            }
        }
        return null;
    }

    /** Читает /sdcard/oldai.txt: provider=..., ID_key=КЛЮЧ, ID_model=..., ID_addr=..., proxy_pass=... */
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
                    line = line.replace("\uFEFF", "").trim();
                    int eq = line.indexOf('=');
                    if (line.length() == 0 || line.startsWith("#") || eq <= 0) {
                        continue;
                    }
                    String name = prefName(line.substring(0, eq).trim().toLowerCase(Locale.US));
                    String val = line.substring(eq + 1).trim();
                    if (name == null) {
                        continue;
                    }
                    if (val.length() >= 2 && (val.startsWith("\"") && val.endsWith("\""))) {
                        val = val.substring(1, val.length() - 1);
                    }
                    if (name.equals("provider")) {
                        val = val.toLowerCase(Locale.US);
                        if (!Providers.byId(val).id.equals(val)) {
                            continue;
                        }
                    } else if (name.equals("proxy_host") || name.equals("deepseek_proxy")
                            || name.endsWith("_addr")) {
                        val = AiClient.cleanAddress(val);
                    }
                    ed.putString(name, val);
                    n++;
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
