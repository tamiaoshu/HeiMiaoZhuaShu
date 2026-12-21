package local.wearshifter.androidmouse;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.regex.Pattern;

/** 独立 APK 只依赖主程序公开保留的识别入口，避免依赖被 R8 内联的 Kotlin 工具类。 */
public final class SpeechVerification extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    private float[] readSamples(String name) throws Exception {
        try (var source = getContext().getAssets().open(name);
             var bytes = new java.io.ByteArrayOutputStream()) {
            byte[] parts = new byte[8192];
            for (int n; (n = source.read(parts)) > 0;) bytes.write(parts, 0, n);
            var pcm = ByteBuffer.wrap(bytes.toByteArray(), 44, bytes.size() - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
            float[] audio = new float[pcm.remaining()];
            for (int i = 0; i < audio.length; i++) audio[i] = pcm.get() / 32768f;
            return audio;
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static int count(String pattern, String text) {
        var matcher = Pattern.compile(pattern).matcher(text);
        int n = 0;
        while (matcher.find()) n++;
        return n;
    }

    @Override public void onStart() {
        var report = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try {
            float[] samples = readSamples("speech.wav");
            long start = SystemClock.elapsedRealtime();
            try (var model = new SpeechModel(getTargetContext())) {
                long loaded = SystemClock.elapsedRealtime();
                var pieces = new ArrayList<String>();
                int first = -1;
                try (var turn = model.new Turn(text -> { pieces.add(text); return null; })) {
                    for (int i = 0; i < samples.length; i += 1280) {
                        turn.feed(Arrays.copyOfRange(samples, i, Math.min(i + 1280, samples.length)), true);
                        if (!pieces.isEmpty() && first == -1) first = i / 16 + 80;
                    }
                    turn.finish();
                }
                long decoded = SystemClock.elapsedRealtime();
                check(first > 0 && first <= 3500 && pieces.size() > 4, "no streaming results");
                String mixed = pieces.get(pieces.size() - 1);
                report.putString("mixed", mixed);
                check(mixed.contains("昨天") && mixed.contains("星期三"), "missing first or last words");
                try (var turn = model.new Turn(text -> { throw new AssertionError("unexpected speech in silence"); })) {
                    for (int n = 0; n < 80; n++) turn.feed(new float[1280], true);
                    turn.finish();
                }
                float[] chinese = readSamples("zh.wav");
                String[] last = {""};
                try (var turn = model.new Turn(text -> { last[0] = text; return null; })) {
                    for (int n = 0; n < 7; n++) {
                        for (int i = 0; i < chinese.length; i += 1280)
                            turn.feed(Arrays.copyOfRange(chinese, i, Math.min(i + 1280, chinese.length)), true);
                        if (n < 6) for (int j = 0; j < 30; j++) turn.feed(new float[1280], true);
                    }
                    turn.finish();
                }
                report.putString("mandarin", last[0]);
                check(count("早上(9|九)点至下午(5|五)点", last[0]) == 7, "missing or repeated sentence, time or final syllable");
                check(count("开放时间", last[0]) == 7, "misrecognized Mandarin word");
                report.putString("stream", "PASS load=" + (loaded-start) + "ms decode10s=" + (decoded-loaded)
                    + "ms firstAudio=" + first + "ms snapshots=" + pieces.size() + " silence=0");
            }
            result = Activity.RESULT_OK;
        } catch (Throwable failure) {
            report.putString("stream", "FAIL " + Log.getStackTraceString(failure));
        }
        finish(result, report);
    }
}
