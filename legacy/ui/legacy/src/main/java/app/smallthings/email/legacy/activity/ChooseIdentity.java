
package app.smallthings.email.legacy.activity;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.Toast;
import app.smallthings.email.core.android.account.Identity;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.ui.R;
import app.smallthings.email.legacy.ui.identity.IdentityFormatter;
import app.smallthings.email.feature.account.AccountIdFactory;

import java.util.List;

public class ChooseIdentity extends BaseListActivity {
    private final IdentityFormatter identityFormatter = DI.get(IdentityFormatter.class);

    protected final LegacyAccountManager accountManager = DI.get(LegacyAccountManager.class);

    LegacyAccount mAccount;
    ArrayAdapter<String> adapter;

    public static final String EXTRA_ACCOUNT = "app.smallthings.email.legacy.ChooseIdentity_account";
    public static final String EXTRA_IDENTITY = "app.smallthings.email.legacy.ChooseIdentity_identity";

    protected List<Identity> identities = null;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setLayout(R.layout.list_content_simple);
        setTitle(R.string.choose_identity_title);

        getListView().setTextFilterEnabled(true);
        getListView().setItemsCanFocus(false);
        getListView().setChoiceMode(ListView.CHOICE_MODE_NONE);
        Intent intent = getIntent();
        String accountUuid = intent.getStringExtra(EXTRA_ACCOUNT);
        mAccount = accountManager.findById(AccountIdFactory.INSTANCE.of(accountUuid));

        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);

        setListAdapter(adapter);
        setupClickListeners();
    }


    @Override
    public void onResume() {
        super.onResume();
        refreshView();
    }


    protected void refreshView() {
        adapter.setNotifyOnChange(false);
        adapter.clear();

        identities = mAccount.getIdentities();
        for (Identity identity : identities) {
            String identityDisplayName = identityFormatter.getDisplayName(identity);
            adapter.add(identityDisplayName);
        }

        adapter.notifyDataSetChanged();
    }

    protected void setupClickListeners() {
        this.getListView().setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Identity identity = mAccount.getIdentity(position);
                String email = identity.getEmail();
                if (email != null && !email.trim().equals("")) {
                    Intent intent = new Intent();

                    intent.putExtra(EXTRA_IDENTITY, mAccount.getIdentity(position));
                    setResult(RESULT_OK, intent);
                    finish();
                } else {
                    Toast.makeText(ChooseIdentity.this, getString(R.string.identity_has_no_email),
                                   Toast.LENGTH_LONG).show();
                }
            }
        });

    }
}
