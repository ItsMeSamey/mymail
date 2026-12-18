package app.smallthings.email.legacy.activity;


import java.util.List;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;

import androidx.appcompat.widget.TooltipCompat;
import app.smallthings.email.legacy.activity.compose.RecipientAdapter;
import app.smallthings.email.legacy.ui.ContactBadge;
import app.smallthings.email.android.R;
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient;
import android.widget.TextView;


public class AlternateRecipientAdapter extends BaseAdapter {
    private final Context context;
    private final AlternateRecipientListener listener;
    private Recipient owner;
    private Recipient display;
    private List<Recipient> options;
    private int skip = -1;
    private long revision;

    public AlternateRecipientAdapter(Context context, AlternateRecipientListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void clear() {
        revision++;
        owner = display = null;
        options = null;
        skip = -1;
    }

    public void setCurrentRecipient(Recipient token) {
        clear();
        owner = display = token;
    }

    public void setAlternateRecipientInfo(List<Recipient> rows) {
        revision++;
        options = rows;
        skip = rows == null ? -1 : rows.indexOf(owner);
        // The refreshed provider row is display metadata, not authority to replace an equal token.
        display = skip < 0 ? owner : rows.get(skip);
        notifyDataSetChanged();
    }

    @Override public int getCount() {
        return display == null ? 0 : 2 + (options == null ? 0 : options.size()) - (skip < 0 ? 0 : 1);
    }

    @Override public Recipient getItem(int position) {
        if (position < 2) return display;
        int index = position - 2;
        return options.get(skip >= 0 && index >= skip ? index + 1 : index);
    }

    @Override public long getItemId(int position) { return position; }
    @Override public boolean isEnabled(int position) { return position != 0; }

    @Override
    public View getView(int position, View view, ViewGroup parent) {
        if (view == null) {
            view = LayoutInflater.from(context).inflate(R.layout.recipient_alternate_item, parent, false);
            view.setTag(new RecipientTokenHolder(view));
        }
        RecipientTokenHolder holder = (RecipientTokenHolder) view.getTag();
        Recipient row = getItem(position);
        long bound = revision;
        holder.setShowAsHeader(position == 0);
        if (position == 0) {
            holder.headerName.setText(row.getNameOrUnknown(context));
            bindLabel(holder.headerLabel, row.addressLabel);
            RecipientAdapter.setContactPhotoOrPlaceholder(context, holder.headerPhoto, row);
            holder.headerPhoto.assignContactUri(row.getContactLookupUri());
            holder.headerRemove.setOnClickListener(v -> {
                if (revision == bound) listener.onRecipientRemove(owner);
            });
        } else {
            holder.itemAddress.setText(row.address.getAddress());
            bindLabel(holder.itemAddressLabel, row.addressLabel);
            int weight = position == 1 ? Typeface.BOLD : Typeface.NORMAL;
            holder.itemAddress.setTypeface(null, weight);
            holder.itemAddressLabel.setTypeface(null, weight);
            holder.layoutItem.setOnClickListener(v -> {
                if (revision == bound) listener.onRecipientChange(owner, row);
            });
            holder.copyEmailAddress.setOnClickListener(v -> {
                if (revision == bound) listener.onRecipientAddressCopy(row);
            });
            RecipientAdapter.bindAvailability(holder.itemCryptoStatus, row);
        }
        return view;
    }

    private static void bindLabel(TextView label, String value) {
        label.setText(value);
        label.setVisibility(TextUtils.isEmpty(value) ? View.GONE : View.VISIBLE);
    }

    private static class RecipientTokenHolder {
        public final View layoutHeader, layoutItem;
        public final TextView headerName;
        public final TextView headerLabel;
        public final ContactBadge headerPhoto;
        public final View headerRemove;
        public final View copyEmailAddress;
        public final TextView itemAddress;
        public final TextView itemAddressLabel;
        public final ImageView itemCryptoStatus;


        public RecipientTokenHolder(View view) {
            layoutHeader = view.findViewById(R.id.alternate_container_header);
            layoutItem = view.findViewById(R.id.alternate_container_item);

            headerName = view.findViewById(R.id.alternate_header_name);
            headerLabel = view.findViewById(R.id.alternate_header_label);
            headerPhoto = view.findViewById(R.id.alternate_contact_photo);
            headerRemove = view.findViewById(R.id.alternate_remove);

            copyEmailAddress = view.findViewById(R.id.button_copy_email_address);
            TooltipCompat.setTooltipText(copyEmailAddress, copyEmailAddress.getContext().getString(R.string.copy_action));
            itemAddress = view.findViewById(R.id.alternate_address);
            itemAddressLabel = view.findViewById(R.id.alternate_address_label);

            itemCryptoStatus = view.findViewById(R.id.alternate_crypto_status);
        }

        public void setShowAsHeader(boolean isHeader) {
            layoutHeader.setVisibility(isHeader ? View.VISIBLE : View.GONE);
            layoutItem.setVisibility(isHeader ? View.GONE : View.VISIBLE);
        }
    }

    public interface AlternateRecipientListener {
        void onRecipientRemove(Recipient currentRecipient);
        void onRecipientChange(Recipient currentRecipient, Recipient alternateRecipient);
        void onRecipientAddressCopy(Recipient currentRecipient);
    }
}
