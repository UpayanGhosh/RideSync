package app.ridesync.navigation

/** Never wake a phone unless the rider opted in and a secure lock is already active. */
internal fun secureFallbackEligible(enabled:Boolean, secure:Boolean, locked:Boolean):Boolean = enabled && secure && locked
