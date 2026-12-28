package app.duewell.ledger;

import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.regex.Pattern;

/**
 * Minimal read-only ContentProvider for sharing temporary repayment QR PNGs and
 * user-recorded voice note clips without AndroidX dependencies.
 * Strictly validates filenames and canonical paths to prevent traversal.
 */
public final class ShareProvider extends ContentProvider {
    static final String AUTHORITY = "app.duewell.ledger.qr";
    private static final Pattern SAFE_QR = Pattern.compile("^duewell-qr-[a-f0-9-]{8,40}\\.png$");
    private static final Pattern SAFE_CLIP = Pattern.compile("^duewell-clip-[1-4]\\.m4a$");

    @Override public boolean onCreate() { return true; }

    private File resolveSafe(Uri uri) throws FileNotFoundException {
        if (uri == null || !AUTHORITY.equals(uri.getAuthority())) throw new FileNotFoundException("Invalid authority");
        String name = uri.getLastPathSegment();
        if (name == null) throw new FileNotFoundException("Missing file name");
        Context ctx = getContext();
        if (ctx == null) throw new FileNotFoundException("No context");

        File dir;
        if (SAFE_QR.matcher(name).matches()) {
            dir = new File(ctx.getCacheDir(), "shared_qr");
        } else if (SAFE_CLIP.matcher(name).matches()) {
            dir = new File(ctx.getFilesDir(), "voice_clips");
        } else {
            throw new FileNotFoundException("Invalid file");
        }
        File file = new File(dir, name);
        try {
            if (!file.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator)) {
                throw new FileNotFoundException("Path traversal blocked");
            }
        } catch (IOException ex) {
            throw new FileNotFoundException("Unreadable directory");
        }
        if (!file.isFile()) throw new FileNotFoundException("File not found");
        return file;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read-only provider");
        return ParcelFileDescriptor.open(resolveSafe(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        try {
            File f = resolveSafe(uri);
            return f.getName().endsWith(".m4a") ? "audio/mp4" : "image/png";
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File file = resolveSafe(uri);
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            cursor.addRow(new Object[]{file.getName(), file.length()});
            return cursor;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
}
