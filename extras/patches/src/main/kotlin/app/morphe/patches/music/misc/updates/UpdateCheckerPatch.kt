package app.morphe.patches.music.misc.updates

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.returnEarly
import app.morphe.patcher.xml.XmlElement
import app.morphe.patches.shared.misc.settings.preference.ListPreference
import app.morphe.patches.shared.misc.settings.preference.NonInteractivePreference
import app.morphe.patches.shared.misc.settings.preference.PreferenceScreenPreference
import app.morphe.patches.shared.misc.settings.preference.SwitchPreference
import app.morphe.patches.music.misc.extension.sharedExtensionPatch
import app.morphe.patches.music.misc.settings.PreferenceScreen
import app.morphe.patches.music.misc.settings.settingsPatch
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import app.morphe.patches.music.shared.MusicActivityOnCreateFingerprint
import app.morphe.util.ResourceGroup
import app.morphe.util.copyResources

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/music/patches/updates/UpdateCheckerPatch;"

// The about page of RLX Patches looks up the latest release of the patches and offers the notice of new
// RLX releases, which a build of the mod does not offer: the mod checks for its own builds instead.
private const val RLX_ABOUT_PAGE_CLASS =
    "Lapp/morphe/extension/shared/settings/preference/about/RlxAboutPage;"

private const val PREFERENCE_CLASS =
    "app.morphe.extension.music.settings.preference.UpdateCheckPreference"

// A screen in no section: RLX Patches 2.6.0 and later put it at the end of the App section, after Privacy
// (earlier: sorted by key, right below "About").
private const val SCREEN_KEY = "morphe_settings_music_screen_00_about_updates"
private const val ICON_NAME = "morphe_settings_screen_00_updates"

// The update channels. Written into the arrays of the app here: the settings patch does not add the
// arrays of a list preference.
private const val CHANNEL_ENTRIES = "morphe_update_channel_entries"
private const val CHANNEL_VALUES = "morphe_update_channel_entry_values"

private fun XmlElement.appendArray(arrayName: String, vararg items: String) {
    appendChild("string-array") {
        setAttribute("name", arrayName)
        items.forEach { item ->
            appendChild("item") { text = item }
        }
    }
}

private val updateCheckerResourcePatch = resourcePatch {
    execute {
        resourceXml("res/values/arrays.xml").use { arrays ->
            arrays.root.appendArray(
                CHANNEL_ENTRIES,
                "@string/morphe_update_channel_entry_all",
                "@string/morphe_update_channel_entry_stable",
            )
            arrays.root.appendArray(CHANNEL_VALUES, "all", "stable")
        }
        copyResources(
            "updates",
            ResourceGroup("drawable", "$ICON_NAME.xml", "${ICON_NAME}_bold.xml"),
        )
    }
}

@Suppress("unused")
val updateCheckerPatch = bytecodePatch(
    name = "Update checker",
    description = "Adds an option to check for new builds on app startup.",
) {
    dependsOn(
        sharedExtensionPatch,
        settingsPatch,
        updateCheckerResourcePatch,
    )

    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    val updateUrl by stringOption(
        key = "updateUrl",
        default = "",
        title = "Update URL",
        description = "URL of the JSON file with the latest build. Leave empty to not check.",
    )

    val stableUpdateUrl by stringOption(
        key = "stableUpdateUrl",
        default = "",
        title = "Stable update URL",
        description = "URL of the JSON file with the latest stable build. Leave empty to offer no update channel.",
    )

    val changelogs by stringOption(
        key = "changelogs",
        default = "",
        title = "Notes of this build",
        description = "The notes of this build as JSON ({\"en\": \"...\"}), shown when it is the latest build.",
    )

    val buildNumber by stringOption(
        key = "buildNumber",
        default = "0",
        title = "Build number",
        description = "Build number of this APK. A newer build has a higher number.",
    ) { it != null && it.matches(Regex("^\\d+$")) }

    val versionInfo by stringOption(
        key = "versionInfo",
        default = "",
        title = "Version text",
        description = "Text shown in the settings for the installed build.",
    )

    execute {
        val url = updateUrl.orEmpty().trim()
        if (url.isEmpty()) return@execute

        val preferences = listOfNotNull(
            SwitchPreference("morphe_update_check", summary = true),
            // Every release, or stable builds only.
            // The arrays are written by the resource patch and named here.
            if (stableUpdateUrl.isNullOrBlank()) null else ListPreference(
                key = "morphe_update_channel",
                entriesKey = CHANNEL_ENTRIES,
                entryValuesKey = CHANNEL_VALUES,
            ),
            NonInteractivePreference(
                key = "morphe_update_check_now",
                tag = PREFERENCE_CLASS,
                selectable = true,
            ),
        )
        PreferenceScreen.Screen(
            key = SCREEN_KEY,
            summaryKey = null,
            icon = "@drawable/$ICON_NAME",
            iconBold = "@drawable/${ICON_NAME}_bold",
            layout = "@layout/morphe_preference_with_icon",
            sorting = PreferenceScreenPreference.Sorting.UNSORTED,
        ).addPreferences(*preferences.toTypedArray())

        val extension = mutableClassDefBy(EXTENSION_CLASS)
        // The value becomes a smali string: quotes, backslashes and line breaks (the notes) are escaped.
        fun replace(name: String, value: String) =
            (extension.methods.firstOrNull { it.name == name }
                ?: throw PatchException("Method $name not found")).returnEarly(
                value.replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\r", "").replace("\n", "\\n")
            )

        replace("updateUrl", url)
        replace("stableUpdateUrl", stableUpdateUrl.orEmpty().trim())
        replace("currentChangelogs", changelogs.orEmpty())
        replace("currentBuild", buildNumber!!)
        replace("versionInfo", versionInfo.orEmpty())

        mutableClassDefByOrNull(RLX_ABOUT_PAGE_CLASS)?.methods
            ?.firstOrNull { it.name == "fetchLatestVersion" }
            ?.returnEarly()
        mutableClassDefByOrNull(RLX_ABOUT_PAGE_CLASS)?.methods
            ?.firstOrNull { it.name == "offersUpdateNotice" }
            ?.returnEarly(false)

        MusicActivityOnCreateFingerprint.method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->onActivityCreated(Landroid/app/Activity;)V",
        )
    }
}
