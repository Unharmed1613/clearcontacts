package eu.clearcontacts.app;

import android.accounts.Account;
import android.app.Service;
import android.content.AbstractThreadedSyncAdapter;
import android.content.ContentProviderClient;
import android.content.Intent;
import android.content.SyncResult;
import android.os.Bundle;
import android.os.IBinder;

/** Claims to send changes of contacts on, but does nothing at all. In Java for the same reason as TestAuthenticator. */
public class TestSyncAdapter extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return new AbstractThreadedSyncAdapter(this, true) {
            @Override
            public void onPerformSync(Account account, Bundle extras, String authority, ContentProviderClient provider, SyncResult result) {}
        }.getSyncAdapterBinder();
    }
}
