package app.duewell.ledger;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.util.UUID;

/**
 * Renders a crisp branded dynamic UPI repayment QR card Bitmap, writes it to a
 * pruned app-private cache directory, and returns a ShareProvider content URI.
 */
final class QrShare {
    private QrShare() {}

    static Bitmap renderCard(String upiUri, String payeeName, String vpa, String amountLabel, String note, String dateLabel) {
        QrCode qr = QrCode.encodeText(upiUri);
        int quiet = 4;
        int totalModules = qr.size + quiet * 2;
        int targetQrPx = 560;
        int scale = Math.max(8, targetQrPx / totalModules);
        int qrPx = totalModules * scale;

        int width = Math.max(760, qrPx + 120);
        int height = qrPx + 310;
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.WHITE);

        // Top accent bar matching Duewell Navy identity
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(Ui.NAVY);
        canvas.drawRect(0, 0, width, 16, bar);

        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(Ui.NAVY);
        titlePaint.setTextSize(38);
        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        canvas.drawText("Duewell repayment QR", width / 2f, 72, titlePaint);

        Paint amountPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        amountPaint.setColor(Ui.NAVY);
        amountPaint.setTextSize(54);
        amountPaint.setTextAlign(Paint.Align.CENTER);
        amountPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        canvas.drawText(amountLabel, width / 2f, 134, amountPaint);

        // Crisp un-antialiased QR modules with 4-module quiet zone
        int qrLeft = (width - qrPx) / 2;
        int qrTop = 162;
        Paint dark = new Paint();
        dark.setColor(Color.BLACK);
        dark.setAntiAlias(false);
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) {
                if (qr.get(x, y)) {
                    int px = qrLeft + (x + quiet) * scale;
                    int py = qrTop + (y + quiet) * scale;
                    canvas.drawRect(px, py, px + scale, py + scale, dark);
                }
            }
        }

        Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        subPaint.setColor(0xff33475b);
        subPaint.setTextSize(26);
        subPaint.setTextAlign(Paint.Align.CENTER);
        float y = qrTop + qrPx + 24;
        canvas.drawText("Pay to: " + payeeName, width / 2f, y, subPaint);
        canvas.drawText("UPI ID: " + vpa, width / 2f, y + 36, subPaint);

        Paint notePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        notePaint.setColor(0xff506273);
        notePaint.setTextSize(21);
        notePaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("Balance when generated (" + dateLabel + ") · " + note, width / 2f, y + 72, notePaint);
        canvas.drawText("Verify payee & amount in your UPI app before paying.", width / 2f, y + 104, notePaint);
        return bmp;
    }

    static Uri writeCachePng(Context ctx, Bitmap bmp) throws IOException {
        File dir = new File(ctx.getCacheDir(), "shared_qr");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot prepare QR cache.");
        pruneCache(ctx);
        String name = "duewell-qr-" + UUID.randomUUID() + ".png";
        File out = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                throw new IOException("Failed to encode QR image.");
            }
            fos.flush();
        }
        return new Uri.Builder().scheme("content").authority(ShareProvider.AUTHORITY).appendPath(name).build();
    }

    static void pruneCache(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "shared_qr");
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
