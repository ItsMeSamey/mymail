# App Common

`app-common` assembles the Android application: dependency-injection bindings,
platform setup, and integration with `legacy:*`, `mail:*`, and `backend:*`.
`app-email` is its application consumer.

The `app.smallthings.email.app.composition` package holds the shared core and
feature bindings. It lives in this module alongside the Android bindings so
the single application has one assembly module.
