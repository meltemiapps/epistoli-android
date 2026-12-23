package com.meltemiapps.epistoli.soak

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.util.regex.Pattern

/** Uses the app from outside, by what is on the screen. */
class Driver {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val arguments = InstrumentationRegistry.getArguments()!!
    val app: String = arguments.getString("app") ?: "com.meltemiapps.epistoli.demo"
    val device: UiDevice = UiDevice.getInstance(instrumentation)
    val tablet get() = minOf(device.displayWidth, device.displayHeight) / instrumentation.targetContext.resources.displayMetrics.density >= 600

    fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }
    fun start(vararg flags: String, background: String? = null) {
        shell("am force-stop $app")
        shell("am start -W -n $app/com.meltemiapps.epistoli.MainActivity " + flags.joinToString("") { "--ez $it true " } + background?.let { "--es demo.background $it" }.orEmpty())
        check(device.wait(Until.hasObject(By.pkg(app)), 20_000)) { "$app didn't open" }
    }
    val pid get() = shell("pidof $app").trim()

    fun has(tag: String, wait: Long = 0) = device.wait(Until.hasObject(By.res(tag)), wait) == true
    /** Finds [tag], scrolling down for it (or up, once at the end). */
    fun find(tag: String): UiObject2 {
        device.wait(Until.findObject(By.res(tag)), 1500)?.let { return it }
        for (down in listOf(true, false)) repeat(7) { scroll(down); device.wait(Until.findObject(By.res(tag)), 300)?.let { return it } }
        return device.wait(Until.findObject(By.res(tag)), 5000) ?: throw AssertionError("$tag isn't on the screen: ${device.findObjects(By.res(Pattern.compile(".+"))).map { it.resourceName }}")
    }
    fun scroll(down: Boolean) {
        val x = if (tablet) device.displayWidth * 4 / 5 else device.displayWidth * 9 / 10; val a = device.displayHeight * 2 / 3; val b = device.displayHeight / 3
        if (down) device.swipe(x, a, x, b, 12) else device.swipe(x, b, x, a, 12)
        device.waitForIdle(400)
    }
    fun tap(tag: String) { repeat(3) { try { find(tag).click(); device.waitForIdle(400); return } catch (_: StaleObjectException) { } }; find(tag).click() }
    fun tapText(text: String) = (device.wait(Until.findObject(By.text(text)), 5000) ?: throw AssertionError("“$text” isn't on the screen")).click()
    fun type(tag: String, text: String) { find(tag).text = text; device.waitForIdle(400) }
    fun back() = tap("header.back")
    fun top() = repeat(4) { scroll(false) }
}

const val PASSPHRASE = "harbor velvet candle ripple pebble lantern"
