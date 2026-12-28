package com.markedoe.ondo.ui

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * The view model's computation dispatcher in the Compose tests: the main thread's (Robolectric's main looper), which the
 * test runs whenever it waits for the screen to be idle.
 *
 * With the app's own one (Dispatchers.Default), the view model's screen states (`flowOn(computation).stateIn`) are set
 * from a computation thread, and the composition of a Compose test (the v1 rules, an UnconfinedTestDispatcher) is
 * resumed on that thread rather than dispatched: it then recomposed there, beside the main thread's frame ("Detected
 * multithreaded access to SnapshotStateObserver", TelevisionLibraryTest). The app's composition always dispatches to
 * the main thread, so the app keeps Dispatchers.Default. ScreenStateThreadTest checks this dispatcher, and
 * test_compose_test_computation.py that every Compose test with a view model uses it.
 */
val composeTestComputation: CoroutineDispatcher get() = Dispatchers.Main
