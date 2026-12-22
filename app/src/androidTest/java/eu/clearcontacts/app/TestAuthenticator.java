package eu.clearcontacts.app;

import android.accounts.AbstractAccountAuthenticator;
import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/**
 * Makes accounts of the tests' own types possible; see TestAccounts. Nobody can sign in with it. In Java, because it runs
 * in the process of the test package, which does not have the Kotlin library of the app.
 */
public class TestAuthenticator extends Service {
    /** For the type without a sync adapter: each type needs a service of its own. */
    public static class Silent extends TestAuthenticator {}

    @Override
    public IBinder onBind(Intent intent) {
        return new Authenticator(this).getIBinder();
    }

    private static class Authenticator extends AbstractAccountAuthenticator {
        Authenticator(Context context) {
            super(context);
        }

        @Override
        public Bundle editProperties(AccountAuthenticatorResponse response, String accountType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle addAccount(AccountAuthenticatorResponse response, String accountType, String tokenType, String[] features, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle confirmCredentials(AccountAuthenticatorResponse response, Account account, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle getAuthToken(AccountAuthenticatorResponse response, Account account, String tokenType, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getAuthTokenLabel(String tokenType) {
            return tokenType;
        }

        @Override
        public Bundle updateCredentials(AccountAuthenticatorResponse response, Account account, String tokenType, Bundle options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Bundle hasFeatures(AccountAuthenticatorResponse response, Account account, String[] features) {
            Bundle result = new Bundle();
            result.putBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT, false);
            return result;
        }
    }
}
