package app.smallthings.email.legacy.contacts;

import android.content.Context;
import android.graphics.Bitmap;

import com.bumptech.glide.Glide;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.model.UnitModelLoader;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.module.LibraryGlideModule;
import app.smallthings.email.compat.legacy.di.DI;
import org.jetbrains.annotations.NotNull;

@GlideModule
public class ContactPictureGlideModule extends LibraryGlideModule {
    @Override
    public void registerComponents(@NotNull Context context, @NotNull Glide glide, @NotNull Registry registry) {
        registry.append(ContactImage.class, ContactImage.class, UnitModelLoader.Factory.getInstance());

        ContactImageBitmapDecoderFactory factory = DI.get(ContactImageBitmapDecoderFactory.class);
        ContactImageBitmapDecoder contactImageBitmapDecoder = factory.create(glide.getBitmapPool());
        registry.append(ContactImage.class, Bitmap.class, contactImageBitmapDecoder);
        registry.append(ContactImage.class, NativeContactAvatarDrawable.class,
                factory.createNative(context.getResources(), glide.getBitmapPool()));
    }
}
