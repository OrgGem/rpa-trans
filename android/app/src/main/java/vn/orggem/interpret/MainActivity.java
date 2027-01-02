package vn.orggem.interpret;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Single foreground session. Credentials and captions never enter saved instance state. */
public final class MainActivity extends Activity implements Session.Ui {
    private static final int INK = 0xFF152D32, MUTED = 0xFF4F696F, TEAL = 0xFF006E61;
    private static final int PALE = 0xFFE0F5EC, LINE = 0xFFDCE5E5, RED = 0xFFAD343C;
    private static final int[] COLORS = {TEAL, 0xFF6850A0, 0xFF9B4C18};
    private static final String[] LANG = {"Tự động", "Tiếng Anh", "Tiếng Trung"};
    // Session and the native engine use stable method IDs independent of display order.
    private static final int ULTRA = Session.ULTRA;
    private static final int[] MODE_ORDER = BuildConfig.API_ONLY
            ? new int[]{ULTRA, 0} : new int[]{ULTRA, 0, 1, 2};
    private static final String[] MODE = {"Dịch nhanh", "Nói lần lượt", "Nói cùng lúc", "Ultra Live"};
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int FILL = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int PERMISSION_MIC = 17;
    private static final String HEADSET_REQUIRED =
            "Hãy kết nối tai nghe Bluetooth hoặc tắt giọng AI để đọc phụ đề.";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ScrollView scroll;
    private LinearLayout page, setup, live;
    private RadioGroup source, mode;
    private TextView warning, cost, filterHint, voiceHint, statusTitle, statusDetail, latency;
    private EditText token;
    private ApiKeyVault vault;
    private TextView accessTitle, accessHint;
    private Button editKey, removeKey;
    private boolean deletingKey;
    private CheckBox consent;
    private Switch voice;
    private TextView activeRoute;
    private boolean manualVoice, syncingVoice;
    private AudioManager watchedAudio;
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { refreshOutput(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { refreshOutput(); }
    };
    private Button action;
    private Chronometer clock;
    private Session running;
    private Caption[] captions;
    private boolean pendingPermission;
    private boolean resumed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root = column();
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(i.left, i.top, i.right, i.bottom);
                return insets;
            });
        }
        LinearLayout shell = new LinearLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                int w = Math.min(MeasureSpec.getSize(width), dp(620));
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), height);
            }
        };
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(dp(18), 0, dp(18), dp(14));
        root.addView(shell, FILL, FILL);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        shell.addView(scroll, new LinearLayout.LayoutParams(FILL, 0, 1));
        page = column();
        page.setPadding(0, dp(18), 0, dp(12));
        page.setFocusableInTouchMode(true);
        page.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 30) {
            page.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        scroll.addView(page, FILL, WRAP);
        LinearLayout brand = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_trans);
        brand.addView(icon, dp(38), dp(38));
        TextView name = text(getString(R.string.app_name), 22, INK, true);
        name.setPadding(dp(10), 0, dp(4), 0);
        brand.addView(name, flex());
        brand.addView(text("→  Tiếng Việt", 13, TEAL, true));
        page.addView(brand);
        setup = column();
        page.addView(setup);
        vault = new ApiKeyVault(this);
        buildSetup();

        warning = text("", 14, RED, false);
        warning.setId(R.id.warning);
        warning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        warning.setVisibility(View.GONE);
        warning.setPadding(dp(4), dp(5), dp(4), dp(8));
        shell.addView(warning);
        action = new Button(this);
        action.setId(R.id.action);
        action.setTextSize(16);
        action.setTypeface(Typeface.DEFAULT_BOLD);
        action.setTextColor(Color.WHITE);
        action.setAllCaps(false);
        action.setMinHeight(dp(54));
        action.setOnClickListener(v -> {
            if (running != null) endSession(null);
            else if (live != null) reset();
            else requestStart();
        });
        shell.addView(action, FILL, WRAP);
        button("Bắt đầu dịch", TEAL);
        setContentView(root);
        page.requestFocus();
    }

    private void buildSetup() {
        LinearLayout settings = card(setup, 18);
        settings.addView(text("Chế độ dịch", 15, INK, true));
        mode = new RadioGroup(this);
        mode.setId(R.id.mode);
        String[] details = {BuildConfig.API_ONLY ? "Dùng WebSocket khi mạng chặn WebRTC."
                : "Có thể lọc tiếng Anh hoặc tiếng Trung.",
                "Tự phân biệt tối đa 3 người thay phiên nói.",
                "Thử nghiệm với 3 người, mỗi người nói mẫu 4 giây.",
                "Dịch khi đang nghe, tự nhận ngôn ngữ."};
        for (int method : MODE_ORDER) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setTextSize(15);
            option.setTextColor(INK);
            option.setPadding(dp(6), dp(9), dp(7), dp(9));
            option.setMinHeight(dp(56));
            StateListDrawable background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_checked}, shape(0xFFEEF9F5, 12, 0));
            option.setBackground(new RippleDrawable(ColorStateList.valueOf(0x18006E61), background, null));
            String title = method == ULTRA ? "Ultra Live  ·  WebRTC" : MODE[method];
            SpannableString label = new SpannableString(title + "\n" + details[method]);
            int end = title.length();
            int flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
            label.setSpan(new StyleSpan(Typeface.BOLD), 0, end, flags);
            label.setSpan(new RelativeSizeSpan(0.88f), end, label.length(), flags);
            label.setSpan(new ForegroundColorSpan(MUTED), end, label.length(), flags);
            option.setText(label);
            mode.addView(option, FILL, WRAP);
        }
        add(settings, mode, 9);

        TextView sourceTitle = text("Ngôn ngữ nghe", 15, INK, true);
        add(settings, sourceTitle, 12);
        source = new RadioGroup(this);
        source.setId(R.id.source);
        source.setOrientation(LinearLayout.HORIZONTAL);
        source.setBackground(shape(0xFFF0F4F4, 12, 0));
        source.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (String label : LANG) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(label);
            option.setGravity(Gravity.CENTER);
            option.setButtonDrawable(null);
            option.setPadding(dp(2), dp(5), dp(2), dp(5));
            option.setTextSize(13);
            option.setTypeface(Typeface.DEFAULT_BOLD);
            option.setMinHeight(dp(48));
            option.setTextColor(new ColorStateList(new int[][]{
                    {android.R.attr.state_checked}, {}}, new int[]{Color.WHITE, MUTED}));
            StateListDrawable background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_checked}, shape(TEAL, 10, 0));
            option.setBackground(background);
            source.addView(option, new RadioGroup.LayoutParams(0, WRAP, 1));
        }
        add(settings, source, 10);
        filterHint = text(BuildConfig.API_ONLY
                ? "Lọc theo chữ Latin hoặc chữ Hán trong phụ đề gốc. Có thể nhầm ngôn ngữ hoặc chậm hơn Tự động."
                : "Lọc theo phụ đề gốc có thể làm bản dịch đến chậm hoặc bỏ sót lời.", 13, MUTED, false);
        filterHint.setId(R.id.filter_hint);
        add(settings, filterHint, 7);
        source.setOnCheckedChangeListener((g, id) -> filterHint.setVisibility(
                source.getVisibility() == View.GONE || index(source) == 0 ? View.GONE : View.VISIBLE));
        source.check(source.getChildAt(0).getId());
        cost = text("", 13, TEAL, true);
        cost.setId(R.id.cost);
        cost.setPadding(dp(10), dp(8), dp(10), dp(8));
        cost.setBackground(shape(PALE, 9, 0));
        add(settings, cost, 10);
        mode.setOnCheckedChangeListener((group, id) -> {
            boolean ultra = selectedMode() == ULTRA;
            sourceTitle.setVisibility(ultra ? View.GONE : View.VISIBLE);
            source.setVisibility(ultra ? View.GONE : View.VISIBLE);
            filterHint.setVisibility(selectedSource() == 0 ? View.GONE : View.VISIBLE);
            boolean multi = multiSpeaker(selectedMode());
            cost.setText(BuildConfig.API_ONLY ? "1 phiên OpenAI có tính phí. Dịch chung các giọng nói."
                    : multi ? "3 phiên OpenAI đồng thời, tính phí riêng từng phiên."
                    : "1 phiên OpenAI có tính phí.");
            cost.setTextColor(multi ? 0xFF874914 : TEAL);
            cost.setBackground(shape(multi ? 0xFFFFEDD8 : PALE, 9, 0));
        });
        mode.check(mode.getChildAt(0).getId());

        voice = new Switch(this);
        voice.setId(R.id.voice);
        voice.setText(R.string.bt_audio);
        voice.setTextSize(15);
        voice.setTypeface(Typeface.DEFAULT_BOLD);
        voice.setTextColor(INK);
        voice.setSwitchPadding(dp(10));
        voice.setMinHeight(dp(48));
        add(settings, voice, 7);
        voiceHint = text("", 13, MUTED, false);
        settings.addView(voiceHint);
        voice.setOnCheckedChangeListener((v, checked) -> {
            if (!syncingVoice) manualVoice = true;
            showOutput();
        });
        showOutput();

        LinearLayout access = card(setup, 12);
        accessTitle = text("OpenAI API key", 15, INK, true);
        access.addView(accessTitle);
        token = new EditText(this);
        token.setId(R.id.token);
        token.setSaveEnabled(false);
        accessTitle.setLabelFor(token.getId());
        token.setSingleLine();
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        token.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        token.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        token.setHint("Dán API key sk-… hoặc mã ek_…");
        token.setHintTextColor(MUTED);
        token.setTextColor(INK);
        token.setTextSize(15);
        token.setBackground(shape(0xFFF9FBFB, 10, LINE));
        token.setPadding(dp(12), dp(11), dp(12), dp(11));
        token.setMinHeight(dp(50));
        add(access, token, 9);
        accessHint = text("", 13, MUTED, false);
        add(access, accessHint, 7);
        LinearLayout keyActions = row();
        editKey = keyButton(R.id.edit_key, TEAL);
        removeKey = keyButton(R.id.remove_key, RED);
        keyActions.addView(editKey, flex());
        keyActions.addView(removeKey, flex());
        access.addView(keyActions);
        editKey.setOnClickListener(v -> {
            boolean edit = token.getVisibility() != View.VISIBLE;
            token.setText("");
            warning.setVisibility(View.GONE);
            renderAccess(edit);
            if (edit) token.requestFocus();
            else page.requestFocus();
        });
        removeKey.setText(R.string.remove_key);
        removeKey.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Xóa API key trên máy này?")
                .setMessage("Khóa vẫn còn hiệu lực trên OpenAI. Lần dịch sau bạn cần nhập lại khóa hoặc mã phiên.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton(R.string.remove_key, (dialog, which) -> deleteSavedKey())
                .show());
        renderAccess(false);
        consent = new CheckBox(this);
        consent.setId(R.id.consent);
        consent.setSaveEnabled(false);
        consent.setText(R.string.consent);
        consent.setTextSize(14);
        consent.setTextColor(INK);
        consent.setPadding(dp(7), dp(7), dp(4), dp(7));
        consent.setMinHeight(dp(48));
        add(setup, consent, 7);
    }

    private Button keyButton(int id, int color) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setId(id);
        button.setAllCaps(false);
        button.setTextColor(color);
        button.setTextSize(14);
        button.setMinHeight(dp(48));
        return button;
    }

    private void renderAccess(boolean edit) {
        boolean saved = vault.hasSavedKey();
        boolean useSaved = saved && !edit;
        if (useSaved) token.setText("");
        accessTitle.setText(useSaved ? "Đã lưu API key OpenAI" : "OpenAI API key");
        accessTitle.setTextColor(useSaved ? TEAL : INK);
        token.setVisibility(useSaved ? View.GONE : View.VISIBLE);
        editKey.setVisibility(saved ? View.VISIBLE : View.GONE);
        editKey.setText(edit ? "Hủy thay đổi" : "Đổi khóa");
        removeKey.setVisibility(useSaved ? View.VISIBLE : View.GONE);
        accessHint.setText(useSaved ? R.string.key_saved_hint
                : saved ? R.string.key_edit_hint : R.string.key_entry_hint);
    }

    private void deleteSavedKey() {
        if (deletingKey || live != null || isDestroyed()) return;
        deletingKey = true;
        token.setText("");
        action.setEnabled(false);
        editKey.setEnabled(false);
        removeKey.setEnabled(false);
        warning.setVisibility(View.GONE);
        worker.execute(() -> {
            boolean failed = false;
            try {
                vault.clear();
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                failed = true;
            }
            boolean showFailure = failed;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                deletingKey = false;
                action.setEnabled(true);
                editKey.setEnabled(true);
                removeKey.setEnabled(true);
                renderAccess(false);
                if (showFailure) warn("Không thể xóa khóa trên máy. Hãy thử lại.");
            });
        });
    }

    // Only the setup screen follows newly connected headsets. Never override a manual choice.
    private void watchOutput() {
        if (!resumed || live != null || watchedAudio != null) return;
        watchedAudio = getSystemService(AudioManager.class);
        if (watchedAudio != null) watchedAudio.registerAudioDeviceCallback(devices, null);
        refreshOutput();
    }

    private void unwatchOutput() {
        if (watchedAudio != null) watchedAudio.unregisterAudioDeviceCallback(devices);
        watchedAudio = null;
    }

    private void refreshOutput() {
        if (!resumed || live != null || pendingPermission) return;
        boolean available = PhoneAudio.available(this);
        if (!manualVoice) {
            syncingVoice = true;
            voice.setChecked(available);
            syncingVoice = false;
        }
        if (available && HEADSET_REQUIRED.contentEquals(warning.getText())) warning.setVisibility(View.GONE);
    }

    private void showOutput() {
        voiceHint.setText(voice.isChecked()
                ? "Thu bằng micrô điện thoại. Chọn tai nghe Bluetooth làm đầu ra đa phương tiện để nghe bản dịch."
                : "Thu bằng micrô điện thoại, chỉ hiện phụ đề. Để nghe, hãy kết nối tai nghe Bluetooth và bật giọng AI.");
        if (!voice.isChecked() && warning != null && HEADSET_REQUIRED.contentEquals(warning.getText())) {
            warning.setVisibility(View.GONE);
        }
    }

    int selectedMode() {
        int row = index(mode);
        return row < 0 ? ULTRA : MODE_ORDER[row];
    }

    int selectedSource() {
        return selectedMode() == ULTRA ? 0 : Math.max(0, index(source));
    }

    private static boolean multiSpeaker(int method) {
        return method == 1 || method == 2;
    }

    private void requestStart() {
        if (deletingKey || !resumed) return;
        boolean useSaved = token.getVisibility() == View.GONE;
        String key = useSaved ? null : token.getText().toString().trim();
        if (!useSaved && !TranslationToken.validApiKey(key) && !TranslationToken.validToken(key)) {
            token.setText("");
            token.requestFocus();
            warn("Hãy nhập API key OpenAI bắt đầu bằng sk- hoặc mã phiên ek_ hợp lệ.");
            return;
        }
        if (!consent.isChecked()) {
            scroll.fullScroll(View.FOCUS_DOWN);
            warn("Hãy xác nhận sự đồng ý của những người tham gia.");
            return;
        }
        if (voice.isChecked() && !PhoneAudio.available(this)) {
            warn(HEADSET_REQUIRED);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingPermission = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_MIC);
            return;
        }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(token.getWindowToken(), 0);
        token.setText("");
        token.clearFocus();
        warning.setVisibility(View.GONE);
        int selected = selectedMode();
        int language = selectedSource();
        showLive(language, selected, voice.isChecked());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        running = new Session(this, worker, this, voice.isChecked(), vault, new TranslationToken(this));
        running.begin(key, language, selected, voice.isChecked());
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != PERMISSION_MIC || !pendingPermission) return;
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
            pendingPermission = false;
            warn("Cần quyền micrô để dịch. Hãy cấp quyền trong cài đặt ứng dụng.");
        } else if (resumed) {
            pendingPermission = false;
            requestStart();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (pendingPermission && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            pendingPermission = false;
            requestStart();
        }
        watchOutput();
    }

    @Override protected void onPause() {
        resumed = false;
        unwatchOutput();
        if (running != null) endSession("Đã dừng vì ứng dụng không còn ở phía trước.");
        super.onPause();
    }

    @Override protected void onStop() {
        pendingPermission = false;
        token.setText("");
        consent.setChecked(false);
        if (live == null) renderAccess(false);
        else reset();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (running != null) running.close();
        worker.shutdown();
        super.onDestroy();
    }

    // Rendering this view alone starts neither an audio device nor a connection.
    void showLive(int language, int method, boolean speak) {
        unwatchOutput();
        setup.setVisibility(View.GONE);
        live = column();
        page.addView(live);
        LinearLayout hero = column();
        hero.setPadding(dp(18), dp(17), dp(18), dp(18));
        hero.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0B393F, 0xFF09554D}));
        ((GradientDrawable) hero.getBackground()).setCornerRadius(dp(20));
        add(live, hero, 18);
        LinearLayout line = row();
        statusTitle = text("Đang chuẩn bị", 16, 0xFF9CF6D1, true);
        line.addView(statusTitle, flex());
        clock = new Chronometer(this);
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(16);
        clock.setTypeface(Typeface.MONOSPACE);
        line.addView(clock);
        hero.addView(line);
        statusDetail = text(method == ULTRA ? "Đang mở Ultra Live…" : "Đang mở phiên dịch…",
                20, Color.WHITE, true);
        statusDetail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(hero, statusDetail, 14);
        add(hero, text(LANG[language] + "   ·   " + MODE[method], 13, 0xFFCEEAE8, false), 14);
        activeRoute = text(speak ? "Micrô điện thoại → tai nghe Bluetooth" : "Micrô điện thoại → phụ đề",
                14, 0xFF9CF6D1, true);
        activeRoute.setVisibility(View.GONE);
        add(hero, activeRoute, 6);
        clock.setBase(SystemClock.elapsedRealtime());
        clock.start();
        captions = new Caption[multiSpeaker(method) ? 3 : 1];
        for (int i = 0; i < captions.length; i++) captions[i] = new Caption(i);
        if (method == ULTRA) {
            LinearLayout stats = card(live, 12);
            stats.addView(text("Độ trễ WebRTC", 15, TEAL, true));
            latency = text("Đang chờ số liệu…", 14, MUTED, false);
            latency.setId(R.id.latency);
            latency.setLineSpacing(dp(3), 1);
            add(stats, latency, 8);
        }
        add(live, text("Giữ ứng dụng ở phía trước để tiếp tục dịch. Rời ứng dụng sẽ dừng micrô và xóa phụ đề.",
                13, MUTED, false), 14);
        button("Dừng dịch", RED);
        scroll.scrollTo(0, 0);
    }

    @Override public void status(int code, String message) {
        if (live == null) return;
        if (code == 2) {
            endSession(message == null || message.isEmpty()
                    ? "Không mở được phiên dịch. Hãy kiểm tra mạng và thử lại." : message);
            return;
        }
        if (code == 3) {
            statusTitle.setText(R.string.connected);
            activeRoute.setVisibility(View.VISIBLE);
        }
        if (message != null && !message.isEmpty()) statusDetail.setText(message);
        else if (code == 3) statusDetail.setText(R.string.listening);
    }

    @Override public void transcript(int speaker, boolean original, String delta) {
        if (captions != null && speaker >= 0 && speaker < captions.length) captions[speaker].append(original, delta);
    }

    @Override public void metrics(String details) {
        if (latency != null && details != null && !details.isEmpty()) latency.setText(details);
    }

    private void endSession(String message) {
        if (running != null) running.close();
        running = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        clock.stop();
        latency = null;
        activeRoute.setVisibility(View.GONE);
        statusTitle.setText(R.string.stopped);
        statusDetail.setText(message == null ? "Phiên dịch đã kết thúc" : message);
        button("Xóa phụ đề và quay lại", TEAL);
        if (message != null) scroll.smoothScrollTo(0, 0);
    }

    private void reset() {
        if (live == null) return;
        page.removeView(live);
        live = null;
        captions = null;
        clock = null;
        statusTitle = null;
        statusDetail = null;
        activeRoute = null;
        latency = null;
        consent.setChecked(false);
        renderAccess(false);
        setup.setVisibility(View.VISIBLE);
        watchOutput();
        button("Bắt đầu dịch", TEAL);
        scroll.scrollTo(0, 0);
    }

    private final class Caption {
        private final TextView vietnamese, original;
        private final TextView toggle;
        private final StringBuilder target = new StringBuilder(), input = new StringBuilder();
        private boolean expanded;
        private final int limit;

        Caption(int position) {
            int accent = COLORS[position];
            boolean single = captions.length == 1;
            limit = single ? 420 : 120;
            LinearLayout panel = card(live, 12);
            LinearLayout header = row();
            TextView who = text(single ? "Tiếng Việt" : "Người " + (char) ('A' + position),
                    15, accent, true);
            header.addView(who, flex());
            toggle = text("Xem thêm", 13, MUTED, true);
            toggle.setGravity(Gravity.CENTER);
            toggle.setMinHeight(dp(48));
            toggle.setMinWidth(dp(80));
            toggle.setVisibility(View.GONE);
            toggle.setOnClickListener(v -> {
                expanded = !expanded;
                render();
            });
            header.addView(toggle);
            panel.addView(header);
            vietnamese = text("Đang chờ lời dịch…", single ? 23 : 19, MUTED, false);
            vietnamese.setLineSpacing(dp(3), 1);
            add(panel, vietnamese, 7);
            original = text("", 15, MUTED, false);
            original.setVisibility(View.GONE);
            add(panel, original, 8);
        }

        void append(boolean isOriginal, String delta) {
            StringBuilder text = isOriginal ? input : target;
            text.append(delta);
            if (text.length() > 2400) text.delete(0, boundary(text, 2400));
            render();
        }

        private int boundary(StringBuilder text, int length) {
            int start = Math.max(0, text.length() - length);
            if (start < text.length() && Character.isLowSurrogate(text.charAt(start))) start++;
            return start;
        }

        private String tail(StringBuilder text) {
            int start = expanded ? 0 : boundary(text, limit);
            return start == 0 ? text.toString() : "…" + text.substring(start);
        }

        private void render() {
            if (target.length() != 0) {
                vietnamese.setTextColor(INK);
                vietnamese.setText(tail(target));
            }
            if (input.length() != 0) {
                original.setVisibility(View.VISIBLE);
                original.setText(tail(input));
            }
            if (input.length() > limit || target.length() > limit) {
                toggle.setVisibility(View.VISIBLE);
                toggle.setText(expanded ? "Thu gọn" : "Xem thêm");
            }
        }
    }

    private void warn(String message) {
        warning.setText(message);
        warning.setVisibility(View.VISIBLE);
    }

    private void button(String label, int color) {
        action.setText(label);
        action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),
                shape(color, 16, 0), null));
    }

    private int index(RadioGroup group) {
        return group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));
    }

    private LinearLayout card(LinearLayout parent, int top) {
        LinearLayout card = column();
        card.setBackground(shape(Color.WHITE, 19, LINE));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        add(parent, card, top);
        return card;
    }

    private GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable box = new GradientDrawable();
        box.setColor(color);
        box.setCornerRadius(dp(radius));
        if (border != 0) box.setStroke(dp(1), border);
        return box;
    }

    private LinearLayout column() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        return panel;
    }

    private LinearLayout row() {
        LinearLayout panel = new LinearLayout(this);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        return panel;
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(sp);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT_BOLD);
        return label;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FILL, WRAP);
        lp.topMargin = dp(top);
        parent.addView(child, lp);
    }

    private LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, WRAP, 1);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
