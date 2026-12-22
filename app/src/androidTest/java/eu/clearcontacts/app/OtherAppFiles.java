package eu.clearcontacts.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;

/**
 * Files of another app: each holds the "text" of its address, and one without that is missing. In Java, because it runs
 * in the process of the test package, which does not have the Kotlin library of the app.
 */
public class OtherAppFiles extends ContentProvider {
    public static Uri file(String text) {
        Uri.Builder uri = new Uri.Builder().scheme("content").authority("eu.clearcontacts.test.files").path("file.vcf");
        return (text == null ? uri : uri.appendQueryParameter("text", text)).build();
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String text = uri.getQueryParameter("text");
        if (text == null) throw new FileNotFoundException();
        return openPipeHelper(uri, "text/x-vcard", null, text.getBytes(StandardCharsets.UTF_8), (out, of, type, options, bytes) -> {
            try (ParcelFileDescriptor.AutoCloseOutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(out)) {
                stream.write(bytes);
            } catch (java.io.IOException e) {
                // Nobody reads any more.
            }
        });
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return "text/x-vcard";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] arguments, String order) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] arguments) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] arguments) {
        return 0;
    }
}
