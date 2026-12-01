# 🔍 Code Quality Guide

This document provides comprehensive guidelines for maintaining high code quality in the Email for Android
project. Following these guidelines ensures that the codebase remains:

- **Maintainable**: Easy to understand, modify, and extend
- **Reliable**: Functions correctly and consistently
- **Efficient**: Uses resources effectively
- **Secure**: Protects user data and privacy
- **Testable**: Is verified through automated tests

## Static analysis

Run checks from the root of the checkout. Android Lint checks the selected app variant, Detekt checks Kotlin code, and Spotless checks source formatting.

```sh
./gradlew :app:lintFossDebug
./gradlew :app:detekt
./gradlew :app:spotlessCheck
```

To apply the configured formatting, run `./gradlew :app:spotlessApply`. The [quality configuration](../../gradle/app-quality.gradle) defines the app's source targets and report formats.

## 📝 Code Style Guidelines

### Kotlin Style Guide

The project follows the [Kotlin style guide](https://kotlinlang.org/docs/coding-conventions.html) with some project-specific adaptations:

1. **Naming Conventions**:
   - Use `camelCase` for variables, functions, and methods
   - Use `PascalCase` for classes, interfaces, enums and type parameters
   - Use `UPPER_SNAKE_CASE` for constants and enum constants
   - Prefix interface implementations with `Default` or a specific name, e.g.:
   - `DefaultEmailRepository` implements `EmailRepository`
   - `InMemoryCache` implements `Cache`
2. **Formatting**:
   - Use 4 spaces for indentation
   - Limit line length to 120 characters
   - Use `./gradlew spotlessApply` to enforce formatting automatically
3. **Comments**:
   - Use KDoc comments for public APIs
   - Include a summary, parameter descriptions, and return value description
   - Document exceptions that might be thrown
4. **File Organization**:
   - One class per file (with exceptions for related small classes)
   - Package structure should reflect the module structure
   - Imports should be organized alphabetically

### Kotlin Best Practices

- Prefer `val` (immutable) over `var` when possible
- Use null-safety (`?.`, `?:`, `requireNotNull`, `checkNotNull`)
- Use extension functions to enhance existing classes
- Leverage Kotlin's functional programming features (`map`, `filter`, etc.) for cleaner code
- Use `data classes` for model objects
- Implement 'sealed classes' for representing finite sets of options
- Use `coroutines` for asynchronous operations
- Use `flow` for reactive programming

### Android Best Practices

- Follow the [Android app architecture guidelines](https://developer.android.com/topic/architecture)
- Use Jetpack libraries when appropriate
- Manage lifecycle properly (`ViewModel`, `LifecycleOwner`)
- Handle configuration changes (rotation, locale, dark mode)
- Optimize for different screen sizes and orientations
- Follow Material 3 design guidelines

## 🔒 Security Practices

Security is critical. Always:

- Validate all input
- Avoid logging sensitive data
- Use HTTPS/TLS for all network traffic
- Store secrets securely (e.g., Android Keystore, EncryptedSharedPreferences)
- Apply least privilege to permissions
- Follow Android’s [security best practices](https://developer.android.com/topic/security/best-practices)

## 🧪 Testing

Comprehensive testing is a critical aspect of code quality.

Key expectations:
- Write tests for new/changed code
- Use meaningful, deterministic tests
- Follow Arrange–Act–Assert pattern
- Maintain high coverage

👉 See [Testing Guide](testing-guide.md) for frameworks, patterns, and CI coverage rules.

## 🔄 Continuous Integration

The project uses GitHub Actions for continuous integration. Each pull request triggers automated checks for:

- Build success
- Test execution
- Lint issues
- Detekt issues
- Spotless formatting

The CI configuration is defined in the `.github/workflows` directory. The main workflow file is `android.yml`, which
defines the CI pipeline for Android builds.

👉 See [Code Review Guide](code-review-guide.md) for PR expectations and etiquette.
