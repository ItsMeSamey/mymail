# Check that DataStore's native loader is unused before excluding its library.
-checkdiscard class androidx.datastore.core.SharedCounter$Factory { *; }
