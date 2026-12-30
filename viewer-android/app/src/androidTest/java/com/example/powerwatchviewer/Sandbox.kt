package com.example.powerwatchviewer

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

internal fun requireSandbox(context: Context) {
    check(context.packageName == "com.example.powerwatchviewer.studiotest") {
        "Fixtures may only change the isolated Studio test package"
    }
}

internal fun proofContext(argument: String, stage: String = "true"): Context {
    assumeTrue(InstrumentationRegistry.getArguments().getString(argument) == stage)
    return InstrumentationRegistry.getInstrumentation().targetContext.also(::requireSandbox)
}
