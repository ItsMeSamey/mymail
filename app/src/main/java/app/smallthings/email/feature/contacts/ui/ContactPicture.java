package app.smallthings.email.legacy.activity.misc;


import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.contacts.ContactPictureLoader;


public class ContactPicture {

    public static ContactPictureLoader getContactPictureLoader() {
        return DI.get(ContactPictureLoader.class);
    }
}
