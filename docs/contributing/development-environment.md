# 🚀 Development Environment

This guide will help you set up your development environment and get started with contributing to the Email for
Android project.

## 📋 Prerequisites

Before you begin, ensure you have the following installed:

- **[Java Development Kit (JDK)](https://adoptium.net/temurin/releases/?version=21)** - Version 21 or higher (Temurin OpenJDK recommended)
- **[Android Studio](https://developer.android.com/studio)** - Latest stable version recommended
- **[Git](https://git-scm.com/downloads)** - For version control
- **Gradle** - Use the Gradle wrapper included in this repo (`./gradlew`); no separate install required
- **Android SDK & command-line tools** – Installed and managed via Android Studio SDK Manager
- **[ANDROID_HOME](https://developer.android.com/tools/variables#envar)** - Environment variable pointing to your SDK location; restart Android Studio after setting it

## 🔧 Setting Up the Development Environment

### 1. Get the Source Code

All contributions happen through a personal fork of the repository.

- If you haven’t forked the project yet, see the [Contribution Workflow](contribution-workflow.md) for step-by-step instructions.
- Once you have a fork, clone it to your machine and open it in Android Studio.

1. Go to the [Email for Android repository](https://github.com/ItsMeSamey/email)
2. Click the **Fork** button in the top-right corner
3. Create a fork under your GitHub account

### 2. Import the Project into Android Studio

1. Open Android Studio
2. Select **Open an Existing Project**
3. Navigate to the cloned repository and open it
4. Wait for project sync and indexing

## Building Mail

Select the `app` run configuration and the `fossDebug` variant in Android Studio. From the repository root, build an unsigned debug APK with the wrapper.

```sh
./gradlew -PunsignedDebug=true :app:assembleFossDebug
```

The APK is written under `app/build/outputs/apk/foss/debug/`. See the [project instructions](../../AGENTS.md) for the installed package, signing, and physical-device procedures.

## Running tests

```sh
./gradlew :app:testFossDebugUnitTest
./gradlew :app:testFossDebugUnitTest --tests '*ImapServerSettingsValidatorTest'
./gradlew :app:assembleFossDebugAndroidTest
```

The instrumentation suite targets the Mail debug app. See the [Testing Guide](testing-guide.md).

## 🔍 Checking Code Quality

Maintaining high code quality is essential for the long-term sustainability of the Email for Android project. The project uses several tools and practices to ensure code quality:

- **Static Analysis Tools**: Android Lint, Detekt, and Spotless
- **Code Style Guidelines**: Kotlin style guide and project-specific conventions
- **Testing**: Unit tests, integration tests, and UI tests
- **Code Reviews**: Peer review process for all code changes
- **Continuous Integration**: Automated checks for build success, tests, and code quality

To run the basic code quality checks:

```bash
# Run lint checks
./gradlew lint

# Run detekt
./gradlew detekt

# Check code formatting
./gradlew spotlessCheck

# Apply code formatting fixes
./gradlew spotlessApply
```

See the [Code Quality Guide](code-quality-guide.md) for more details.

## 🐛 Debugging

### Using the Debugger

1. Set breakpoints in your code by clicking in the gutter next to the line numbers
2. Start debugging by clicking the **Debug** button or pressing `Shift+F9` (Windows/Linux) or `Ctrl+D` (macOS)
3. Use the debugger controls to step through code, inspect variables, and evaluate expressions
4. 

See the [Android Studio Debugger Guide](https://developer.android.com/studio/debug) for a detailed description.

### Logging

Use the [Email Mobile Components](../developer/email-mobile-components.md) logging API
`net.thunderbird.components.core.logging.Logger`, which is provided via dependency injection
(Koin). Avoid logging **personally identifiable information (PII)**.

Example with DI (Koin):

```kotlin
private const val TAG = "ExampleActivity"

class ExampleActivity : ComponentActivity() {
    private val logger: Logger by inject()

    fun doSomething() {
        logger.debug(tag = TAG) { "Debug message" }
        
        try {
            // Some code that might throw an exception
        } catch (exception: Exception) {
            logger.error(tag = TAG, throwable = exception) { "An error occurred" }
        }
    }
}
```

### Profiling

Use Android Studio's built-in [Android Profiler](https://developer.android.com/studio/profile/android-profiler) to monitor:
- CPU usage
- Memory allocation
- Network activity

For performance-sensitive code, also consider Baseline Profiles or Macrobenchmark tests.
