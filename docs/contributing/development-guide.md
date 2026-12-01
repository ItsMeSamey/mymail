# 🏗️ Development Guide

This document summarizes project-specific conventions for developers.

For full details, see:
- [Architecture](../architecture/README.md) - modules, layering, offline-first
- [Code Quality Guide](code-quality-guide.md) - style, static analysis, security, performance
- [Testing Guide](testing-guide.md) - test strategy and frameworks
- [Code Review Guide](code-review-guide.md) – review expectations

## Source layout

Mail has one Android application module, `:app`. Keep UI, storage and protocol work in the packages that own those responsibilities. Put host tests in `app/src/test` and isolated device tests in `app/src/androidTest`. [Module ownership](../architecture/module-organization.md)

## 🏛️ Architecture

- Follow [Architecture](../architecture/README.md)
- Dependencies must flow in **one direction only**
- UI uses Android Views and SmallThingz Native UI
- Domain logic implemented in **Use Cases**
- Data handled via the [**Repository pattern**](../architecture/repository-pattern.md)

## ⚙️ Dependency Injection

- Use [Koin](https://insert-koin.io/) with constructor injection
- Avoid static singletons and service locators

## 🧪 Testing

- Follow the [Testing Guide](testing-guide.md) for frameworks and strategy.
- Project conventions:
  - Name the object under test `testSubject`
  - Prefer **fakes** over mocks when possible
  - Use descriptive test names and AAA (Arrange–Act–Assert) pattern

## 🎨 Code Style

- Follow the [Code Quality Guide](code-quality-guide.md) for formatting and tooling.
- Code style quick reminders
  - Prefer immutability (`val` over `var`)
  - Use extension functions for utilities
  - Keep functions small and focused

## Do’s and Don’ts

- ✅ Write modular, testable code with clear boundaries
- ✅ Document non-obvious logic and decisions (link ADRs when appropriate)
- ✅ Add or update tests for new/changed code
- ✅ Run Spotless, Detekt, and Lint checks locally before committing
- ❌ Don’t bypass the architecture and layering (e.g., UI calling data sources directly)
- ❌ Don’t introduce circular dependencies between packages

