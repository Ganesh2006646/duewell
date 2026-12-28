package app.duewell.ledger;

import android.content.*;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import java.io.*;

/**
 * Manages 4 reusable user-recorded voice note clips (AAC/M4A, app-private storage, max 30s each).
 * Note: Android prohibits injecting recorded audio into live WhatsApp/cellular call microphones,
 * so clips are shared directly into WhatsApp chats as playable voice-note attachments via ShareProvider.
 */
final class VoiceClips {
    static final int SLOTS = 4;
    static final String[] DEFAULT_LABELS = {"Friendly check-in", "Due today", "Overdue follow-up", "Thank you note"};

    private MediaRecorder recorder;
    private MediaPlayer player;
    private int recordingSlot = -1;

    static File clipDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "voice_clips");
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        return dir;
    }

    static File clipFile(Context ctx, int slot) {
        if (slot < 1 || slot > SLOTS) throw new IllegalArgumentException("Invalid slot");
        return new File(clipDir(ctx), "duewell-clip-" + slot + ".m4a");
    }

    static boolean exists(Context ctx, int slot) {
        File f = clipFile(ctx, slot);
        return f.isFile() && f.length() > 0;
    }

    static String label(SharedPreferences prefs, String prefPrefix, int slot) {
        return prefs.getString(prefPrefix + "clip_label_" + slot, DEFAULT_LABELS[slot - 1]);
    }

    static void setLabel(SharedPreferences prefs, String prefPrefix, int slot, String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) clean = DEFAULT_LABELS[slot - 1];
        if (clean.length() > 40) clean = clean.substring(0, 40).trim();
        prefs.edit().putString(prefPrefix + "clip_label_" + slot, clean).apply();
    }

    static Uri shareUri(int slot) {
        return new Uri.Builder().scheme("content").authority(ShareProvider.AUTHORITY)
            .appendPath("duewell-clip-" + slot + ".m4a").build();
    }

    static int savedCount(Context ctx) {
        int n = 0;
        for (int i = 1; i <= SLOTS; i++) if (exists(ctx, i)) n++;
        return n;
    }

    int recordingSlot() { return recordingSlot; }

    void startRecording(Context ctx, int slot) throws IOException {
        startRecording(ctx, slot, null);
    }

    @SuppressWarnings("deprecation")
    void startRecording(Context ctx, int slot, Runnable onMaxDuration) throws IOException {
        stopPlayback();
        stopRecording();
        File target = clipFile(ctx, slot);
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(ctx) : new MediaRecorder();
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioEncodingBitRate(64000);
            r.setAudioSamplingRate(22050);
            r.setMaxDuration(30_000);
            r.setOnInfoListener((mr, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    stopRecording();
                    if (onMaxDuration != null) onMaxDuration.run();
                }
            });
            r.setOutputFile(target.getAbsolutePath());
            r.prepare();
            r.start();
            recorder = r;
            recordingSlot = slot;
        } catch (IOException | RuntimeException ex) {
            try { r.release(); } catch (RuntimeException ignored) {}
            throw ex instanceof IOException ? (IOException) ex : new IOException("Recorder failed", ex);
        }
    }

    void stopRecording() {
        MediaRecorder r = recorder;
        recorder = null;
        recordingSlot = -1;
        if (r == null) return;
        try { r.stop(); } catch (RuntimeException ignored) {}
        try { r.release(); } catch (RuntimeException ignored) {}
    }

    void play(Context ctx, int slot, Runnable onDone) throws IOException {
        stopRecording();
        stopPlayback();
        File f = clipFile(ctx, slot);
        if (!f.isFile() || f.length() == 0) throw new IOException("No recording saved");
        MediaPlayer p = new MediaPlayer();
        try {
            p.setDataSource(f.getAbsolutePath());
            p.setOnCompletionListener(mp -> {
                stopPlayback();
                if (onDone != null) onDone.run();
            });
            p.setOnErrorListener((mp, what, extra) -> {
                stopPlayback();
                return true;
            });
            p.prepare();
            p.start();
            player = p;
        } catch (IOException | RuntimeException ex) {
            try { p.release(); } catch (RuntimeException ignored) {}
            throw ex instanceof IOException ? (IOException) ex : new IOException("Playback failed", ex);
        }
    }

    void stopPlayback() {
        MediaPlayer p = player;
        player = null;
        if (p == null) return;
        try { p.stop(); } catch (RuntimeException ignored) {}
        try { p.release(); } catch (RuntimeException ignored) {}
    }

    void delete(Context ctx, int slot) {
        if (recordingSlot == slot) stopRecording();
        stopPlayback();
        //noinspection ResultOfMethodCallIgnored
        clipFile(ctx, slot).delete();
    }

    void release() {
        stopRecording();
        stopPlayback();
    }

    static void shareToWhatsApp(Context ctx, int slot, String caption) {
        Uri uri = shareUri(slot);
        Intent wa = new Intent(Intent.ACTION_SEND);
        wa.setType("audio/mp4");
        wa.setPackage("com.whatsapp");
        wa.putExtra(Intent.EXTRA_STREAM, uri);
        if (caption != null && !caption.isEmpty()) wa.putExtra(Intent.EXTRA_TEXT, caption);
        wa.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ctx.startActivity(wa);
        } catch (ActivityNotFoundException | SecurityException ex) {
            Intent chooser = new Intent(Intent.ACTION_SEND);
            chooser.setType("audio/mp4");
            chooser.putExtra(Intent.EXTRA_STREAM, uri);
            if (caption != null && !caption.isEmpty()) chooser.putExtra(Intent.EXTRA_TEXT, caption);
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(Intent.createChooser(chooser, "Share voice clip"));
        }
    }
}
