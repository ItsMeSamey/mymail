# LinearLayoutManager

The inbox now uses the app's AndroidX RecyclerView 1.4.0 dependency for layout,
predictive animation, measurement, focus, accessibility, scrolling and saved state.
Mail owns only the prepend decision and the zero-height notification adjustment.

The former fork was based on [AndroidX RecyclerView](https://developer.android.com/jetpack/androidx/releases/recyclerview)
1.2.1. Its anchor behavior came from [#6378](https://github.com/thunderbird/thunderbird-android/pull/6379).
The retired LayoutManager bridge credited the following source:
https://github.com/SchildiChat/SchildiChat-android/blob/a321d6a79a1dc93bcfea442390e49c557285eabe/vector/src/main/java/de/spiritcroc/recyclerview/widget/LayoutManager.java

The compatibility parcel retains the former binary name and three integers:
position, signed decorated start offset, and layout-from-end (always zero for
the forward vertical inbox). New hierarchy snapshots use AndroidX directly.

