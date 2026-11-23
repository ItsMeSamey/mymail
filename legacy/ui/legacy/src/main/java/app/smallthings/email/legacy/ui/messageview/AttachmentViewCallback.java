package app.smallthings.email.legacy.ui.messageview;


import app.smallthings.email.legacy.mailstore.AttachmentViewInfo;


public interface AttachmentViewCallback {
    void onViewAttachment(AttachmentViewInfo attachment);
    void onSaveAttachment(AttachmentViewInfo attachment);
}
