package app.smallthings.email.legacy.ui.settings.account;


import java.util.ArrayList;
import java.util.List;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.android.R;
import app.smallthings.email.legacy.ui.base.BaseActivity;
import app.smallthings.email.legacy.ui.base.ThemeType;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.feature.account.AccountIdFactory;
import org.openintents.openpgp.util.OpenPgpApi;
import org.openintents.openpgp.util.OpenPgpProviderUtil;
import app.smallthings.email.legacy.logging.Log;


public class OpenPgpAppSelectDialog extends BaseActivity {
    private static final String TAG = "OpenPgpAppSelectDialog";

    private static final String EXTRA_ACCOUNT = "account";

    private static final String OPENKEYCHAIN_PACKAGE = "org.sufficientlysecure.keychain";

    public static final String FRAG_OPENPGP_SELECT = "openpgp_select";
    public static final String FRAG_OPENKEYCHAIN_INFO = "openkeychain_info";

    private static final Intent MARKET_INTENT = new Intent(Intent.ACTION_VIEW, Uri.parse(
            String.format("market://details?id=%s", OPENKEYCHAIN_PACKAGE)));
    private static final Intent MARKET_INTENT_FALLBACK = new Intent(Intent.ACTION_VIEW, Uri.parse(
            String.format("https://play.google.com/store/apps/details?id=%s", OPENKEYCHAIN_PACKAGE)));

    private LegacyAccountManager accountManager = DI.get(LegacyAccountManager.class);

    private LegacyAccount account;

    static List<String> eligibleProviderPackages(Context context) {
        List<String> packages = OpenPgpProviderUtil.getOpenPgpProviderPackages(context);
        packages.removeIf(packageName -> !OpenPgpProviderUtil.isProviderAllowed(packageName));
        return packages;
    }

    public static void startOpenPgpChooserActivity(Context context, LegacyAccount account) {
        Intent i = new Intent(context, OpenPgpAppSelectDialog.class);
        i.putExtra(EXTRA_ACCOUNT, account.getId().toString());
        context.startActivity(i);
    }

    public OpenPgpAppSelectDialog() {
        super(ThemeType.DIALOG);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String accountUuid = getIntent().getStringExtra(EXTRA_ACCOUNT);
        if (accountUuid == null) {
            Log.e(TAG, "Account UUID is null");
            finish();
            return;
        }
        account = accountManager.findById(AccountIdFactory.INSTANCE.of(accountUuid));
        if (account == null) finish();
    }

