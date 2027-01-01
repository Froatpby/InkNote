package com.inknote.app

import android.graphics.BitmapFactory
import com.inknote.app.ui.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class)
class StudioThemeTest {
    @Test fun onlyTheOriginalGardenLayoutUpgradesAutomatically() {
        val original = StudioTheme(banner=34, shelfWidth=72, titleX=6, titleY=47, dateX=7, dateY=86,
            actionX=96, actionY=14)
        val older = original.json(true).apply { remove("layoutRevision") }
        assertEquals(StudioTheme(), StudioTheme.read(older,true))
        assertEquals(original, StudioTheme.read(original.json(true), true))
        older.put("shelfWidth", 80)
        assertEquals(original.copy(shelfWidth=80), StudioTheme.read(older,true))
        older.put("shelfWidth", 72).put("titleX", 50)
        assertEquals(original.copy(titleX=50), StudioTheme.read(older,true))
    }

    @Test fun builtInThemesShowContentAndKeepExplicitCustomCoverChoices() {
        for (design in StudioTheme.presets) {
            assertFalse(design.covers)
            val legacy = design.json(true).put("layoutRevision",2).put("covers",true)
            assertFalse(StudioTheme.read(legacy,true).covers)
            legacy.getJSONObject("assets").put("cover", java.util.UUID.randomUUID().toString())
            assertTrue(StudioTheme.read(legacy,true).covers)
            assertTrue(StudioTheme.read(design.copy(covers=true).json(true),true).covers)
        }
    }

    @Test fun shelfColumnsFollowUsableWidthAndUserPreferences() {
        val garden = StudioTheme()
        assertEquals(1f,garden.shelfFraction(960f))
        assertEquals(6,garden.gridColumns(960f))
        assertEquals(2,garden.gridColumns(336f))
        assertEquals(1,garden.gridColumns(290f))
        assertEquals(5,garden.copy(columns=5).gridColumns(960f))
        assertEquals(2,garden.copy(columns=6).gridColumns(366f))
    }

    @Test fun savedSceneKeepsLayoutAndRestoresRegularToolbar() {
        val original = Palette.current
        val previous = Themes.current
        val dock = Prefs.getInt("toolDock", 0)
        val custom = StudioTheme(name="青苔", title="雨天", dock=4, side=1, banner=40,
            date=false, titleX=70, titleY=45, shelfWidth=80, shelfX=90, editor=false)
        try {
            Themes.save(custom)
            assertEquals(custom, Themes.saved().first())
            Palette.choose(custom.palette(), custom)
            Palette.load()
            assertEquals(custom, Themes.current)
            assertEquals(4, Themes.dock)
            Palette.choose(Palette.GRAY)
            assertNull(Themes.current)
            assertEquals(dock, Themes.dock)
            assertEquals(custom, Themes.saved().first())
        } finally {
            Themes.save(custom, true)
            Palette.choose(original, previous)
        }
    }

    @Test fun themePackageIncludesHighResolutionArtButNoLocalIdentifiers() {
        val scene = StudioTheme(title="雨后", caption="看见一片叶", stampX=84, titleY=21)
        val output = ByteArrayOutputStream()
        ThemeFiles.export(scene,output)
        val bytes = output.toByteArray()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            assertEquals("theme.json",zip.nextEntry.name)
            val json = JSONObject(String(zip.readBytes(), Charsets.UTF_8))
            assertFalse(json.has("assets"))
            assertEquals(scene,StudioTheme.read(json))
            assertEquals("garden.img",zip.nextEntry.name)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeStream(zip,null,options)
            assertEquals(2560,options.outWidth)
            assertEquals(1600,options.outHeight)
            assertNull(zip.nextEntry)
        }
        val loaded = ThemeFiles.importPack(bytes.inputStream())
        assertEquals(scene,loaded.copy(assets=emptyMap()))
        assertEquals(setOf("garden"),loaded.assets.keys)
        val repacked = ByteArrayOutputStream()
        ThemeFiles.export(loaded,repacked)
        assertFalse(String(repacked.toByteArray(),Charsets.ISO_8859_1).contains(loaded.assets.getValue("garden")))
    }

    @Test fun builtInScenesKeepTheirOwnArtwork() {
        val art = StudioTheme.presets.map { scene ->
            assertEquals(scene, StudioTheme.read(scene.json(true), true))
            val out = ByteArrayOutputStream()
            ThemeFiles.export(scene, out)
            ZipInputStream(out.toByteArray().inputStream()).use { zip ->
                assertEquals("theme.json", zip.nextEntry.name)
                assertEquals(scene, StudioTheme.read(JSONObject(String(zip.readBytes()))))
                assertEquals("garden.img", zip.nextEntry.name)
                val bytes = zip.readBytes()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                assertEquals(2560, options.outWidth)
                assertEquals(1600, options.outHeight)
                bytes.contentHashCode()
            }
        }
        assertEquals(3, art.toSet().size)
        assertEquals("rain_garden", StudioTheme.read(StudioTheme().json(false).put("scene","../other")).scene)
    }

    @Test fun malformedPackagesDoNotChangeThemeOrReadArbitraryFiles() {
        val before = Themes.current
        val json = StudioTheme().json(false).put("assets",JSONObject().put("garden","../other"))
            .put("opacity",0).put("titleX",500).put("dock",-1)
        val parsed = StudioTheme.read(json)
        assertTrue(parsed.assets.isEmpty())
        assertEquals(72,parsed.opacity)
        assertEquals(100,parsed.titleX)
        assertEquals(0,parsed.dock)
        for (file in listOf("../garden.img","garden.img","unrelated.xml")) {
            val bytes=ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("theme.json"))
                zip.write(json.toString().toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(file))
                zip.write("invalid".toByteArray())
                zip.closeEntry()
            }
            assertTrue(runCatching { ThemeFiles.importPack(bytes.toByteArray().inputStream()) }.isFailure)
        }
        assertEquals(before,Themes.current)
    }
}
