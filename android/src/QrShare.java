package app.duewell.ledger;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.util.UUID;

/**
 * Spatial dark-studio UPI Repayment QR card renderer inspired by modern fintech payment passes:
 * rounded squircle frame, ambient mint sheen, crisp finder corner guides, bold amount pill,
 * verified payee badge, and safe pruned cache storage.
 */
final class QrShare {
    private QrShare() {}

    static Bitmap renderCard(String upiUri, String payeeName, String vpa, String amountLabel, String note, String dateLabel) {
        QrCode qr = QrCode.encodeText(upiUri);
        int quiet = 4;
        int totalModules = qr.size + quiet * 2;
        int targetQrPx = 520;
        int scale = Math.max(8, targetQrPx / totalModules);
        int qrPx = totalModules * scale;

        int width = Math.max(820, qrPx + 180);
        int height = qrPx + 420;
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);

        // Deep obsidian-navy squircle pass background
        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setShader(new LinearGradient(0, 0, width, height,
            new int[]{0xff132231, 0xff0b1219, 0xff0d181e}, null, Shader.TileMode.CLAMP));
        RectF outer = new RectF(0, 0, width, height);
        canvas.drawRoundRect(outer, 56, 56, bgPaint);

        // Volumetric mint aura behind QR well
        Paint aura = new Paint(Paint.ANTI_ALIAS_FLAG);
        aura.setShader(new RadialGradient(width / 2f, 220 + qrPx / 2f, width * 0.60f,
            new int[]{0x3878ecc4, 0x0078ecc4}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(outer, aura);

        // Crisp 1px rim border
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(3f);
        rim.setShader(new LinearGradient(0, 0, 0, height,
            new int[]{0x66b8efdb, 0x22ffffff, 0x18b8efdb}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(new RectF(2, 2, width - 2, height - 2), 54, 54, rim);

        // Header eyebrow & wordmark
        Paint eyebrow = new Paint(Paint.ANTI_ALIAS_FLAG);
        eyebrow.setColor(Ui.MINT);
        eyebrow.setTextSize(23);
        eyebrow.setLetterSpacing(0.14f);
        eyebrow.setTextAlign(Paint.Align.CENTER);
        eyebrow.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        canvas.drawText("DUEWELL  ·  SCAN & PAY", width / 2f, 66, eyebrow);

        // Bold amount inside frosted pill
        Paint amtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        amtPaint.setColor(0xfff5f9f7);
        amtPaint.setTextSize(62);
        amtPaint.setTextAlign(Paint.Align.CENTER);
        amtPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        amtPaint.setFontFeatureSettings("tnum");
        canvas.drawText(amountLabel, width / 2f, 136, amtPaint);

        // Crisp white rounded QR well with ambient shadow
        int wellPad = 24;
        int qrLeft = (width - qrPx) / 2;
        int qrTop = 182;
        RectF well = new RectF(qrLeft - wellPad, qrTop - wellPad, qrLeft + qrPx + wellPad, qrTop + qrPx + wellPad);

        Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadow.setColor(0x55000000);
        canvas.drawRoundRect(new RectF(well.left, well.top + 10, well.right, well.bottom + 14), 38, 38, shadow);

        Paint wellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        wellPaint.setColor(Color.WHITE);
        canvas.drawRoundRect(well, 36, 36, wellPaint);

        // Subtle mint corner viewfinder guides framing the QR well
        Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
        guide.setStyle(Paint.Style.STROKE);
        guide.setStrokeWidth(7f);
        guide.setStrokeCap(Paint.Cap.ROUND);
        guide.setColor(Ui.MINT);
        float gLen = 46f;
        float gOff = 14f;
        float gl = well.left - gOff, gr = well.right + gOff, gt = well.top - gOff, gb = well.bottom + gOff;
        canvas.drawLine(gl, gt, gl + gLen, gt, guide); canvas.drawLine(gl, gt, gl, gt + gLen, guide);
        canvas.drawLine(gr, gt, gr - gLen, gt, guide); canvas.drawLine(gr, gt, gr, gt + gLen, guide);
        canvas.drawLine(gl, gb, gl + gLen, gb, guide); canvas.drawLine(gl, gb, gl, gb - gLen, guide);
        canvas.drawLine(gr, gb, gr - gLen, gb, guide); canvas.drawLine(gr, gb, gr, gb - gLen, guide);

        // Un-antialiased razor-sharp QR modules (deep navy ink for refined brand feel, high contrast >13:1 on white)
        Paint mod = new Paint();
        mod.setColor(0xff0d1e2e);
        mod.setAntiAlias(false);
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) {
                if (qr.get(x, y)) {
                    int px = qrLeft + (x + quiet) * scale;
                    int py = qrTop + (y + quiet) * scale;
                    canvas.drawRect(px, py, px + scale, py + scale, mod);
                }
            }
        }

        // Payee info pill chip
        float infoY = well.bottom + 54;
        RectF chip = new RectF(80, infoY - 34, width - 80, infoY + 46);
        Paint chipBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        chipBg.setColor(0x20ffffff);
        canvas.drawRoundRect(chip, 24, 24, chipBg);
        Paint chipRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        chipRim.setStyle(Paint.Style.STROKE);
        chipRim.setStrokeWidth(2f);
        chipRim.setColor(0x38b8efdb);
        canvas.drawRoundRect(chip, 24, 24, chipRim);

        Paint payeePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        payeePaint.setColor(0xfff2f7f5);
        payeePaint.setTextSize(28);
        payeePaint.setTextAlign(Paint.Align.CENTER);
        payeePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        String payeeLine = fitText(payeeName + "  ·  " + vpa, payeePaint, chip.width() - 40f);
        canvas.drawText(payeeLine, width / 2f, infoY + 14, payeePaint);

        // Footer metadata
        Paint foot = new Paint(Paint.ANTI_ALIAS_FLAG);
        foot.setColor(0xff9bb0c2);
        foot.setTextSize(22);
        foot.setTextAlign(Paint.Align.CENTER);
        String metaLine = fitText("As of " + dateLabel + "  ·  " + note, foot, width - 96f);
        canvas.drawText(metaLine, width / 2f, infoY + 86, foot);
        canvas.drawText("UPI app lo payee & amount verify chesi pay cheyandi", width / 2f, infoY + 120, foot);
        return bmp;
    }

    private static String fitText(String text, Paint paint, float maxWidth) {
        if (paint.measureText(text) <= maxWidth) return text;
        float size = paint.getTextSize();
        while (size > 17f && paint.measureText(text) > maxWidth) {
            size -= 1.5f;
            paint.setTextSize(size);
        }
        if (paint.measureText(text) <= maxWidth) return text;
        int end = text.length();
        while (end > 4 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--;
        return text.substring(0, end) + "…";
    }

    static Uri writeCachePng(Context ctx, Bitmap bmp) throws IOException {
        File dir = new File(ctx.getCacheDir(), "shared_qr");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot prepare QR cache");
        pruneCache(ctx);
        String name = "duewell-qr-" + UUID.randomUUID() + ".png";
        File out = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) throw new IOException("Failed to encode QR image");
            fos.flush();
        }
        return new Uri.Builder().scheme("content").authority(ShareProvider.AUTHORITY).appendPath(name).build();
    }

    static void pruneCache(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "shared_qr");
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }
}
