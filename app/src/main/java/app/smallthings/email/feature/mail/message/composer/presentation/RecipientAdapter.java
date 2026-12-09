package app.smallthings.email.legacy.activity.compose;


import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import android.content.Context;
import android.text.Spannable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.ImageView;
import app.smallthings.email.legacy.ui.NativeContactAvatarView;

import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.contacts.ContactPictureLoader;
import app.smallthings.email.android.R;
import app.smallthings.email.legacy.ui.compose.NativeRecipientDropdownRow;
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient;
import app.smallthings.email.legacy.view.RecipientSelectView.RecipientCryptoStatus;
import android.widget.TextView;


public class RecipientAdapter extends BaseAdapter implements Filterable {
    private final Context context;
    private List<Recipient> recipients;
    private String highlight;
    private Pattern highlightPattern;


    public RecipientAdapter(Context context) {
        super();
        this.context = context;
    }

    public void setRecipients(List<Recipient> recipients) {
        this.recipients = recipients;
        notifyDataSetChanged();
    }

    public void setHighlight(String highlight) {
        if (Objects.equals(this.highlight, highlight)) return;
        this.highlight = highlight;
        highlightPattern = highlight == null || highlight.isEmpty() ? null :
                Pattern.compile(highlight, Pattern.LITERAL | Pattern.CASE_INSENSITIVE);
    }

    @Override
    public int getCount() {
        return recipients == null ? 0 : recipients.size();
    }

    @Override
    public Recipient getItem(int position) {
        return recipients == null ? null : recipients.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View view, ViewGroup parent) {
        if (view == null) {
            view = newView(parent);
        }

        Recipient recipient = getItem(position);
        bindView(view, recipient);

        return view;
    }

    private View newView(ViewGroup parent) {
        View view = LayoutInflater.from(context).inflate(R.layout.recipient_dropdown_item, parent, false);

        RecipientTokenHolder holder = new RecipientTokenHolder(view);
        view.setTag(holder);

        return view;
    }

    private void bindView(View view, Recipient recipient) {
        RecipientTokenHolder holder = (RecipientTokenHolder) view.getTag();

        NativeRecipientDropdownRow row = (NativeRecipientDropdownRow) view;
        holder.name.setText(highlightText(row, recipient.getDisplayNameOrUnknown(context)));

        String address = recipient.address.getAddress();
        holder.email.setText(highlightText(row, address));

        setContactPhotoOrPlaceholder(context, holder.photo, recipient);

        bindCryptoStatus(recipient, holder);
    }

    private void bindCryptoStatus(Recipient recipient, RecipientTokenHolder holder) {
        RecipientCryptoStatus cryptoStatus = recipient.getCryptoStatus();
        switch (cryptoStatus) {
            case AVAILABLE_TRUSTED:
            case AVAILABLE_UNTRUSTED: {
                holder.cryptoStatus.setVisibility(View.VISIBLE);
                break;
            }
            case UNAVAILABLE: {
                holder.cryptoStatus.setVisibility(View.GONE);
                break;
            }
        }
    }

    public static void setContactPhotoOrPlaceholder(Context context, NativeContactAvatarView avatar, Recipient recipient) {
        DI.get(ContactPictureLoader.class).setContactPicture(avatar, recipient);
    }

    public static void setContactPhotoOrPlaceholder(Context context, ImageView imageView, Recipient recipient) {
        DI.get(ContactPictureLoader.class).setContactPicture(imageView, recipient);
    }

    @Override
    public Filter getFilter() {
        return new Filter() {
            @Override
            protected FilterResults performFiltering(CharSequence constraint) {
                if (recipients == null) {
                    return null;
                }

                FilterResults result = new FilterResults();
                result.values = recipients;
                result.count = recipients.size();

                return result;
            }

            @Override
            protected void publishResults(CharSequence constraint, FilterResults results) {
                notifyDataSetChanged();
            }
        };
    }


    private static class RecipientTokenHolder {
        public final TextView name;
        public final TextView email;
        final NativeContactAvatarView photo;
        final ImageView cryptoStatus;


        RecipientTokenHolder(View view) {
            name = view.findViewById(R.id.text1);
            email = view.findViewById(R.id.text2);
            photo = view.findViewById(R.id.contact_photo);
            cryptoStatus = view.findViewById(R.id.contact_crypto_status_icon);
        }
    }

    private CharSequence highlightText(NativeRecipientDropdownRow row, String text) {
        if (highlightPattern == null) return text;
        Matcher matcher = highlightPattern.matcher(text);
        if (!matcher.find()) return text;

        Spannable highlightedSpannable = Spannable.Factory.getInstance().newSpannable(text);
        do {
            highlightedSpannable.setSpan(
                    row.createHighlightSpan(),
                    matcher.start(), matcher.end(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        } while (matcher.find());
        return highlightedSpannable;
    }

}
