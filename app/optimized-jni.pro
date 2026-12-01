# Keep packaging and shrinker checks in sync if CameraX or DataStore starts using these loaders.
-checkdiscard class androidx.camera.core.impl.utils.SurfaceUtil { *; }
-checkdiscard class androidx.datastore.core.SharedCounter$Factory { *; }
