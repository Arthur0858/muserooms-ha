package io.github.muserooms.ha

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Renders deterministic 1600x720 landscape screenshots of the real [HaOverlay] dashboard
 * using Robolectric NATIVE graphics mode and synthetic demo data (no network, no real tokens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h360dp-land-xhdpi")
class HaReadmeScreenshotTest {

    @Test
    fun renderEnglishDarkDashboard() {
        val dashboardJson = """
            {
              "theme": "dark",
              "language": "en",
              "text_scale": "normal",
              "trends": true,
              "realtime": "off",
              "offline_cache": false,
              "burn_in_shift": false,
              "buttons": [
                { "label": "Living room light", "entity_id": "light.living_room" },
                { "label": "Bedroom light", "entity_id": "light.bedroom" },
                { "label": "Living room AC", "entity_id": "climate.living_room_ac" },
                { "label": "Kitchen fan", "entity_id": "fan.kitchen" },
                { "label": "Robot vacuum", "entity_id": "vacuum.floor_bot" },
                { "label": "Front door lock", "entity_id": "lock.front_door", "confirm": true }
              ],
              "appliances": [
                { "entity_id": "sensor.washer_status", "label": "Washer", "hide_when_idle": false },
                { "entity_id": "sensor.dishwasher_status", "label": "Dishwasher", "hide_when_idle": false }
              ],
              "state_labels": {
                "running": "Running",
                "finished": "Finished"
              },
              "room_order": ["Living room", "Bedroom"]
            }
        """.trimIndent()

        val nowMs = System.currentTimeMillis()
        val states = listOf(
            HaEntity("light.living_room", "on", "Living room light", "", ""),
            HaEntity("light.bedroom", "off", "Bedroom light", "", ""),
            HaEntity("climate.living_room_ac", "cool", "Living room AC", "°C", "", targetTemp = 24.0, targetStep = 0.5),
            HaEntity("fan.kitchen", "on", "Kitchen fan", "", ""),
            HaEntity("vacuum.floor_bot", "docked", "Robot vacuum", "", ""),
            HaEntity("lock.front_door", "locked", "Front door lock", "", ""),
            HaEntity("sensor.washer_status", "running", "Washer", "", ""),
            HaEntity("sensor.dishwasher_status", "finished", "Dishwasher", "", ""),
            HaEntity("sensor.living_room_temperature", "24.5", "Living room temperature", "°C", "temperature", nowMs),
            HaEntity("sensor.living_room_humidity", "56", "Living room humidity", "%", "humidity", nowMs),
            HaEntity("sensor.bedroom_temperature", "23.2", "Bedroom temperature", "°C", "temperature", nowMs),
            HaEntity("sensor.bedroom_humidity", "52", "Bedroom humidity", "%", "humidity", nowMs),
        )

        val history = buildDemoHistory(nowMs)
        renderAndAssert(
            fileName = "dashboard-en-dark.png",
            dashboardJson = dashboardJson,
            states = states,
            history = history,
            expectedTexts = listOf(
                "Living room light",
                "Living room AC",
                "Washer",
                "Dishwasher",
                "Living room",
            ),
        )
    }

    @Test
    fun renderZhTwHighContrastLargeDashboard() {
        val dashboardJson = """
            {
              "theme": "high_contrast",
              "language": "zh-TW",
              "text_scale": "large",
              "trends": true,
              "realtime": "off",
              "offline_cache": false,
              "burn_in_shift": false,
              "buttons": [
                { "label": "客廳主燈", "entity_id": "light.living_room" },
                { "label": "臥室燈", "entity_id": "light.bedroom" },
                { "label": "客廳冷氣", "entity_id": "climate.living_room_ac" },
                { "label": "掃地機器人", "entity_id": "vacuum.floor_bot" }
              ],
              "appliances": [
                { "entity_id": "sensor.washer_status", "label": "洗衣機", "hide_when_idle": false },
                { "entity_id": "sensor.dishwasher_status", "label": "洗碗機", "hide_when_idle": false }
              ],
              "state_labels": {
                "running": "運轉中",
                "finished": "已完成"
              },
              "room_order": ["客廳", "臥室"]
            }
        """.trimIndent()

        val nowMs = System.currentTimeMillis()
        val states = listOf(
            HaEntity("light.living_room", "on", "客廳主燈", "", ""),
            HaEntity("light.bedroom", "off", "臥室燈", "", ""),
            HaEntity("climate.living_room_ac", "cool", "客廳冷氣", "°C", "", targetTemp = 25.0, targetStep = 1.0),
            HaEntity("vacuum.floor_bot", "cleaning", "掃地機器人", "", ""),
            HaEntity("sensor.washer_status", "running", "洗衣機", "", ""),
            HaEntity("sensor.dishwasher_status", "finished", "洗碗機", "", ""),
            HaEntity("sensor.living_room_temperature", "24.5", "客廳溫度", "°C", "temperature", nowMs),
            HaEntity("sensor.living_room_humidity", "56", "客廳濕度", "%", "humidity", nowMs),
            HaEntity("sensor.bedroom_temperature", "23.2", "臥室溫度", "°C", "temperature", nowMs),
            HaEntity("sensor.bedroom_humidity", "52", "臥室濕度", "%", "humidity", nowMs),
        )

        val history = buildDemoHistory(nowMs)
        renderAndAssert(
            fileName = "dashboard-zh-high-contrast.png",
            dashboardJson = dashboardJson,
            states = states,
            history = history,
            expectedTexts = listOf(
                "客廳主燈",
                "客廳冷氣",
                "洗衣機",
                "洗碗機",
                "客廳",
            ),
        )
    }

    private fun renderAndAssert(
        fileName: String,
        dashboardJson: String,
        states: List<HaEntity>,
        history: Map<String, List<HaSample>>,
        expectedTexts: List<String>,
    ) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        controller.create().start().resume().visible()

        val cfgFile = HaDashboardConfig.file(activity)
        cfgFile.parentFile?.mkdirs()
        cfgFile.writeText(dashboardJson, Charsets.UTF_8)

        val overlay = HaOverlay(activity)
        try {
            overlay.applyDemoStateForTest(
                states = states,
                historySamples = history,
                live = true,
            )

            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            content.measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH_PX, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT_PX, View.MeasureSpec.EXACTLY),
            )
            content.layout(0, 0, WIDTH_PX, HEIGHT_PX)

            val allText = collectVisibleText(content)
            for (expected in expectedTexts) {
                assertTrue(
                    "Expected text '$expected' in rendered view hierarchy, got: $allText",
                    allText.contains(expected),
                )
            }

            val bitmap = Bitmap.createBitmap(WIDTH_PX, HEIGHT_PX, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            content.draw(canvas)

            val outFile = File(outputDir(), fileName)
            FileOutputStream(outFile).use { fos ->
                assertTrue("Failed to compress PNG", bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos))
            }
            bitmap.recycle()

            assertTrue("PNG file must exist and be non-empty", outFile.isFile && outFile.length() > 1024L)
            val decoded = BitmapFactory.decodeFile(outFile.absolutePath)
            assertNotNull("Decoded PNG must not be null", decoded)
            try {
                assertEquals(WIDTH_PX, decoded.width)
                assertEquals(HEIGHT_PX, decoded.height)
                val distinctColors = HashSet<Int>()
                var y = 0
                while (y < decoded.height) {
                    var x = 0
                    while (x < decoded.width) {
                        distinctColors.add(decoded.getPixel(x, y))
                        x += 16
                    }
                    y += 16
                }
                assertTrue(
                    "Rendered screenshot appears blank (only ${distinctColors.size} distinct colors)",
                    distinctColors.size >= 4,
                )
            } finally {
                decoded.recycle()
            }
        } finally {
            overlay.onDestroy()
            controller.pause().stop().destroy()
        }
    }

    private fun buildDemoHistory(nowMs: Long): Map<String, List<HaSample>> {
        val stepMs = 30L * 60L * 1000L
        val livingTemps = listOf(23.6, 23.8, 24.0, 24.1, 24.3, 24.4, 24.5, 24.5)
        val livingHums = listOf(58.0, 57.5, 57.0, 56.8, 56.5, 56.2, 56.0, 56.0)
        val bedroomTemps = listOf(23.8, 23.7, 23.6, 23.5, 23.4, 23.3, 23.2, 23.2)
        val bedroomHums = listOf(54.0, 53.8, 53.5, 53.0, 52.8, 52.5, 52.2, 52.0)

        fun samples(values: List<Double>): List<HaSample> {
            val count = values.size
            return values.mapIndexed { idx, v ->
                HaSample(nowMs - (count - 1 - idx) * stepMs, v)
            }
        }

        return linkedMapOf(
            "sensor.living_room_temperature" to samples(livingTemps),
            "sensor.living_room_humidity" to samples(livingHums),
            "sensor.bedroom_temperature" to samples(bedroomTemps),
            "sensor.bedroom_humidity" to samples(bedroomHums),
        )
    }

    private fun collectVisibleText(view: View): String {
        val sb = StringBuilder()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) {
                val t = v.text?.toString().orEmpty()
                if (t.isNotEmpty()) {
                    sb.append(t).append('\n')
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i))
                }
            }
        }
        walk(view)
        return sb.toString()
    }

    private fun outputDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val buildDir = when {
            File(cwd, "build.gradle.kts").isFile && cwd.name == "app" -> File(cwd, "build")
            File(cwd, "app/build.gradle.kts").isFile -> File(cwd, "app/build")
            else -> File(cwd, "build")
        }
        return File(buildDir, "readme-screenshots").apply { mkdirs() }
    }

    companion object {
        private const val WIDTH_PX = 1600
        private const val HEIGHT_PX = 720
    }
}