    @Override
    protected void onStart() {
        super.onStart();

        if (isFinishing() || account == null) return;

        if (getSupportFragmentManager().findFragmentByTag(FRAG_OPENPGP_SELECT) != null ||
                getSupportFragmentManager().findFragmentByTag(FRAG_OPENKEYCHAIN_INFO) != null) return;

        List<String> openPgpProviderPackages = eligibleProviderPackages(this);
        if (openPgpProviderPackages.isEmpty()) {
            showOpenKeychainInfoFragment();
        } else if (openPgpProviderPackages.size() == 1) {
            Log.d(TAG, "Only one OpenPGP provider - just choosing that one!");
            persistOpenPgpProviderSetting(openPgpProviderPackages.get(0));
            finish();
        } else {
            showOpenPgpSelectDialogFragment();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
    }

    private void showOpenPgpSelectDialogFragment() {
        OpenPgpAppSelectFragment fragment = new OpenPgpAppSelectFragment();
        fragment.show(getSupportFragmentManager(), FRAG_OPENPGP_SELECT);
    }

    private void showOpenKeychainInfoFragment() {
        OpenKeychainInfoFragment fragment = new OpenKeychainInfoFragment();
        fragment.show(getSupportFragmentManager(), FRAG_OPENKEYCHAIN_INFO);
    }

    public static class OpenPgpAppSelectFragment extends DialogFragment {
        private ArrayList<OpenPgpProviderEntry> openPgpProviderList = new ArrayList<>();
        private AccountCryptoPrompt prompt;

        private void populateAppList() {
            openPgpProviderList.clear();

            Context context = getActivity();

            OpenPgpProviderEntry noneEntry = new OpenPgpProviderEntry(null,
                    context.getString(app.smallthings.email.android.R.string.openpgp_list_preference_none),
                    getResources().getDrawable(app.smallthings.email.android.R.drawable.ic_action_cancel_launchersize_light));
            openPgpProviderList.add(noneEntry);

            // search for OpenPGP providers...
            Intent intent = new Intent(OpenPgpApi.SERVICE_INTENT_2);
            List<ResolveInfo> resInfo = getActivity().getPackageManager().queryIntentServices(intent, 0);
            boolean hasAllowedChoices = false;
            if (resInfo != null) {
                for (ResolveInfo resolveInfo : resInfo) {
                    if (resolveInfo.serviceInfo == null) {
                        continue;
                    }

                    String packageName = resolveInfo.serviceInfo.packageName;
                    String simpleName = String.valueOf(resolveInfo.serviceInfo.loadLabel(context.getPackageManager()));
                    Drawable icon = resolveInfo.serviceInfo.loadIcon(context.getPackageManager());

                    if (OpenPgpProviderUtil.isProviderAllowed(packageName)) {
                        openPgpProviderList.add(new OpenPgpProviderEntry(packageName, simpleName, icon));
                        hasAllowedChoices = true;
                    }
                }
            }

            if (!hasAllowedChoices) {
                // add install links if provider list is empty
                resInfo = context.getPackageManager().queryIntentActivities(MARKET_INTENT, 0);
                for (ResolveInfo resolveInfo : resInfo) {
                    Intent marketIntent = new Intent(MARKET_INTENT);
                    marketIntent.setPackage(resolveInfo.activityInfo.packageName);
                    Drawable icon = resolveInfo.activityInfo.loadIcon(context.getPackageManager());
                    String marketName = String.valueOf(resolveInfo.activityInfo.applicationInfo
                            .loadLabel(context.getPackageManager()));
                    String simpleName = String.format(
                            context.getString(app.smallthings.email.android.R.string.openpgp_install_openkeychain_via),
                            marketName);
                    openPgpProviderList.add(new OpenPgpProviderEntry(OPENKEYCHAIN_PACKAGE, simpleName,
                            icon, marketIntent));
                }
            }
        }

        @Override
        public void onStop() {
            super.onStop();

            dismissAllowingStateLoss();
        }

        @NonNull
        @Override
        public Dialog onCreateDialog(Bundle savedInstanceState) {
            // Refresh the provider list in case an app has now been installed.
            populateAppList();
            prompt = new AccountCryptoPrompt(requireActivity().getWindow().getDecorView(),
                    getString(R.string.account_settings_crypto_app_select_title), this::dismiss);
            for (int index = 0; index < openPgpProviderList.size(); index++) {
                OpenPgpProviderEntry entry = openPgpProviderList.get(index);
                prompt.addChoice(entry.simpleName, entry.icon, index == 0, () -> {
                    if (entry.intent != null) {
                        // Installation may be cancelled or the selected app may later be removed.
                        getActivity().startActivity(entry.intent);
                        return;
                    }
                    ((OpenPgpAppSelectDialog) requireActivity()).onSelectProvider(entry.packageName);
                    dismiss();
                });
            }
            return prompt.build();
        }

        @Override
        public void onDismiss(DialogInterface dialog) {
            super.onDismiss(dialog);

            if (getActivity() != null && !getActivity().isChangingConfigurations()) getActivity().finish();
        }

        @Override
        public void onDestroyView() {
            if (prompt != null) {
                prompt.close();
                prompt = null;
            }
            super.onDestroyView();
        }
    }

    public static class OpenKeychainInfoFragment extends DialogFragment {
        private AccountCryptoPrompt prompt;
        @NonNull
        @Override
        public Dialog onCreateDialog(Bundle savedInstanceState) {
            prompt = new AccountCryptoPrompt(requireActivity().getWindow().getDecorView(),
                    getString(R.string.dialog_openkeychain_info_title), this::dismiss);
            prompt.addMessage(getText(R.string.dialog_openkeychain_info_text), false);
            prompt.addAction(getString(app.smallthings.email.android.R.string.cancel_action),
                    false, this::dismiss);
            prompt.addAction(getString(R.string.dialog_openkeychain_info_install), true, () -> {
                dismiss();
                startOpenKeychainInstallActivity();
            });
            return prompt.build();
        }

        private void startOpenKeychainInstallActivity() {
            try {
                startActivity(MARKET_INTENT);
            } catch (ActivityNotFoundException anfe) {
                startActivity(MARKET_INTENT_FALLBACK);
            }
        }

        @Override
        public void onStop() {
            super.onStop();

            dismissAllowingStateLoss();
        }

        @Override
        public void onDismiss(DialogInterface dialog) {
            super.onDismiss(dialog);

            if (getActivity() != null && !getActivity().isChangingConfigurations()) getActivity().finish();
        }

        @Override
        public void onDestroyView() {
            if (prompt != null) {
                prompt.close();
                prompt = null;
            }
            super.onDestroyView();
        }
    }

    public void onSelectProvider(String selectedPackage) {
        persistOpenPgpProviderSetting(selectedPackage);
        finish();
    }

    private void persistOpenPgpProviderSetting(String selectedPackage) {
        LegacyAccount updatedAccount = accountManager.updateSync(
            account.getId(),
            latestAccount -> latestAccount.updateOpenPgpProvider(selectedPackage)
        );
        if (updatedAccount != null) {
            account = updatedAccount;
        }
    }

    private static class OpenPgpProviderEntry {
        private String packageName;
        private String simpleName;
        private Drawable icon;
        private Intent intent;

        OpenPgpProviderEntry(String packageName, String simpleName, Drawable icon) {
            this.packageName = packageName;
            this.simpleName = simpleName;
            this.icon = icon;
        }

        OpenPgpProviderEntry(String packageName, String simpleName, Drawable icon, Intent intent) {
            this(packageName, simpleName, icon);
            this.intent = intent;
        }

        @Override
        public String toString() {
            return simpleName;
        }
    }
}
