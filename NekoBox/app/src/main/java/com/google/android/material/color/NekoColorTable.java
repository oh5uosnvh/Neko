package com.google.android.material.color;

import android.content.Context;
import android.content.res.loader.ResourcesLoader;
import android.os.Build;
import androidx.annotation.RequiresApi;
import java.util.Map;

/** Package bridge to the color-table writer in the pinned Material dependency. */
@RequiresApi(Build.VERSION_CODES.R)
public final class NekoColorTable {
    private NekoColorTable() {}

    public static ResourcesLoader create(Context context, Map<Integer, Integer> colors) {
        return ColorResourcesLoaderCreator.create(context, colors);
    }
}
