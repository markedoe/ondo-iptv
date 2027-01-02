"""The CI configuration checks must reject what they exist to catch, and accept the repository.

Each test builds a small project in a temporary folder, with or without the defect, and runs the check on
it as CI does. Run: python3 -m unittest discover -s .github/scripts/tests
"""
import datetime
import json
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
REPOSITORY = SCRIPTS.parents[1]


def run(check: str, root: Path) -> tuple[int, str]:
    result = subprocess.run([sys.executable, str(SCRIPTS / f"check_{check}.py"), str(root)], capture_output=True, text=True)
    return result.returncode, result.stdout + result.stderr


class CheckTestCase(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)

    def write(self, relative: str, content) -> None:
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(content, bytes):
            path.write_bytes(content)
        else:
            path.write_text(content, encoding="utf-8")

    def assertPasses(self, check: str):
        code, output = run(check, self.root)
        self.assertEqual(code, 0, output)

    def assertFails(self, check: str, *messages: str):
        code, output = run(check, self.root)
        self.assertEqual(code, 1, output)
        for message in messages:
            self.assertIn(message, output)


class RepositoryTests(unittest.TestCase):
    def test_the_repository_passes_every_check(self):
        for check in ("translations", "privacy_manifest", "mac_entitlements", "neutrality", "awards", "app_store", "hang_guard"):
            code, output = run(check, REPOSITORY)
            self.assertEqual(code, 0, f"{check}: {output}")


class HangGuardTests(CheckTestCase):
    GUARD = "    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()\n"

    def test_a_test_class_with_the_guard_passes(self):
        self.write("android/core/src/test/kotlin/AGuardedTest.kt", "class AGuardedTest {\n" + self.GUARD + "    @Test\n    fun works() {}\n}\n")
        self.write("android/app/src/test/kotlin/Fixtures.kt", "object Fixtures {\n    val name = \"no test here\"\n}\n")
        self.assertPasses("hang_guard")

    def test_each_test_class_of_a_file_needs_the_guard(self):
        self.write("android/app/src/test/kotlin/TwoTest.kt",
                   "class FirstTest {\n" + self.GUARD + "    @Test\n    fun works() {}\n}\n\nclass SecondTest {\n    @Test\n    fun hangs() {}\n}\n")
        self.assertFails("hang_guard", "android/app/src/test/kotlin/TwoTest.kt: SecondTest")


    def test_every_class_declaration_and_test_annotation_counts(self):
        cases = {
            "abstract": "abstract class ZzBase {\n    @Test fun hangs() {}\n}\n",
            "annotated": "@RunWith(RobolectricTestRunner::class) class ZzTest {\n    @Test fun hangs() {}\n}\n",
            "private": "private class ZzTest {\n    @Test fun hangs() {}\n}\n",
            "nested": "object ZzHolder {\n    class ZzTest {\n        @Test fun hangs() {}\n    }\n}\n",
            "qualified": "class ZzTest {\n    @org.junit.Test fun hangs() {}\n}\n",
            "alias": "import org.junit.Test as Check\nclass ZzTest {\n    @Check fun hangs() {}\n}\n",
            "in a comment": "class ZzTest {\n    // " + self.GUARD.strip() + "\n    @Test fun hangs() {}\n}\n",
            "endless": "class ZzTest {\n    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard(Long.MAX_VALUE)\n"
                       "    @Test fun hangs() {}\n}\n",
        }
        for name, source in cases.items():
            with self.subTest(name):
                self.write("android/app/src/test/kotlin/ZzTest.kt", source)
                self.assertFails("hang_guard", "android/app/src/test/kotlin/ZzTest.kt: Zz")
        self.write("android/app/src/test/kotlin/ZzTest.kt", "class Placeholder")
        self.write("android/app/src/androidTest/kotlin/ZzTest.kt", "class ZzTest {\n    @Test fun hangs() {}\n}\n")
        self.assertFails("hang_guard", "android/app/src/androidTest/kotlin/ZzTest.kt: ZzTest")

    def test_helpers_nested_in_a_guarded_test_class_and_braces_in_strings_pass(self):
        self.write("android/app/src/test/kotlin/ZzTest.kt",
                   "class ZzTest {\n" + self.GUARD.replace("HangGuard()", "HangGuard(limitSeconds = 300)") +
                   '    private class Panel {\n        val body = """{"a":{"b":1}}""" + "}"\n        val url = "https://example.com"\n    }\n'
                   "    @Test fun works() {}\n}\n")
        self.assertPasses("hang_guard")


LANGUAGES = ("fr", "es", "pt", "zh-Hans", "ar", "hi")


def french(value: str) -> dict:
    """A text translated into every language of the app (the French value stands for all of them)."""
    return {"localizations": {code: {"stringUnit": {"state": "translated", "value": value}} for code in LANGUAGES}}


class TranslationsTests(CheckTestCase):
    def catalogue(self, strings: dict) -> None:
        self.write("App/Resources/Localizable.xcstrings", json.dumps({"sourceLanguage": "en", "strings": strings, "version": "1.0"}))

    def test_translated_texts_pass(self):
        self.write("App/Home.swift", 'Shelf(title: "New Movies", metrics: metrics)\n'
                                     'Text("Ondo")\nTextField("Server", text: $server, prompt: Text("http://example.com:8080"))\n'
                                     'Text("\\(count) items")\n')
        self.catalogue({"New Movies": french("Nouveaux films"), "Server": french("Serveur"),
                        "%lld items": french("%lld éléments")})
        self.assertPasses("translations")

    def test_a_text_with_a_table_is_looked_for_in_its_catalogue(self):
        self.write("App/Home.swift", 'Text("Session code", tableName: "Diagnostics")\nlet end = String(localized: "\\(count) left", table: "Diagnostics")\n')
        self.catalogue({"Session code": french("Code"), "%lld left": french("%lld")})
        self.assertFails("translations", "'Session code' is not in Diagnostics.xcstrings")
        strings = {"Session code": french("Code"), "%lld left": french("%lld restants")}
        self.write("App/Resources/Diagnostics.xcstrings", json.dumps({"sourceLanguage": "en", "strings": strings, "version": "1.0"}))
        self.assertPasses("translations")
        del strings["Session code"]["localizations"]["ar"]
        self.write("App/Resources/Diagnostics.xcstrings", json.dumps({"sourceLanguage": "en", "strings": strings, "version": "1.0"}))
        self.assertFails("translations", "no Arabic translation in Diagnostics.xcstrings: 'Session code'")

    def test_an_interpolated_text_needs_its_key(self):
        self.write("App/Home.swift", 'Text("\\(count) new things")\nText("\\(name) has \\(rows.filter { $0.on }.count) rows, '
                                     '\\(on ? "on" : "off") at 50%")\nText("\\(count)")\n')
        self.catalogue({"%@ has %lld rows, %@ at 50%%": french("%1$@ a %2$lld lignes, %3$@ à 50 %%")})
        self.assertFails("translations", "App/Home.swift:1: '\\\\(count) new things' has no key in Localizable.xcstrings")
        self.catalogue({"%@ has %lld rows, %@ at 50%%": french("%1$@ a %2$lld lignes, %3$@ à 50 %%"),
                        "%lld new things": french("%lld nouveautés")})
        self.assertPasses("translations")

    def test_a_shown_text_whose_key_is_stale_or_not_to_translate_fails(self):
        self.write("App/Home.swift", 'Text("Brand new")\n')
        for entry in ({"extractionState": "stale"}, {"shouldTranslate": False}):
            with self.subTest(entry=entry):
                self.catalogue({"Brand new": entry})
                self.assertFails("translations", "'Brand new' is shown, but Localizable.xcstrings marks it stale or not to translate")

    def test_every_localizing_form_is_read(self):
        forms = ('Tab("A tab", systemImage: "tv") {}', 'ShareLink("A share", item: url)', '.navigationSubtitle("A subtitle")',
                 '.accessibilityValue("A value")', '.badge("A badge")', '.searchable(text: $query, prompt: "A prompt")',
                 'Text(LocalizedStringResource("A resource"))', 'Text(NSLocalizedString("A legacy", comment: ""))',
                 'let title: LocalizedStringKey = "A title"', 'Text(on ? "A choice" : "Other")',
                 'Text(on ? "Other" : "A choice")')
        for form in forms:
            with self.subTest(form=form):
                self.write("App/Home.swift", form + "\n")
                self.catalogue({"Other": french("Autre")})
                self.assertFails("translations", "App/Home.swift:1: 'A ")
        self.write("App/Home.swift", 'Text(initials.isEmpty ? "TV" : initials)\n')
        self.assertPasses("translations")

    def test_a_key_without_french_fails(self):
        self.catalogue({"New Movies": {"localizations": {}}})
        self.assertFails("translations", "no French translation", "New Movies")

    def test_a_french_text_still_to_review_fails(self):
        self.catalogue({"New Movies": {"localizations": {"fr": {"stringUnit": {"state": "needs_review", "value": "Nouveaux"}}}}})
        self.assertFails("translations", "New Movies")

    def test_every_plural_form_must_be_translated(self):
        plural = {"one": {"stringUnit": {"state": "translated", "value": "%lld élément"}}, "other": {"stringUnit": {"state": "new", "value": ""}}}
        self.catalogue({"%lld items": {"localizations": {"fr": {"variations": {"plural": plural}}}}})
        self.assertFails("translations", "%lld items")

    def test_a_key_missing_one_language_fails(self):
        entry = french("Nouveaux films")
        del entry["localizations"]["hi"]
        self.catalogue({"New Movies": entry})
        self.assertFails("translations", "no Hindi translation", "New Movies")

    def test_a_permission_prompt_missing_one_language_fails(self):
        self.catalogue({"New Movies": french("Nouveaux films")})
        prompt = french("Ondo recherche les appareils de votre réseau.")
        del prompt["localizations"]["ar"]
        self.write("App/Resources/InfoPlist.xcstrings",
                   json.dumps({"sourceLanguage": "en", "strings": {"NSLocalNetworkUsageDescription": prompt}, "version": "1.0"}))
        self.assertFails("translations", "no Arabic translation in InfoPlist.xcstrings", "NSLocalNetworkUsageDescription")

    def test_a_permission_prompt_missing_from_its_catalogue_fails(self):
        # The system shows the prompt in English in every language when InfoPlist.xcstrings has no entry for it.
        self.catalogue({"New Movies": french("Nouveaux films")})
        self.write("project.yml", "    info:\n      properties:\n        NSLocalNetworkUsageDescription: Ondo looks for TVs.\n"
                                  "        NSCameraUsageDescription: Ondo scans a playlist's QR code.\n")
        self.write("App/Resources/InfoPlist.xcstrings", json.dumps(
            {"sourceLanguage": "en", "strings": {"NSLocalNetworkUsageDescription": french("Ondo cherche les TV.")}, "version": "1.0"}))
        self.assertFails("translations", "NSCameraUsageDescription")
        self.write("project.yml", "    info:\n      properties:\n        NSLocalNetworkUsageDescription: Ondo looks for TVs.\n")
        self.assertPasses("translations")

    def test_stale_keys_are_ignored(self):
        self.catalogue({"Old Row": {"extractionState": "stale", "localizations": {}}})
        self.assertPasses("translations")

    def test_a_text_missing_from_the_catalogue_fails_with_its_place(self):
        self.catalogue({"New Movies": french("Nouveaux films")})
        self.write("App/Home.swift", 'let a = 1\nShelf(title: "Brand New Row", metrics: metrics)\n')
        self.assertFails("translations", "App/Home.swift:2", "Brand New Row")

    def test_placeholders_kept_in_another_order_pass(self):
        self.catalogue({"Starts at %1$@ on %2$@": french("Sur %2$@ à %1$@"), "%@ of %@": french("%2$@ : %1$@"),
                        "%lld%% watched": french("%lld %% vu")})
        self.assertPasses("translations")

    def test_a_number_read_as_a_text_fails(self):
        self.catalogue({"Season %lld": french("Saison %@")})
        self.assertFails("translations", "French text in Localizable.xcstrings does not keep the placeholders of 'Season %lld'")

    def test_a_missing_or_extra_placeholder_fails(self):
        self.catalogue({"Next: %@": french("À suivre"), "Delete “%@”?": french("Supprimer « %@ » de %@ ?")})
        self.assertFails("translations", "'Next: %@'", "'Delete “%@”?'")

    def test_a_stray_percent_sign_fails(self):
        self.catalogue({"Next: %@": french("À suivre : %@ (50 %)")})
        self.assertFails("translations", "'Next: %@'")

    def test_an_arabic_digit_inside_a_placeholder_fails(self):
        self.catalogue({"Starts at %1$@ on %2$@": french("يبدأ في %١$@ على %2$@")})
        self.assertFails("translations", "'Starts at %1$@ on %2$@'")

    def test_positional_and_plain_placeholders_mixed_fail(self):
        self.catalogue({"%@ of %@": french("%2$@ sur %@")})
        self.assertFails("translations", "'%@ of %@'")

    def plural(self, forms: dict) -> dict:
        """%lld seasons in every language, with the plural forms given for Arabic and French."""
        values = {"fr": {"one": "%lld saison", "many": "%lld saisons", "other": "%lld saisons"},
                  "es": {"one": "%lld temporada", "many": "%lld temporadas", "other": "%lld temporadas"},
                  "pt": {"one": "%lld temporada", "many": "%lld temporadas", "other": "%lld temporadas"},
                  "zh-Hans": {"other": "%lld 季"}, "hi": {"one": "%lld सीज़न", "other": "%lld सीज़न"},
                  "ar": {"zero": "%lld موسم", "one": "موسم واحد", "two": "موسمان", "few": "%lld مواسم",
                         "many": "%lld موسمًا", "other": "%lld موسم"}}
        values.update(forms)
        return {"localizations": {code: {"variations": {"plural": {
            case: {"stringUnit": {"state": "translated", "value": value}} for case, value in cases.items()}}}
            for code, cases in values.items()}}

    def test_plural_forms_of_each_language_pass(self):
        self.catalogue({"%lld seasons": self.plural({})})
        self.assertPasses("translations")

    def test_arabic_without_its_dual_fails(self):
        self.catalogue({"%lld seasons": self.plural({"ar": {"one": "موسم واحد", "few": "%lld مواسم", "other": "%lld موسم"}})})
        self.assertFails("translations", "Arabic plural forms in Localizable.xcstrings are ['few', 'one', 'other']", "%lld seasons")

    def test_a_plural_form_with_another_placeholder_fails(self):
        self.catalogue({"%lld seasons": self.plural({"fr": {"one": "%lld saison", "many": "%lld saisons", "other": "%@ saisons"}})})
        self.assertFails("translations", "French plural.other text in Localizable.xcstrings", "%lld seasons")


class PrivacyManifestTests(CheckTestCase):
    def manifest(self, *categories: str, reasons=("C617.1",)) -> None:
        entries = [{"NSPrivacyAccessedAPIType": category, "NSPrivacyAccessedAPITypeReasons": list(reasons)} for category in categories]
        self.write("App/Resources/PrivacyInfo.xcprivacy", plistlib.dumps({"NSPrivacyTracking": False, "NSPrivacyAccessedAPITypes": entries}))
        (self.root / "Packages/IPTVCore/Sources").mkdir(parents=True, exist_ok=True)

    def test_an_undeclared_api_fails_with_the_file(self):
        self.manifest()
        self.write("App/Model/Preferences.swift", 'let tab = UserDefaults.standard.string(forKey: "tab")\n')
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategoryUserDefaults", "App/Model/Preferences.swift")

    def test_a_declared_api_passes(self):
        self.manifest("NSPrivacyAccessedAPICategoryUserDefaults")
        self.write("App/Model/Preferences.swift", "@AppStorage(\"tab\") var tab = 0\n")
        self.assertPasses("privacy_manifest")

    def test_core_package_code_is_checked_too(self):
        self.manifest()
        self.write("Packages/IPTVCore/Sources/IPTVCore/Disk.swift", "let free = values.volumeAvailableCapacityForImportantUsage\n")
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategoryDiskSpace")

    def test_debug_only_code_is_ignored(self):
        self.manifest()
        self.write("App/Model/Screenshots.swift", "#if DEBUG\n#if os(macOS)\nlet a = 1\n#endif\nlet r = UserDefaults.standard\n#endif\n")
        self.assertPasses("privacy_manifest")

    def test_the_else_branch_of_a_debug_block_ships(self):
        self.manifest()
        self.write("App/Model/Clock.swift", "#if DEBUG\nlet up = 0.0\n#else\nlet up = ProcessInfo.processInfo.systemUptime\n#endif\n")
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategorySystemBootTime")

    def test_code_that_debug_or_another_condition_turns_on_ships(self):
        self.manifest()
        self.write("App/Model/Preferences.swift", "#if DEBUG || TESTFLIGHT_DOWNLOADS\nlet r = UserDefaults.standard\n#endif\n")
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategoryUserDefaults", "App/Model/Preferences.swift")
        self.write("App/Model/Preferences.swift", "#if DEBUG && os(iOS)\nlet r = UserDefaults.standard\n#elseif DEBUG\n"
                   "let s = UserDefaults.standard\n#endif\n")
        self.assertPasses("privacy_manifest")

    def test_c_code_of_the_core_package_is_checked_too(self):
        self.manifest()
        self.write("Packages/IPTVCore/Sources/CZlib/czlib.c", "struct stat info;\nint ok = lstat(path, &info) == 0;\n")
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategoryFileTimestamp", "Packages/IPTVCore/Sources/CZlib/czlib.c")

    def test_c_debug_only_code_is_ignored_but_not_its_opposite(self):
        self.manifest()
        self.write("Packages/IPTVCore/Sources/CZlib/debug.c", "#ifdef DEBUG\nint ok = stat(path, &info);\n#endif\n")
        self.assertPasses("privacy_manifest")
        self.write("Packages/IPTVCore/Sources/CZlib/release.c", "#ifndef DEBUG\nint ok = fstatfs(fd, &info);\n#endif\n")
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategoryDiskSpace", "release.c")
        self.write("Packages/IPTVCore/Sources/CZlib/release.c", "#if defined(DEBUG) || defined(VERBOSE)\nint ok = fstatfs(fd, &info);\n"
                   "#elif 0\nint a = 0;\n#endif /* DEBUG */\n")
        self.assertFails("privacy_manifest", "NSPrivacyAccessedAPICategoryDiskSpace", "release.c")
        self.write("Packages/IPTVCore/Sources/CZlib/release.c", "# if defined DEBUG && !defined(NDEBUG)\nint ok = fstatfs(fd, &info);\n"
                   "# endif\n")
        self.assertPasses("privacy_manifest")

    def test_a_category_needs_a_reason(self):
        self.manifest("NSPrivacyAccessedAPICategoryFileTimestamp", reasons=())
        self.assertFails("privacy_manifest", "declared without a reason")


class MacEntitlementsTests(CheckTestCase):
    RELEASE = "App/Resources/Ondo-macOS.entitlements"
    COMPLETE = {
        "com.apple.security.app-sandbox": True,
        "com.apple.security.network.client": True,
        "com.apple.security.files.user-selected.read-write": True,
    }

    def project(self, entitlements: dict, referenced: bool = True) -> None:
        line = f'"CODE_SIGN_ENTITLEMENTS[sdk=macosx*]": {self.RELEASE}' if referenced else ""
        self.write("project.yml", f"targets:\n  Ondo:\n    settings:\n      base:\n        {line}\n")
        self.write(self.RELEASE, plistlib.dumps(entitlements))

    def test_the_sandbox_entitlements_pass(self):
        self.project(self.COMPLETE)
        self.assertPasses("mac_entitlements")

    def test_without_network_nothing_loads(self):
        self.project({key: value for key, value in self.COMPLETE.items() if key != "com.apple.security.network.client"})
        self.assertFails("mac_entitlements", "com.apple.security.network.client")

    def test_the_server_entitlement_app_review_refused_must_not_come_back(self):
        self.project(self.COMPLETE | {"com.apple.security.network.server": True})
        self.assertFails("mac_entitlements", "com.apple.security.network.server")

    def test_without_user_selected_files_nothing_imports(self):
        self.project({key: value for key, value in self.COMPLETE.items() if key != "com.apple.security.files.user-selected.read-write"})
        self.assertFails("mac_entitlements", "com.apple.security.files.user-selected.read-write")

    def test_read_only_file_access_is_not_enough(self):
        self.project({key: value for key, value in self.COMPLETE.items() if key != "com.apple.security.files.user-selected.read-write"}
                     | {"com.apple.security.files.user-selected.read-only": True})
        self.assertFails("mac_entitlements", "com.apple.security.files.user-selected.read-write")

    def test_an_entitlement_no_feature_needs_fails(self):
        self.project(self.COMPLETE | {"com.apple.security.device.camera": True})
        self.assertFails("mac_entitlements", "com.apple.security.device.camera, which no feature needs")

    def test_a_debug_entitlement_must_not_ship(self):
        self.project(self.COMPLETE | {"com.apple.security.cs.disable-library-validation": True})
        self.assertFails("mac_entitlements", "disable-library-validation")

    def test_the_release_build_must_be_signed_with_that_file(self):
        self.project(self.COMPLETE, referenced=False)
        self.assertFails("mac_entitlements", "project.yml does not sign")


class NeutralityTests(CheckTestCase):
    def test_fictional_names_pass(self):
        self.write("Tests/Search.swift", 'let channel = "FR: TV1 HD" // being watched\nlet header = "#KODIPROP:inputstream"\n')
        self.write("README.md", "Ondo est un lecteur : il ne fournit aucun contenu.\n")
        self.assertPasses("neutrality")

    def test_another_iptv_app_fails(self):
        self.write("App/Catchup.swift", "// Same rules as TiviMate\n")
        self.assertFails("neutrality", "App/Catchup.swift:1", "another IPTV app")

    def test_free_iptv_fails_in_both_languages(self):
        self.write("fastlane/metadata/en-US/description.txt", "The best free IPTV player.\n")
        self.write("fastlane/metadata/fr-FR/description.txt", "Un lecteur IPTV gratuit.\n")
        self.assertFails("neutrality", "en-US/description.txt:1", "fr-FR/description.txt:1", "calls IPTV free")

    def test_free_iptv_fails_in_every_language_of_the_apps(self):
        texts = {
            "es": "El mejor reproductor de IPTV gratis.",
            "es-gratuito": "Un reproductor IPTV gratuito.",
            "pt": "Assista IPTV grátis no seu celular.",
            "pt-de-graca": "Assista IPTV de graça no seu celular.",
            "en-hyphen": "The best free-IPTV player.",
            "en-joined": "#freeIPTV",
            "zh": "最佳免费IPTV播放器",
            "zh-de": "免费的 IPTV 播放器",
            "ar": "أفضل مشغل IPTV مجاني",
            "hi": "सबसे अच्छा मुफ़्त IPTV प्लेयर",
            "hi-precomposed": "सबसे अच्छा मु\u095e\u094dत IPTV प्लेयर",  # फ़ as one code point (U+095E)
            "hi-without-nukta": "मुफ्त IPTV देखें",
        }
        for name, text in texts.items():
            self.write(f"android/app/src/main/res/values-{name}/strings.xml", f"<string name=\"tagline\">{text}</string>\n")
        self.assertFails("neutrality", "calls IPTV free",
                         *(f"values-{name}/strings.xml:1" for name in texts))

    def test_a_free_app_is_not_free_iptv(self):
        self.write("fastlane/metadata/es-ES/description.txt", "Ondo es gratis. Es un reproductor IPTV: no incluye contenido.\n")
        self.write("App/Resources/Notes.txt", "免费下载。IPTV 播放器，不提供内容。\n")
        self.assertPasses("neutrality")

    def test_a_real_channel_fails(self):
        self.write("Tests/Fixtures/sample.m3u", "#EXTM3U\n#EXTINF:-1,France 2 HD\nhttp://example.com/2.m3u8\n")
        self.assertFails("neutrality", "sample.m3u:2", "real channel")

    def test_more_apps_free_wordings_and_channels_fail(self):
        for text, reason in (("Works like Plex.", "another IPTV app"), ("An alternative to Televizo.", "another IPTV app"),
                             ("Better than Kodi.", "another IPTV app"), ("OTT Player and IPTVX.", "another IPTV app"),
                             ("IPTV 100% free.", "calls IPTV free"), ("IPTV totally free.", "calls IPTV free"),
                             ("Free live TV channels.", "calls IPTV free"), ("free m3u playlists", "calls IPTV free"),
                             ("free Xtream IPTV lists", "calls IPTV free"), ("IPTV gratuitement.", "calls IPTV free"),
                             ("Des chaînes gratuites.", "calls IPTV free"), ("Watch free\nIPTV.", "calls IPTV free"),
                             ('let names = ["BBC One", "ESPN"]', "real channel"), ("France 24 live", "real channel"), ("RTL Zwei HD", "real channel")):
            with self.subTest(text=text):
                self.write("docs/zz.md", text + "\n")
                self.assertFails("neutrality", "docs/zz.md:1", reason)

    def test_free_elsewhere_and_a_kodi_tag_pass(self):
        self.write("docs/zz.md", "Memory is free while a large playlist loads.\nThe #KODIPROP lines of a Kodi playlist.\n"
                   "Arabic reads right to left (RTL).\n"
                   "The rule: never \"free\" IPTV.\n")
        self.assertPasses("neutrality")

    def test_a_file_name_and_a_file_that_is_not_utf8_are_checked(self):
        self.write("docs/tivimate-comparison.md", "x\n")
        self.assertFails("neutrality", "docs/tivimate-comparison.md: its name names another IPTV app")
        (self.root / "docs/tivimate-comparison.md").unlink()
        self.write("docs/zz.txt", "Better than TiviMate\n".encode("utf-16"))
        self.assertFails("neutrality", "docs/zz.txt:1: names another IPTV app")
        self.write("docs/zz.txt", "caf\xe9\n".encode("latin-1"))
        self.assertFails("neutrality", "docs/zz.txt: not UTF-8 text")
        self.write("docs/zz.txt", b"\x1aE\xdf\xa3\x00\x00binary")
        self.assertPasses("neutrality")


if __name__ == "__main__":
    unittest.main()


class AwardsTests(CheckTestCase):
    AWARDS = {"awards": [{"id": "palme-dor", "group": "cannes", "names": {"en": "Palme d'Or", "fr": "Palme d'or"}}],
              "films": [{"titles": ["Pulp Fiction"], "year": 1994, "awards": [["palme-dor", 1994, 1]]}],
              "seriesAwards": [{"id": "emmy-drama-series", "group": "emmys", "names": {"en": "Primetime Emmy Award for Outstanding Drama Series"}}],
              "series": [{"titles": ["Breaking Bad"], "year": 2008, "awards": [["emmy-drama-series", 2013, 1]]}]}

    def both(self, document: dict, android: dict | None = None):
        self.write("App/Resources/awards.json", json.dumps(document))
        self.write("android/app/src/main/assets/awards.json", json.dumps(android or document))

    def test_accepts_the_same_well_formed_file(self):
        self.both(self.AWARDS)
        self.assertPasses("awards")

    def test_rejects_copies_that_differ(self):
        changed = json.loads(json.dumps(self.AWARDS))
        changed["films"][0]["year"] = 1995
        self.both(self.AWARDS, changed)
        self.assertFails("awards", "copies differ")

    def test_rejects_an_award_id_that_points_elsewhere(self):
        wrong = json.loads(json.dumps(self.AWARDS))
        wrong["films"][0]["awards"] = [["palme-dor", 1994, 0]]
        self.both(wrong)
        self.assertFails("awards", "Pulp Fiction should have won palme-dor in 1994")

    def test_rejects_an_entry_for_an_unknown_award(self):
        wrong = json.loads(json.dumps(self.AWARDS))
        wrong["films"].append({"titles": ["Other"], "awards": [["golden-raspberry", 2000, 1]]})
        self.both(wrong)
        self.assertFails("awards", "bad award entry")

    def test_rejects_a_series_award_among_the_films(self):
        # The apps released before series had awards read the films only: a series award there shows a series as a film.
        wrong = json.loads(json.dumps(self.AWARDS))
        wrong["films"].append({"titles": ["Breaking Bad"], "year": 2008, "awards": [["emmy-drama-series", 2013, 1]]})
        self.both(wrong)
        self.assertFails("awards", "Breaking Bad: bad award entry")

    def test_rejects_an_id_of_both_a_film_and_a_series_award(self):
        wrong = json.loads(json.dumps(self.AWARDS))
        wrong["seriesAwards"].append({"id": "palme-dor", "group": "cannes", "names": {"en": "Palme d'Or"}})
        self.both(wrong)
        self.assertFails("awards", "ids both of a film and of a series award")

    def test_rejects_a_series_award_that_points_elsewhere(self):
        wrong = json.loads(json.dumps(self.AWARDS))
        wrong["series"][0]["awards"] = [["emmy-drama-series", 2013, 0]]
        self.both(wrong)
        self.assertFails("awards", "Breaking Bad should have won emmy-drama-series in 2013")

    def test_rejects_a_missing_copy(self):
        self.write("App/Resources/awards.json", json.dumps(self.AWARDS))
        self.assertFails("awards", "missing awards data")


class AppStoreTests(CheckTestCase):
    """The App Store edition: nothing dormant, no private API, a listing and review notes App Review accepts."""
    YEAR = datetime.datetime.now(datetime.timezone.utc).year
    LISTING = {"name.txt": "Ondo", "subtitle.txt": "Movies, series & TV player", "keywords.txt": "m3u,epg",
               "promotional_text.txt": "Your provider's movies.", "description.txt": "Ondo is a player only.",
               "release_notes.txt": "• Movies start faster. Some channels may be offline.",
               "support_url.txt": "https://example.com/support", "privacy_url.txt": "https://example.com/privacy",
               "marketing_url.txt": "https://example.com/"}
    NOTES = ("HOW TO TEST: add the M3U URL https://example.github.io/ondo-iptv/review/ondo-review.m3u.\nLocal network (NSLocalNetworkUsageDescription). Notifications. "
             "NSAllowsArbitraryLoads. UIBackgroundModes audio. com.apple.security.network.client.\n")
    FLAGS = ("enum FeatureFlags {\n    #if TESTFLIGHT_DOWNLOADS || DEBUG\n    static let downloads: Bool = {\n"
             "        #if TESTFLIGHT_DOWNLOADS\n        return true\n        #else\n"
             "        return !ProcessInfo.processInfo.arguments.contains(\"-uitest-showcase\")\n        #endif\n"
             "    }()\n    #endif\n}\n")

    def setUp(self):
        super().setUp()
        self.project()
        self.write("App/Resources/Ondo-macOS.entitlements",
                   plistlib.dumps({"com.apple.security.app-sandbox": True, "com.apple.security.network.client": True}))
        self.write(".github/workflows/release.yml", "      EDITION: ${{ github.event.inputs.edition || 'app-store' }}\n")
        self.write("fastlane/Fastfile", "  args << \"'SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) TESTFLIGHT_DOWNLOADS'\" "
                   "if testflight_edition?\n\ndef testflight_edition?\n  ENV[\"EDITION\"] == \"testflight\"\nend\n")
        self.write("fastlane/metadata/copyright.txt", f"© {self.YEAR} example\n")
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES)
        for locale in ("en-US", "fr-FR"):
            for name, text in self.LISTING.items():
                self.write(f"fastlane/metadata/{locale}/{name}", text + "\n")
        self.write("App/Features/Flags.swift", self.FLAGS)
        self.write("App/Model/Reminders.swift", "let center = UNUserNotificationCenter.current()  // reminders\n")
        self.write("App/Model/DownloadManager.swift",
                   "#if TESTFLIGHT_DOWNLOADS || DEBUG\nfinal class DownloadManager {\n"
                   "    let configuration = URLSessionConfiguration.background(withIdentifier: \"d\")\n}\n#endif\n")
        self.write("App/Features/Movie.swift", "#if os(iOS)\nlet a = 1\n#endif\n#if TESTFLIGHT_DOWNLOADS || DEBUG\n"
                   "let button = DownloadButton(item: item)\n#endif\n")

    def project(self, extra: str = "", modes: str = " [audio]") -> None:
        self.write("project.yml", f"        NSHumanReadableCopyright: © {self.YEAR} example\n"
                   "        NSAppTransportSecurity:\n          NSAllowsArbitraryLoads: true\n"
                   f"        NSLocalNetworkUsageDescription: Ondo looks for TVs.\n        UIBackgroundModes:{modes}\n" + extra)

    def test_the_app_store_edition_passes(self):
        self.assertPasses("app_store")

    def test_a_built_in_third_party_playlist_fails(self):
        self.write("App/Model/AppPaths.swift", 'static let demo = URL(string: "https://lists.example.io/countries/fr.m3u")!\n')
        self.assertFails("app_store", "App/Model/AppPaths.swift: https://lists.example.io/countries/fr.m3u is a playlist")

    def test_a_third_party_playlist_in_the_android_app_fails(self):
        self.write("android/app/src/main/kotlin/Demo.kt", 'const val DEMO = "https://streams.example.tv/live/index.m3u8"\n')
        self.assertFails("app_store", "Demo.kt: https://streams.example.tv/live/index.m3u8 is a playlist")

    def test_a_public_channel_list_in_the_review_notes_fails(self):
        self.write("fastlane/metadata/review_information/notes.txt",
                   self.NOTES + "Or tap Try the demo: https://iptv-org.github.io/iptv/countries/fr.m3u\n")
        self.assertFails("app_store", "is a playlist the apps or the review notes would point to",
                         "names a public channel list (iptv-org)")

    def test_review_notes_without_our_test_playlist_fail(self):
        self.write("fastlane/metadata/review_information/notes.txt",
                   self.NOTES.replace("https://example.github.io/ondo-iptv/review/ondo-review.m3u", "a playlist"))
        self.assertFails("app_store", "the review notes do not give the test playlist hosted on our site")

    def test_placeholders_and_our_own_playlist_pass(self):
        self.write("App/Features/AddPlaylist.swift", 'TextField("Playlist URL", text: $url, prompt: Text("http://…/playlist.m3u"))\n'
                   'let sample = "http://provider.example.com/list.m3u"\n')
        self.write("android/app/src/main/kotlin/Hint.kt", 'const val HINT = "https://example.github.io/ondo-iptv/review/ondo-review.m3u"\n')
        self.assertPasses("app_store")

    def test_a_playlist_in_debug_only_code_is_not_shipped(self):
        self.write("App/Model/UITestFixture.swift", '#if DEBUG\nlet hls = "https://devstreaming.example.net/bipbop/master.m3u8"\n'
                   'let other = "https://cdn.example.tv/master.m3u8"\n#endif\n')
        self.assertPasses("app_store")

    def test_a_listing_naming_addic7ed_fails(self):
        self.write("fastlane/metadata/fr-FR/description.txt", "Sous-titres : OpenSubtitles, Addic7ed pour les séries.\n")
        self.assertFails("app_store", "fastlane/metadata/fr-FR/description.txt:1 names Addic7ed")

    def test_download_code_the_app_store_edition_compiles_fails(self):
        self.write("App/Features/Series.swift", "#if DEBUG\nlet a = 1\n#else\nlet manager = DownloadManager.shared\n#endif\n")
        self.assertFails("app_store", "App/Features/Series.swift: the App Store edition compiles download code")

    def test_download_code_under_a_platform_condition_still_ships(self):
        self.write("App/Player/Delegate.swift", "#if os(iOS)\nlet id = DownloadManager.sessionIdentifier\n#endif\n")
        self.assertFails("app_store", "App/Player/Delegate.swift")

    def test_a_feature_switched_off_for_good_is_dormant(self):
        self.write("App/Features/Flags.swift", self.FLAGS.replace("enum FeatureFlags {\n", "enum FeatureFlags {\n    static let extra = false\n"))
        self.assertFails("app_store", "FeatureFlags.extra is off in the App Store edition")

    def test_a_computed_feature_switched_off_for_good_is_dormant(self):
        for flag in ("static var extra: Bool { false }", "static var extra: Bool { return false }",
                     "static func extra() -> Bool { false }", "static let extra: Bool = {\n        return false\n    }()"):
            with self.subTest(flag=flag):
                self.write("App/Features/Flags.swift", self.FLAGS.replace("enum FeatureFlags {\n", f"enum FeatureFlags {{\n    {flag}\n"))
                self.assertFails("app_store", "FeatureFlags.extra is off in the App Store edition")

    def test_a_switch_read_at_run_time_is_a_hidden_feature(self):
        self.write("App/Features/Flags.swift", self.FLAGS.replace(
            "enum FeatureFlags {\n", "enum FeatureFlags {\n    static var unlocked: Bool { UserDefaults.standard.bool(forKey: \"code\") }\n"))
        self.assertFails("app_store", "FeatureFlags reads something at run time")

    def test_a_switch_turned_by_an_argument_a_date_icloud_or_a_file_is_a_hidden_feature(self):
        for switch in ('CommandLine.arguments.contains("-unlock")', "Date.now > Self.launchDay",
                       'NSUbiquitousKeyValueStore.default.bool(forKey: "unlock")',
                       'FileManager.default.fileExists(atPath: "/tmp/unlock")', 'getenv("ONDO_UNLOCK") != nil'):
            with self.subTest(switch=switch):
                self.write("App/Features/Flags.swift", self.FLAGS.replace(
                    "enum FeatureFlags {\n", f"enum FeatureFlags {{\n    static var unlocked: Bool {{ {switch} }}\n"))
                self.assertFails("app_store", "FeatureFlags reads something at run time")

    def test_a_dormant_flag_or_switch_outside_enum_feature_flags_fails(self):
        self.write("App/Features/Common/Hidden.swift",
                   "struct HiddenSwitches {\n    static let secretRecorder = false\n"
                   "    static var unlocked: Bool { UserDefaults.standard.bool(forKey: \"unlock\") }\n}\n")
        self.assertFails("app_store", "HiddenSwitches.secretRecorder is off in the App Store edition",
                         "HiddenSwitches reads something at run time")
        self.write("App/Features/Common/Hidden.swift",
                   "extension FeatureFlags {\n    static let recorder = false\n"
                   "    static var remote: Bool { Date() > Date(timeIntervalSince1970: 1_800_000_000) }\n}\n")
        self.assertFails("app_store", "FeatureFlags.recorder is off in the App Store edition",
                         "FeatureFlags reads something at run time")
        for constant, name in (("static let enableRecorder = false", "enableRecorder"),
                               ("static var showRecorder: Bool { false }", "showRecorder"),
                               ("static var recorderFeature = !true", "recorderFeature"),
                               ("let recorderEnabled = false", "recorderEnabled"),
                               ("private let allowRecorder = false", "allowRecorder")):
            with self.subTest(constant=constant):
                top_level = "static" not in constant
                self.write("App/Features/Common/Hidden.swift",
                           constant + "\n" if top_level else f"struct Player {{\n    {constant}\n}}\n")
                self.assertFails("app_store", f"{name} is off for good in the App Store edition")

    def test_ordinary_false_values_and_test_hooks_are_not_dormant_flags(self):
        self.write("App/Features/Common/Hidden.swift",
                   "private struct RisenKey: EnvironmentKey {\n    static let defaultValue = false\n}\n"
                   "final class Player {\n    static var isRunning = false\n    private var value = false\n"
                   "    func f() { let done = false; _ = done }\n    #if DEBUG\n"
                   "    private static let stays = ProcessInfo.processInfo.arguments.contains(\"-uitest-fixture\")\n"
                   "    #else\n    private static let stays = false\n    #endif\n"
                   "    #if DEBUG\n    static let showGrid = ProcessInfo.processInfo.arguments.contains(\"-uitest-grid\")\n"
                   "    #else\n    static let showGrid = false\n    #endif\n"
                   "    static let limit = 2 > 1\n    static let pending = false || Self.isRunning\n}\n")
        self.assertPasses("app_store")

    def test_ordinary_code_that_writes_false_is_no_dormant_flag(self):
        for code in ("final class Field: UIView {\n    override var canBecomeFirstResponder: Bool { false }\n}\n",
                     "protocol Playable {}\nextension Playable {\n    var isLive: Bool { false }\n"
                     "    static var showsBadge: Bool { false }\n}\n",
                     "struct Channel {\n    func isLive() -> Bool { false }\n    static func useCache() -> Bool { false }\n}\n",
                     "struct Settings {\n    static let defaultAutoplay = false\n    var showRatings = false\n}\n",
                     "private let x = false\nlet shouldRetry = false\n",
                     "final class Base {\n    override class var enableX: Bool { false }\n}\n"):
            with self.subTest(code=code):
                self.write("App/Features/Common/Hidden.swift", code)
                self.assertPasses("app_store")

    def test_only_a_declaration_from_a_test_argument_is_a_test_hook(self):
        # The debug build compares the switch with a test argument, but does not declare it from one: still dormant.
        self.write("App/Features/Common/Hidden.swift",
                   "struct Player {\n    static let showRecorder = false\n    #if DEBUG\n"
                   "    static let probe = showRecorder == ProcessInfo.processInfo.arguments.contains(\"-uitest-x\")\n"
                   "    #endif\n}\n")
        self.assertFails("app_store", "showRecorder is off for good in the App Store edition")

    def test_a_lone_flag_or_a_features_type_is_no_switch_holder(self):
        # RemuxServer's `Flag` (an atomic Bool), a country's flag, what a player can do: not the edition's switches.
        self.write("App/Player/Remux.swift",
                   "private final class Flag {\n    private var value = false\n    var isSet: Bool { value }\n}\n"
                   "struct CountryFlag {\n    let url = URL(string: \"https://example.com/fr.png\")\n}\n"
                   "enum PlayerFeatures {\n    static let version = Bundle.main.infoDictionary\n"
                   "    static var since: Date { Date() }\n    static let pip = false\n}\n")
        self.assertPasses("app_store")
        for holder in ("enum PlayerFeatureFlags", "struct HiddenToggles", "enum Experiments"):
            with self.subTest(holder=holder):
                self.write("App/Player/Remux.swift", f"{holder} {{\n    static var since: Bool {{ Date() > .distantPast }}\n}}\n")
                self.assertFails("app_store", "reads something at run time")

    def test_a_flag_that_is_false_however_it_is_written_is_dormant(self):
        for flag in ("static let extra = !true", "static var extra: Bool { 1 > 2 }", "static let extra = Bool(false)"):
            with self.subTest(flag=flag):
                self.write("App/Features/Flags.swift", self.FLAGS.replace("enum FeatureFlags {\n", f"enum FeatureFlags {{\n    {flag}\n"))
                self.assertFails("app_store", "FeatureFlags.extra is off in the App Store edition")

    def test_private_api_after_a_url_string_on_the_same_line_fails(self):
        self.write("App/Model/Hack.swift",
                   'func f(_ o: NSObject) { let u = "https://example.com"; _ = o.perform(NSSelectorFromString("_x")); _ = u }\n')
        self.assertFails("app_store", "App/Model/Hack.swift: looks up or swaps code by name")

    def test_every_spelling_of_a_runtime_lookup_or_method_swap_fails(self):
        for call in ('_ = o.perform(Selector(("_setHidden:")))', '_ = objc_getClass("Private")',
                     "let m = class_getClassMethod(NSObject.self, #selector(NSObject.copy))!",
                     "method_setImplementation(m, imp)", '_ = NSProtocolFromString("_UIPrivate")',
                     "_ = Selector(name)"):
            with self.subTest(call=call):
                self.write("App/Model/Hack.swift", f"func f(_ o: NSObject, _ name: String) {{\n    {call}\n}}\n")
                self.assertFails("app_store", "App/Model/Hack.swift: looks up or swaps code by name")
        self.write("App/Model/Hack.swift", "let action = #selector(NSObject.copy) // Selector(\"_x\") in a comment\n")
        self.assertPasses("app_store")

    def test_launch_arguments_read_through_a_name_or_over_several_lines_fail(self):
        for code in ('let info = ProcessInfo.processInfo\nlet on = info.arguments.contains("-unlock")\n',
                     'func on(_ p: ProcessInfo) -> Bool { p.environment["UNLOCK"] != nil }\n',
                     'let on = ProcessInfo\n    .processInfo\n    .environment["UNLOCK"] != nil\n'):
            with self.subTest(code=code):
                self.write("App/Model/Unlock.swift", code)
                self.assertFails("app_store", "App/Model/Unlock.swift: the App Store edition reads its launch arguments")
        self.write("App/Model/Unlock.swift", 'let info = ProcessInfo.processInfo\nlet low = info.isLowPowerModeEnabled\n'
                   'let v = Text("x").environment(\\.locale, .current)\n')
        self.assertPasses("app_store")

    def test_a_directive_inside_a_string_or_a_block_comment_is_text(self):
        self.write("App/Model/Note.swift", 'let note = """\n#if TESTFLIGHT_DOWNLOADS\n"""\n'
                   "func f(_ s: URLSession, _ u: URL) { s.downloadTask(with: u).resume() }\n"
                   "/*\n#endif\n*/\nlet end = 1\n")
        self.assertFails("app_store", "App/Model/Note.swift: the App Store edition compiles download code")

    def test_launch_arguments_read_by_the_app_store_edition_are_a_hidden_switch(self):
        hook = 'private static let autoAdvances = !ProcessInfo.processInfo.arguments.contains { $0.hasPrefix("-uitest") }\n'
        self.write("App/Features/Home/Hero.swift", hook)
        self.write("Packages/IPTVCore/Sources/IPTVCore/Mode.swift", 'let verbose = CommandLine.arguments.contains("-v")\n')
        self.assertFails("app_store", "App/Features/Home/Hero.swift: the App Store edition reads its launch arguments",
                         "Packages/IPTVCore/Sources/IPTVCore/Mode.swift: the App Store edition reads its launch arguments")
        self.write("App/Features/Home/Hero.swift", f"#if DEBUG\n{hook}#else\nprivate static let autoAdvances = true\n#endif\n")
        self.write("Packages/IPTVCore/Sources/IPTVCore/Mode.swift", "let verbose = Log.isVerbose\n")
        self.assertPasses("app_store")

    def test_launch_arguments_read_through_user_defaults_are_a_hidden_switch_too(self):
        # `-uitest-route home` on the command line lands in UserDefaults (its argument domain).
        hook = 'private static let route = UserDefaults.standard.string(forKey: "uitest-route")\n'
        self.write("App/Model/ScreenshotRoute.swift", hook)
        self.write("App/Model/Unlock.swift",
                   'let unlocked = UserDefaults.standard.volatileDomain(forName: UserDefaults.argumentDomain)["x"] != nil\n')
        self.assertFails("app_store", "App/Model/ScreenshotRoute.swift: the App Store edition reads its launch arguments",
                         "App/Model/Unlock.swift: the App Store edition reads its launch arguments")
        self.write("App/Model/ScreenshotRoute.swift", f"#if DEBUG\n{hook}#endif\n")
        self.write("App/Model/Unlock.swift", 'let sort = UserDefaults.standard.string(forKey: "sortOrder")\n')
        self.assertPasses("app_store")

    # Ratings (check_app_store.py, rule 10): the system's prompt only, from the rating prompt's rules, never a button.
    RATE_RULES = "extension AppModel {\n    func takeRatePrompt() -> Bool { true }\n}\n"
    RATE_ROOT = (".task(id: model.ratePromptMoment) {\n    guard model.takeRatePrompt() else { return }\n"
                 "    requestReview()\n}\n")

    def test_the_system_rating_prompt_after_its_rules_passes(self):
        self.write("App/Model/AppModel+RatePrompt.swift", self.RATE_RULES)
        self.write("App/Features/Root/RootView.swift", self.RATE_ROOT)
        self.write("android/app/src/main/kotlin/App.kt", "val ask = app.ratePrompt.take(television) { s }\nif (ask) app.reviews.request(it)\n")
        self.assertPasses("app_store")

    def test_a_rating_prompt_from_a_button_fails(self):
        self.write("App/Model/AppModel+RatePrompt.swift", self.RATE_RULES)
        self.write("App/Features/Root/RootView.swift", self.RATE_ROOT + 'Button("Rate") { requestReview() }\n')
        self.write("android/app/src/main/kotlin/Settings.kt", "Row(Modifier.clickable { manager.launchReviewFlow(activity, info) })\n")
        self.assertFails("app_store", "App/Features/Root/RootView.swift: asks for the rating prompt from a button",
                         "android/app/src/main/kotlin/Settings.kt: asks for the rating prompt from a button")

    def test_a_rating_prompt_without_its_rules_fails(self):
        self.write("App/Model/AppModel+RatePrompt.swift", self.RATE_RULES)
        self.write("App/Features/Root/RootView.swift", self.RATE_ROOT)
        self.write("App/Features/Home/HomeView.swift", ".onAppear { requestReview() }\n")
        self.write("android/app/src/main/kotlin/App.kt", "LaunchedEffect(Unit) { app.reviews.request(activity) }\n")
        self.assertFails("app_store", "App/Features/Home/HomeView.swift: asks for the rating prompt without",
                         "android/app/src/main/kotlin/App.kt: asks for Google Play's rating card without")

    def test_a_rating_prompt_left_out_of_the_app_store_edition_fails(self):
        self.write("App/Model/AppModel+RatePrompt.swift", self.RATE_RULES)
        self.write("App/Features/Root/RootView.swift", "#if TESTFLIGHT_DOWNLOADS || DEBUG\n" + self.RATE_ROOT + "#endif\n")
        self.assertFails("app_store", "must ask for the rating prompt as every edition does")

    LISTING_ID = ('enum AppStoreListing {\n    static let appID = "6822389653"\n    static var writeReviewURL: URL {\n'
                  '        URL(string: "https://apps.apple.com/app/id\\(appID)?action=write-review")!\n    }\n}\n')
    RATE_ROW = "Button {\n    openURL(AppStoreListing.writeReviewURL)\n} label: {\n    Label(\"Rate Ondo\", systemImage: \"star\")\n}\n"

    def test_the_write_a_review_row_in_every_edition_passes(self):
        self.write("App/Model/AppStoreListing.swift", self.LISTING_ID)
        self.write("App/Features/Settings/SettingsView.swift", self.RATE_ROW)
        self.assertPasses("app_store")

    def test_a_write_a_review_address_out_of_format_fails(self):
        self.write("App/Features/Settings/SettingsView.swift", self.RATE_ROW)
        for wrong, message in ((self.LISTING_ID.replace("6822389653", "com.markedoe.ondo"), "must be the app's numeric App Store ID"),
                               (self.LISTING_ID.replace("?action=write-review", ""), "AppStoreListing.writeReviewURL must be")):
            with self.subTest(message=message):
                self.write("App/Model/AppStoreListing.swift", wrong)
                self.assertFails("app_store", message)

    def test_a_write_a_review_row_left_out_of_the_app_store_edition_fails(self):
        self.write("App/Model/AppStoreListing.swift", self.LISTING_ID)
        self.write("App/Features/Settings/SettingsView.swift", "#if TESTFLIGHT_DOWNLOADS || DEBUG\n" + self.RATE_ROW + "#endif\n")
        self.assertFails("app_store", "must open the write-a-review page (Rate Ondo)")

    def test_a_custom_rating_prompt_fails(self):
        self.write("App/Features/Root/Ask.swift", "let ask = SKStoreReviewController.self\n")
        self.write("android/app/src/main/res/values/strings.xml", '<string name="ask">Do you like Ondo?</string>\n')
        self.write("android/app/src/main/res/values-fr/strings.xml", '<string name="ask">Vous aimez Ondo ?</string>\n')
        self.write("App/Resources/Notes.xcstrings", '"Enjoying the film? Ondo keeps your place."\n')
        self.assertFails("app_store", "App/Features/Root/Ask.swift: uses SKStoreReviewController",
                         "android/app/src/main/res/values/strings.xml:1 asks the viewer's opinion",
                         "android/app/src/main/res/values-fr/strings.xml:1 asks the viewer's opinion")
        self.assertNotIn("Notes.xcstrings", run("app_store", self.root)[1])

    def test_a_private_api_fails(self):
        self.write("Packages/IPTVCore/Sources/IPTVCore/Hack.swift", "let selector = NSSelectorFromString(\"_hidden\")\n")
        self.assertFails("app_store", "Packages/IPTVCore/Sources/IPTVCore/Hack.swift: looks up or swaps code by name")

    def test_the_testflight_condition_must_not_be_a_build_setting(self):
        self.project("    SWIFT_ACTIVE_COMPILATION_CONDITIONS: TESTFLIGHT_DOWNLOADS\n")
        self.assertFails("app_store", "project.yml: TESTFLIGHT_DOWNLOADS")

    # Live diagnostics (check_app_store.py, rule 11): the TestFlight edition only.
    def test_live_diagnostics_in_the_testflight_edition_only_passes(self):
        self.write("App/Diagnostics/LiveDiagnostics.swift",
                   "#if TESTFLIGHT_DOWNLOADS || DEBUG\nfinal class LiveDiagnostics { let key = \"OndoDiagnosticsRelay\" }\n#endif\n")
        self.write("App/Player/Player.swift", "// Live diagnostics\n#if TESTFLIGHT_DOWNLOADS || DEBUG\ndiagnostics?.failed(error)\n#endif\n"
                   "let report = AppModel.dataReport(); diagnosticsOfTheFile()\n")
        self.assertPasses("app_store")

    def test_live_diagnostics_in_the_app_store_edition_fails(self):
        leaks = ["let live = LiveDiagnostics.shared", "content.liveDiagnosticsMark()", "diagnostics?.failed(error)",
                 "diagnostics()?.source(event)", "attachDiagnostics()", "DiagnosticsSection()", "let client: RelayClient",
                 'Text("Live diagnostics")', 'Text("Diagnostics on")', 'Label("Diagnostics", systemImage: "star")',
                 'let address = info["OndoDiagnosticsRelay"]', 'let header = "X-Ondo-Diag-Token"', "func send(_ event: DiagEvent) {}",
                 'Button("Report a playback problem") {}', "let kept = PlaybackRecord()", 'event("viewer.report")']
        for leak in leaks:
            for guard in ("", "#if os(iOS)\n", "#if !DEBUG\n"):
                with self.subTest(leak=leak, guard=guard):
                    self.write("App/Player/Leak.swift", guard + leak + "\n" + ("#endif\n" if guard else ""))
                    self.assertFails("app_store", "App/Player/Leak.swift: the App Store edition compiles Live diagnostics")

    def test_a_file_of_app_diagnostics_outside_the_condition_fails(self):
        self.write("App/Diagnostics/Helper.swift", "struct Helper {}\n")
        self.assertFails("app_store", "App/Diagnostics/Helper.swift: the App Store edition compiles a file of Live diagnostics")

    def test_the_relay_must_not_be_in_the_shared_info_plist(self):
        self.project("        OndoDiagnosticsRelay: $(ONDO_DIAGNOSTICS_RELAY)\n")
        self.assertFails("app_store", "project.yml: the relay of Live diagnostics")

    def test_a_relays_address_in_the_repository_fails_without_repeating_it(self):
        self.write("AppTests/RelayTests.swift", 'let relay = "https://some-relay.someone.workers' + '.dev"\n')
        self.assertFails("app_store", "AppTests/RelayTests.swift holds a relay's address")
        self.assertNotIn("some-relay", run("app_store", self.root)[1])

    def test_the_texts_of_live_diagnostics_stay_out_of_the_app_store_edition(self):
        self.write("App/Resources/Diagnostics.xcstrings", '{"sourceLanguage": "en", "strings": {"Live diagnostics": {}}, "version": "1.0"}')
        self.assertFails("app_store", "project.yml: a Release build must leave out the texts of Live diagnostics")
        excluded = "      configs:\n        Release:\n          EXCLUDED_SOURCE_FILE_NAMES: Diagnostics.xcstrings\n"
        self.project(excluded)
        self.assertPasses("app_store")
        self.project(excluded + "          INCLUDED_SOURCE_FILE_NAMES: Diagnostics.xcstrings\n")
        self.assertFails("app_store", "INCLUDED_SOURCE_FILE_NAMES takes the texts of Live diagnostics into the build")
        self.project(excluded)
        self.write("fastlane/Fastfile", self.RELAY_FASTFILE + '  args << "INCLUDED_SOURCE_FILE_NAMES=Diagnostics.xcstrings"\n')
        self.assertFails("app_store", "INCLUDED_SOURCE_FILE_NAMES takes the texts of Live diagnostics into the build")
        self.write("fastlane/Fastfile", self.RELAY_FASTFILE + '  args << "INCLUDED_SOURCE_FILE_NAMES=Diagnostics.xcstrings" if testflight_edition?\n')
        self.assertPasses("app_store")
        self.write("App/Resources/Localizable.xcstrings", '{"sourceLanguage": "en", "strings": {"Diagnostics on": {}}, "version": "1.0"}')
        self.assertFails("app_store", "Localizable.xcstrings: 'Diagnostics on' is a text of Live diagnostics")

    def test_the_screenshots_catalogue_stays_out_of_release_builds(self):
        folder = "      - path: fixtures/showcase\n        type: folder\n"
        self.project(folder)
        self.assertFails("app_store", "project.yml: a Release build must leave out the screenshots' catalogue")
        self.project(folder + "      configs:\n        Release:\n          EXCLUDED_SOURCE_FILE_NAMES: Diagnostics.xcstrings showcase\n")
        self.assertPasses("app_store")

    RELAY_FASTFILE = (
        "  args << \"'SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) TESTFLIGHT_DOWNLOADS'\" if testflight_edition?\n\n"
        "def testflight_edition?\n  ENV[\"EDITION\"] == \"testflight\"\nend\n\n"
        "def diagnostics_relay\n  address = ENV[\"ONDO_DIAGNOSTICS_RELAY\"].to_s if testflight_edition?\nend\n\n"
        "def with_diagnostics_relay\n  write_diagnostics_relay(diagnostics_relay)\n  yield\nensure\n  write_diagnostics_relay(nil)\nend\n\n"
        "  lane :beta do\n    with_diagnostics_relay do\n      build_app(\n        scheme: SCHEME\n      )\n    end\n  end\n")

    def test_the_fastfile_keeps_the_relay_to_the_testflight_edition(self):
        self.write("fastlane/Fastfile", self.RELAY_FASTFILE)
        self.assertPasses("app_store")
        for old, new, problem in (
                (".to_s if testflight_edition?", ".to_s", 'ONDO_DIAGNOSTICS_RELAY must be read only when EDITION is "testflight"'),
                ("ensure\n  write_diagnostics_relay(nil)\n", "", "must take the relay's key out after each build"),
                ("    with_diagnostics_relay do\n", "    if true\n", "must run in with_diagnostics_relay")):
            with self.subTest(problem=problem):
                self.assertIn(old, self.RELAY_FASTFILE)
                self.write("fastlane/Fastfile", self.RELAY_FASTFILE.replace(old, new))
                self.assertFails("app_store", problem)

    def test_the_workflows_keep_the_relay_to_the_testflight_edition(self):
        release = "      EDITION: ${{ github.event.inputs.edition || 'app-store' }}\n"
        gated = "          ONDO_DIAGNOSTICS_RELAY: ${{ env.EDITION == 'testflight' && secrets.ONDO_DIAGNOSTICS_RELAY || '' }}\n"
        open_to_all = "          ONDO_DIAGNOSTICS_RELAY: ${{ secrets.ONDO_DIAGNOSTICS_RELAY }}\n"
        self.write(".github/workflows/release.yml", release + gated)
        self.assertPasses("app_store")
        self.write(".github/workflows/release.yml", release + open_to_all)
        self.assertFails("app_store", ".github/workflows/release.yml:2 gives the relay of Live diagnostics")
        self.write(".github/workflows/release.yml", release)
        self.write(".github/workflows/ci.yml", gated)
        self.assertFails("app_store", ".github/workflows/ci.yml:1 gives the relay of Live diagnostics")

    def test_the_android_relay_goes_to_internal_testing_only(self):
        android = (REPOSITORY / ".github/workflows/release-android.yml").read_text(encoding="utf-8")
        self.write(".github/workflows/release-android.yml", android)
        self.assertPasses("app_store")
        for old, new in (("env.DIAGNOSTICS == 'true' && secrets.", "secrets."), (" && github.event.inputs.track == 'internal'", ""),
                         ("internal' && github.ref_type == 'branch'", "internal'")):
            with self.subTest(old):
                self.assertIn(old, android)
                self.write(".github/workflows/release-android.yml", android.replace(old, new))
                self.assertFails("app_store", "goes only to a branch's build for internal testing")
        self.write(".github/workflows/release-android.yml", android)
        self.write(".github/workflows/deliver.yml", "  run: gh workflow run release-android.yml -f track=alpha -f diagnostics=true\n")
        self.assertFails("app_store", "deliver.yml asks for an Android build with Live diagnostics")

    def test_a_tag_must_build_the_app_store_edition(self):
        self.write(".github/workflows/release.yml", "      EDITION: ${{ github.event.inputs.edition || 'testflight' }}\n")
        self.assertFails("app_store", "a tag must build the App Store edition")

    # The external testers' path (check_app_store.py, rule 9): the App Store edition only, through Beta App Review.
    EXTERNAL_FASTFILE = (
        "  args << \"'SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) TESTFLIGHT_DOWNLOADS'\" if testflight_edition?\n\n"
        "def testflight_edition?\n  ENV[\"EDITION\"] == \"testflight\"\nend\n\n"
        "def app_store_edition?\n  ENV[\"EDITION\"] == \"app-store\"\nend\n\n"
        "def upload_build(platform)\n  upload_to_testflight(\n    api_key: api_key,\n    skip_submission: true\n  )\nend\n\n"
        "def external_groups(app)\n  external = app.get_beta_groups.reject(&:is_internal_group)\n"
        "  Spaceship::ConnectAPI.test_flight_request_client.post(\"v1/betaGroups\", new_external_group_body(app.id)) if external.empty?\n"
        "  UI.user_error!(\"An internal group was selected for external testers\") if external.any?(&:is_internal_group)\n"
        "  external\nend\n\n"
        "def beta_review_slot_free?(app, platform, version, number)\n  waiting.each do |build|\n"
        "    UI.user_error!(\"attached\") if app_store_version_build?(build)\n    build.expire!\n  end\nend\n\n"
        "def fill_what_to_test(platform, number)\n"
        "  existing = build.get_beta_build_localizations\n"
        "  Spaceship::ConnectAPI.patch_beta_build_localizations(localization_id: id, attributes: attributes)\n"
        "  Spaceship::ConnectAPI.post_beta_build_localizations(build_id: build.id, attributes: attributes)\n"
        "  text.gsub(\"<\", \"\")\nend\n\n"
        "def distribute_to_external_testers(platform)\n"
        "  UI.user_error!(\"Only the App Store edition\") unless app_store_edition?\n"
        "  UI.user_error!(\"Never a tag's build\") if ENV[\"GITHUB_REF_TYPE\"] == \"tag\"\n"
        "  groups = external_groups(app)\n"
        "  upload_to_testflight(\n    distribute_only: true,\n    distribute_external: true,\n"
        "    groups: groups.map(&:id),\n    submit_beta_review: true\n  )\nend\n\n"
        "platform :ios do\n  lane :external_testers do\n    distribute_to_external_testers(\"ios\")\n  end\nend\n")
    EXTERNAL_RELEASE = (
        "      EDITION: ${{ github.event.inputs.edition || 'app-store' }}\n"
        "    outputs:\n      ios_app_store_build: ${{ steps.ios_app_store.outputs.build }}\n"
        "      mac_app_store_build: ${{ steps.mac_app_store.outputs.build }}\n    steps:\n"
        "      - name: iOS App Store edition\n        id: ios_app_store\n        env:\n          EDITION: app-store\n"
        "        run: bundle exec fastlane ios beta\n"
        "      - name: iOS → TestFlight\n        id: ios\n        run: bundle exec fastlane ios beta\n"
        "      - name: macOS App Store edition\n        id: mac_app_store\n        env:\n          EDITION: app-store\n"
        "        run: bundle exec fastlane mac beta\n"
        "  external:\n    env:\n      IOS_BUILD: ${{ needs.deliver.outputs.ios_app_store_build }}\n"
        "      MAC_BUILD: ${{ needs.deliver.outputs.mac_app_store_build }}\n    steps:\n"
        "      - name: Start the external testers distribution\n"
        "        run: gh workflow run testflight-external.yml --ref main -f ios_build=\"$IOS_BUILD\" -f mac_build=\"$MAC_BUILD\"\n")
    EXTERNAL_WORKFLOW = (
        "name: TestFlight external\non:\n  workflow_dispatch:\n    inputs:\n      ios_build:\n        type: string\n"
        "concurrency:\n  group: testflight-external\npermissions:\n  contents: read\njobs:\n  external:\n"
        "    if: ${{ github.actor == 'github-actions[bot]' && github.ref == 'refs/heads/main' }}\n    steps:\n"
        "      - name: iOS → external testers\n        env:\n          EDITION: app-store\n"
        "          BUILD_NUMBER: ${{ inputs.ios_build }}\n"
        "        run: bundle exec fastlane ios external_testers\n"
        "      - name: macOS → external testers\n        env:\n          EDITION: app-store\n"
        "          BUILD_NUMBER: ${{ inputs.mac_build }}\n"
        "        run: bundle exec fastlane mac external_testers\n")

    def external_path(self, fastfile: str = EXTERNAL_FASTFILE, release: str = EXTERNAL_RELEASE,
                      workflow: str = EXTERNAL_WORKFLOW) -> None:
        self.write("fastlane/Fastfile", fastfile)
        self.write(".github/workflows/release.yml", release)
        self.write(".github/workflows/testflight-external.yml", workflow)

    def test_external_testers_with_the_app_store_edition_pass(self):
        self.external_path()
        self.assertPasses("app_store")

    def test_the_testflight_upload_never_distributes_externally(self):
        self.external_path(self.EXTERNAL_FASTFILE.replace("    skip_submission: true\n",
                                                          "    skip_submission: false,\n    distribute_external: true,\n"
                                                          "    groups: [\"External testers\"]\n"))
        self.assertFails("app_store", "outside distribute_to_external_testers", "must keep skip_submission: true")

    def test_beta_review_outside_the_guarded_function_fails(self):
        for extra in ("  upload_to_testflight(submit_beta_review: true)\n",
                      "  testflight(:distribute_external => true, :groups => [\"External testers\"])\n",
                      "  build.expire!\n"):
            with self.subTest(extra=extra):
                self.external_path(self.EXTERNAL_FASTFILE + "\nlane :anything do\n" + extra + "end\n")
                self.assertFails("app_store", "gives a build to external testers or Beta App Review outside")

    def test_ios_builds_on_apple_silicon_macs_are_only_ever_turned_off(self):
        patch = "  Spaceship::ConnectAPI.patch_group(group_id: id, attributes: { iosBuildsAvailableForAppleSiliconMac: %s })\n"
        self.external_path(self.EXTERNAL_FASTFILE + "\ndef keep_ios_builds_off_macs(app)\n" + patch % "false" + "end\n")
        self.assertPasses("app_store")
        for value in ("true", "value", "!value"):
            with self.subTest(value=value):
                self.external_path(self.EXTERNAL_FASTFILE + "\ndef keep_ios_builds_off_macs(app)\n" + patch % value + "end\n")
                self.assertFails("app_store", "sets iosBuildsAvailableForAppleSiliconMac to")

    def test_a_line_starting_with_end_does_not_end_a_function(self):
        # `end_time = …` at column 0 inside a function must not end it: the lines after it stay checked as its own.
        self.external_path(self.EXTERNAL_FASTFILE.replace(
            "def fill_what_to_test(platform, number)\n", "def fill_what_to_test(platform, number)\nend_time = Time.now\n").replace(
            "  text.gsub(\"<\", \"\")\nend\n", "  text.gsub(\"<\", \"\")\n  build.expire!\nend\n"))
        self.assertFails("app_store", "fill_what_to_test runs on the TestFlight edition too")

    def test_the_edition_and_the_build_never_change_at_run_time(self):
        for line in ('  ENV["EDITION"] = "app-store"\n', "  ENV['BUILD_NUMBER'] = latest\n", '  ENV.store("EDITION", "app-store")\n',
                     '  ENV["EDITION"] ||= "app-store"\n'):
            with self.subTest(line=line):
                self.external_path(self.EXTERNAL_FASTFILE.replace("platform :ios do\n", "platform :ios do\n" + line))
                self.assertFails("app_store", "changes EDITION or the build number at run time")

    def test_the_external_distribution_must_refuse_the_testflight_edition(self):
        for fastfile in (self.EXTERNAL_FASTFILE.replace("  UI.user_error!(\"Only the App Store edition\") unless app_store_edition?\n", ""),
                         self.EXTERNAL_FASTFILE.replace("unless app_store_edition?", "if testflight_edition? && false"),
                         self.EXTERNAL_FASTFILE.replace('ENV["EDITION"] == "app-store"', 'ENV["EDITION"] != "app-store"')):
            with self.subTest(fastfile=fastfile[-400:]):
                self.external_path(fastfile)
                code, output = run("app_store", self.root)
                self.assertEqual(code, 1, output)
                self.assertTrue("must first refuse any edition but the App Store one" in output
                                or "app_store_edition? must be" in output, output)

    def test_the_build_goes_to_every_external_group_by_id(self):
        for fastfile in (self.EXTERNAL_FASTFILE.replace("    groups: groups.map(&:id),\n", "    groups: [\"External testers\"],\n"),
                         self.EXTERNAL_FASTFILE.replace("    groups: groups.map(&:id),\n", "    groups: app.get_beta_groups.map(&:id),\n"),
                         self.EXTERNAL_FASTFILE.replace("  groups = external_groups(app)\n", "  groups = app.get_beta_groups\n")):
            with self.subTest(fastfile=fastfile[-300:]):
                self.external_path(fastfile)
                self.assertFails("app_store", "must send the build to the app's external groups by id")

    def test_the_group_is_never_created_with_spaceships_create_beta_group(self):
        self.external_path(self.EXTERNAL_FASTFILE.replace(
            "Spaceship::ConnectAPI.test_flight_request_client.post(\"v1/betaGroups\", new_external_group_body(app.id))",
            "app.create_beta_group(group_name: EXTERNAL_GROUP, is_internal_group: false)"))
        self.assertFails("app_store", "create_beta_group sends publicLinkLimit")

    def test_an_internal_group_never_gets_the_external_build(self):
        for fastfile in (self.EXTERNAL_FASTFILE.replace(".reject(&:is_internal_group)", ""),
                         self.EXTERNAL_FASTFILE.replace(
                             "  UI.user_error!(\"An internal group was selected for external testers\") if external.any?(&:is_internal_group)\n", "")):
            with self.subTest(fastfile=fastfile[-300:]):
                self.external_path(fastfile)
                self.assertFails("app_store", "external_groups must leave the internal groups out")

    def test_a_tags_build_never_goes_to_external_testers(self):
        self.external_path(self.EXTERNAL_FASTFILE.replace(
            "  UI.user_error!(\"Never a tag's build\") if ENV[\"GITHUB_REF_TYPE\"] == \"tag\"\n", ""))
        self.assertFails("app_store", "must refuse a tag's build")

    def test_a_build_an_app_store_version_uses_is_never_expired(self):
        self.external_path(self.EXTERNAL_FASTFILE.replace(
            "    UI.user_error!(\"attached\") if app_store_version_build?(build)\n", ""))
        self.assertFails("app_store", "must check app_store_version_build? before it expires a build")

    def test_the_external_distribution_never_builds(self):
        self.external_path(self.EXTERNAL_FASTFILE.replace("    distribute_only: true,\n", ""))
        self.assertFails("app_store", "distribute_only: true")

    def test_an_external_step_without_the_app_store_edition_fails(self):
        for workflow in (self.EXTERNAL_WORKFLOW.replace("          EDITION: app-store\n          BUILD_NUMBER: ${{ inputs.ios",
                                                        "          BUILD_NUMBER: ${{ inputs.ios"),
                         self.EXTERNAL_WORKFLOW.replace("          EDITION: app-store\n          BUILD_NUMBER: ${{ inputs.mac",
                                                        "          EDITION: testflight\n          BUILD_NUMBER: ${{ inputs.mac")):
            with self.subTest(workflow=workflow):
                self.external_path(workflow=workflow)
                self.assertFails("app_store", "sends a build to external testers without EDITION: app-store")

    def test_a_script_never_sets_the_edition_or_the_build_itself(self):
        for run_line in ("EDITION=testflight bundle exec fastlane ios external_testers",
                         "BUILD_NUMBER=12 bundle exec fastlane ios external_testers",
                         "export EDITION=testflight; bundle exec fastlane ios external_testers",
                         "echo \"BUILD_NUMBER=12\" >> \"$GITHUB_ENV\""):
            with self.subTest(run_line=run_line):
                self.external_path(workflow=self.EXTERNAL_WORKFLOW.replace(
                    "        run: bundle exec fastlane ios external_testers\n", f"        run: {run_line}\n"))
                self.assertFails("app_store", "sets EDITION or a build number in its script")

    def test_external_testers_never_get_the_testflight_edition_build(self):
        self.external_path(workflow=self.EXTERNAL_WORKFLOW.replace(
            "BUILD_NUMBER: ${{ inputs.ios_build }}", "BUILD_NUMBER: ${{ inputs.latest_build }}"))
        self.assertFails("app_store", "must take BUILD_NUMBER from the App Store edition build")
        self.external_path(release=self.EXTERNAL_RELEASE.replace(
            "ios_app_store_build: ${{ steps.ios_app_store.outputs.build }}", "ios_app_store_build: ${{ steps.ios.outputs.build }}"))
        self.assertFails("app_store", "only release.yml starts .github/workflows/testflight-external.yml")
        self.external_path(release=self.EXTERNAL_RELEASE.replace('-f ios_build="$IOS_BUILD"', '-f ios_build="$LATEST"'))
        self.assertFails("app_store", "only release.yml starts .github/workflows/testflight-external.yml")

    def test_only_the_external_workflow_sends_to_external_testers(self):
        self.external_path(release=self.EXTERNAL_RELEASE + (
            "      - name: iOS → external testers\n        env:\n          EDITION: app-store\n"
            "          BUILD_NUMBER: ${{ inputs.ios_build }}\n        run: bundle exec fastlane ios external_testers\n"))
        self.assertFails("app_store", "only .github/workflows/testflight-external.yml does")
        self.external_path()
        self.write(".github/workflows/other.yml", "      - run: gh workflow run testflight-external.yml -f ios_build=12\n")
        self.assertFails("app_store", ".github/workflows/other.yml: only release.yml starts")

    def test_the_external_workflow_starts_only_from_release(self):
        self.external_path(workflow=self.EXTERNAL_WORKFLOW.replace("on:\n  workflow_dispatch:\n", "on:\n  push:\n  workflow_dispatch:\n"))
        self.assertFails("app_store", "must start only by workflow_dispatch from release.yml")
        self.external_path(workflow=self.EXTERNAL_WORKFLOW.replace("github.actor == 'github-actions[bot]' && ", ""))
        self.assertFails("app_store", "its job must run only when release.yml started it")

    def test_the_external_build_must_be_the_app_store_edition(self):
        self.external_path(release=self.EXTERNAL_RELEASE.replace(
            "        id: mac_app_store\n        env:\n          EDITION: app-store\n",
            "        id: mac_app_store\n        env:\n          EDITION: testflight\n"))
        self.assertFails("app_store", "step mac_app_store builds what external testers get")
        self.external_path(release=self.EXTERNAL_RELEASE.replace(
            "        run: bundle exec fastlane ios beta\n      - name: iOS → TestFlight",
            "        run: bundle exec fastlane ios beta --env x\n      - name: iOS → TestFlight"))
        self.assertFails("app_store", "step ios_app_store builds what external testers get")

    def test_what_to_test_on_every_build_only_sets_the_build_localizations(self):
        for extra in ("  Spaceship::ConnectAPI.patch_beta_app_localizations(localization_id: id, attributes: a)\n",
                      "  build.post_beta_app_review_submission\n", "  build.expire!\n", "  build.add_beta_groups(beta_groups: g)\n",
                      "  Spaceship::ConnectAPI.patch_build_beta_details(build_beta_details_id: id, attributes: a)\n",
                      "  upload_to_testflight(distribute_only: true)\n", "  deliver(submit_for_review: true)\n"):
            with self.subTest(extra=extra):
                self.external_path(self.EXTERNAL_FASTFILE.replace("  text.gsub(\"<\", \"\")\nend\n", "  text.gsub(\"<\", \"\")\n" + extra + "end\n"))
                self.assertFails("app_store", "fill_what_to_test runs on the TestFlight edition too")

    def test_a_workflow_never_runs_pilot_itself(self):
        self.external_path()
        self.write(".github/workflows/other.yml", "      - run: bundle exec fastlane pilot distribute --distribute_external\n")
        self.assertFails("app_store", ".github/workflows/other.yml: runs pilot or upload_to_testflight directly")

    def test_the_listing_follows_app_review_rules(self):
        self.write("fastlane/metadata/en-US/description.txt", "Also on Android.\nDownload movies to watch offline.\n")
        self.write("fastlane/metadata/fr-FR/promotional_text.txt", "Bientôt : la version bêta.\n")
        self.write("fastlane/metadata/fr-FR/name.txt", "Ondo – le lecteur de films, séries et TV\n")
        self.assertFails("app_store", "names another platform", "mentions downloads", "promises a feature to come",
                         "has test words", "fr-FR/name.txt has 40 characters")

    def test_the_listing_follows_the_rules_in_every_language(self):
        for text, reason in (("Lector IPTV gratis.", "calls the app or what it plays free"),
                             ("免费 IPTV 播放器", "calls the app or what it plays free"),
                             ("मुफ़्त IPTV प्लेयर", "calls the app or what it plays free"),
                             ("مشغل IPTV مجاني", "calls the app or what it plays free"),
                             ("Versão de teste do player.", "has test words"),
                             ("Próximamente en tu televisor.", "promises a feature to come"),
                             ("下载电影离线观看", "mentions downloads")):
            with self.subTest(text):
                self.write("fastlane/metadata/es-ES/description.txt", text + "\n")
                for name, other in self.LISTING.items():
                    if name != "description.txt":
                        self.write(f"fastlane/metadata/es-ES/{name}", other + "\n")
                self.assertFails("app_store", f"es-ES/description.txt:1 {reason}")

    TIPS = ("import StoreKit\n\nenum Tip: String, CaseIterable {\n    case small, large\n\n"
            "    var productID: String { \"com.markedoe.ondo.tip.\\(rawValue)\" }\n}\n")
    TIPS_NOTES = "Tips: In-App Purchase com.markedoe.ondo.tip.small and com.markedoe.ondo.tip.large; a tip unlocks nothing.\n"

    def sell_tips(self, guard: str = "") -> None:
        """The tips as the app has them: their model and their section of Settings, under `guard` if given."""
        wrap = (lambda code: f"{guard}\n{code}#endif\n") if guard else (lambda code: code)
        self.write("App/Model/Tips.swift", wrap(self.TIPS))
        self.write("App/Features/Settings/SettingsView.swift", "Form {\n" + wrap("    TipsSection(tips: model.tips)\n") + "}\n")
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES + self.TIPS_NOTES)

    def test_in_app_purchases_must_be_explained_in_the_review_notes(self):
        self.sell_tips()
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES)
        self.assertFails("app_store", "the review notes do not explain In-App Purchase",
                         "the review notes do not explain com.markedoe.ondo.tip.large", "do not explain unlocks nothing")
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES + self.TIPS_NOTES)
        self.assertPasses("app_store")

    def test_review_notes_saying_there_is_no_in_app_purchase_fail(self):
        self.sell_tips()
        self.write("fastlane/metadata/review_information/notes.txt",
                   self.NOTES + "No sign-in, no account and no in-app purchase.\n" + self.TIPS_NOTES)
        self.assertFails("app_store", "notes.txt says there is no in-app purchase")

    def test_tips_left_out_of_the_app_store_edition_fail(self):
        # The tips are in every edition: a guard that keeps them for the TestFlight edition is an edition difference.
        for guard in ("#if TESTFLIGHT_DOWNLOADS || DEBUG", "#if TESTFLIGHT_DOWNLOADS", "#if DEBUG"):
            with self.subTest(guard):
                self.sell_tips(guard)
                self.assertFails("app_store", "App/Model/Tips.swift: the App Store edition must sell the tips too",
                                 "the App Store edition's Settings must show the tips")
        self.sell_tips()
        self.assertPasses("app_store")

    def test_tips_in_the_listing_are_in_every_language_or_none(self):
        self.sell_tips()
        self.write("fastlane/metadata/en-US/release_notes.txt", "• Leave a tip (Settings): optional, unlocks nothing.\n")
        self.assertFails("app_store", "fastlane/metadata/*/release_notes.txt: the tips are offered in en-US but not in fr-FR")
        self.write("fastlane/metadata/fr-FR/release_notes.txt", "• Laisser un pourboire (Réglages) : facultatif.\n")
        self.assertPasses("app_store")

    def test_todo_in_a_sentence_is_not_a_placeholder(self):
        self.write("fastlane/metadata/fr-FR/description.txt", "Rápido em todo lugar: todo el catálogo.\n")
        self.assertPasses("app_store")

    def test_the_google_play_listing_is_checked_in_every_language(self):
        for name, text in {"title.txt": "Ondo – IPTV Player", "short_description.txt": "Your provider's TV.",
                           "full_description.txt": "Ondo is a player only.", "changelogs/default.txt": "Faster."}.items():
            self.write(f"fastlane/metadata-android/en-US/{name}", text + "\n")
        self.assertPasses("app_store")
        self.write("fastlane/metadata-android/pt-BR/title.txt", "Ondo – Player IPTV grátis para iPhone\n")
        self.write("fastlane/metadata-android/pt-BR/short_description.txt", "x" * 81 + "\n")
        self.write("fastlane/metadata-android/pt-BR/full_description.txt", "Ondo.\n")
        self.assertFails("app_store", "pt-BR/title.txt:1 calls the app or what it plays free", "pt-BR/title.txt:1 names another platform",
                         "pt-BR/short_description.txt has 81 characters, Google Play takes 80",
                         "pt-BR/changelogs/default.txt is missing")

    def test_no_edition_has_a_beta_badge(self):
        self.write("App/Features/Badge.swift", "#if TESTFLIGHT_DOWNLOADS\nlet badge = Text(\"Beta\")\n#endif\n")
        self.assertFails("app_store", "App/Features/Badge.swift:2 says or shows a beta")

    def test_a_beta_word_in_any_language_or_in_android_code_fails(self):
        self.write("android/app/src/main/res/values-fr/strings.xml", '<string name="x">Bêta</string>\n')
        self.write("android/app/src/main/kotlin/Home.kt", "val on = BuildConfig.BETA\n")
        self.assertFails("app_store", "values-fr/strings.xml:1 says or shows a beta", "Home.kt:1 says or shows a beta")

    def test_words_that_only_contain_beta_pass(self):
        self.write("App/Features/Badge.swift", 'let alphabet = "betamax"\nlet list = "alphabetical"\n')
        self.assertPasses("app_store")

    def test_the_app_store_edition_never_speaks_of_downloads(self):
        self.write("App/Player/Cast.swift", "#if TESTFLIGHT_DOWNLOADS || DEBUG\nlet tab = Text(\"Downloads\")\n#endif\n"
                   "let message = String(localized: \"Downloaded files can't be sent to a Chromecast.\")\n")
        self.assertFails("app_store", "App/Player/Cast.swift: the App Store edition speaks of downloads")
        for text in ("Downloads", "Delete Download", "12 MB downloaded", "Resume the download.", "Watch offline"):
            with self.subTest(text):
                self.write("App/Player/Cast.swift", f"let label = Text(\"{text}\")\n")
                self.assertFails("app_store", "App/Player/Cast.swift: the App Store edition speaks of downloads")

    def test_fetching_a_playlist_is_not_the_download_feature(self):
        self.write("App/Model/Loading.swift", "#if TESTFLIGHT_DOWNLOADS || DEBUG\nlet title = Text(\"Download Details\")\n"
                   "#endif\nlet phase = String(localized: \"Downloading playlist…\")\n"
                   "let awards = Text(\"Once a week, Ondo downloads the latest awards.\")\n"
                   "let limit = Text(\"Without signing in, 5 downloads a day.\")\n"
                   "let count = Label(\"\\(downloads)\", systemImage: \"arrow.down.circle\")\n"
                   "let offline = Text(\"It may be offline.\")\n")
        self.assertPasses("app_store")

    def test_the_site_pages_the_listing_opens_have_no_test_words(self):
        self.write("site/index.html", "<h1>Ondo</h1>\n<p><b>Beta</b>: still changing.</p>\n")
        self.write("site/notes.html", "<p>Beta builds on TestFlight.</p>\n")
        self.assertFails("app_store", "site/index.html:2 has test words")
        code, output = run("app_store", self.root)
        self.assertIn("site/notes.html:1 says or shows a beta", output, "no page of the site may talk of a beta")

    def test_the_copyright_must_be_this_years(self):
        self.write("fastlane/metadata/copyright.txt", f"© {self.YEAR - 1} example\n")
        self.assertFails("app_store", "copyright.txt must name this year", "NSHumanReadableCopyright")

    def test_the_copyright_year_is_the_one_written_first_or_a_range_that_holds_it(self):
        def copyright(text):
            self.write("fastlane/metadata/copyright.txt", text + "\n")
            self.write("project.yml", (self.root / "project.yml").read_text(encoding="utf-8").replace(
                self.shown, text))
            self.shown = text
        self.shown = f"© {self.YEAR} example"
        for text in (f"© {self.YEAR - 7} example (updated {self.YEAR})", f"© {self.YEAR - 2}–{self.YEAR - 1} example",
                     f"© {self.YEAR + 1} example"):
            with self.subTest(text=text):
                copyright(text)
                self.assertFails("app_store", "copyright.txt must name this year")
        for text in (f"© {self.YEAR - 1}–{self.YEAR} example", f"© {self.YEAR}–{self.YEAR + 1} example"):
            with self.subTest(text=text):
                copyright(text)
                self.assertPasses("app_store")

    def test_every_permission_and_entitlement_is_explained_to_the_reviewer(self):
        self.project("        NSCameraUsageDescription: Scans codes.\n")
        self.write("App/Resources/Ondo-macOS.entitlements", plistlib.dumps({
            "com.apple.security.app-sandbox": True, "com.apple.security.network.client": True,
            "com.apple.security.network.server": True}))
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES.replace("Notifications. ", ""))
        self.assertFails("app_store", "do not explain NSCameraUsageDescription",
                         "do not explain com.apple.security.network.server", "do not explain Notifications")

    def test_a_browsed_bonjour_service_is_declared_explained_and_given_as_a_reason(self):
        self.write("Packages/IPTVCore/Sources/IPTVCore/Sync/SyncNetwork.swift",
                   'public static let serviceType = "_ondo._tcp"\n// "_other._tcp" in a comment is not browsed\n')
        self.assertFails("app_store", "project.yml: NSBonjourServices lacks _ondo._tcp",
                         "do not explain the Bonjour service _ondo._tcp",
                         "NSLocalNetworkUsageDescription must say that Ondo looks for its other devices to sync")
        code, output = run("app_store", self.root)
        self.assertNotIn("_other._tcp", output)
        self.project("        NSBonjourServices:\n          - _googlecast._tcp\n          - _ondo._tcp\n")
        project = (self.root / "project.yml").read_text(encoding="utf-8")
        self.write("project.yml", project.replace("Ondo looks for TVs.", "Ondo looks for TVs, and for Ondo on your devices to sync."))
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES + "Sync browses _ondo._tcp.\n")
        self.assertPasses("app_store")

    def test_the_mac_edition_never_listens_for_connections(self):
        self.write("App/Player/RemuxServer.swift", "import Network\n#if os(iOS)\nlet listener = try NWListener(using: .tcp)\n#endif\n")
        self.assertPasses("app_store")
        self.write("App/Model/LocalSync.swift", "#if !os(iOS)\nlet listener = try NWListener(using: .tcp)\n#endif\n")
        self.assertFails("app_store", "App/Model/LocalSync.swift: the Mac App Store edition would listen for connections")

    def test_background_modes_written_as_a_block_list_are_explained_too(self):
        self.project(modes="\n          - audio\n          - fetch")
        self.assertFails("app_store", "do not explain UIBackgroundModes fetch")
        code, output = run("app_store", self.root)
        self.assertNotIn("UIBackgroundModes audio", output, "audio is in the review notes")
        self.project(modes="\n          - audio\n        UILaunchScreen:\n          - fetch")
        self.assertPasses("app_store")

    def test_the_review_notes_do_not_describe_what_the_edition_lacks(self):
        self.write("fastlane/metadata/review_information/notes.txt", self.NOTES + "Downloads are in the Downloads tab.\n")
        self.assertFails("app_store", "notes.txt:3 mentions downloads")

    def test_the_apps_lead_to_no_other_way_to_pay(self):
        self.write("App/Features/Help.swift", 'let support = URL(string: "https://example.github.io/ondo-iptv/support.html")!\n')
        self.write("site/support.html", '<p>Help and contact, <a href="#fr">en français</a>.</p>\n')
        self.write("site/index.html", '<p>Support Ondo on <a href="https://ko-fi.com/example">Ko-fi</a>.</p>\n')
        self.assertPasses("app_store")
        self.write("site/support.html", '<header><a href="./">Ondo</a></header>\n')
        self.assertFails("app_store", "site/support.html:1: the apps open this page, so it must not link to ./")
        self.write("site/support.html", "<p>Help.</p>\n<p>Like Ondo? Make a donation.</p>\n")
        self.write("android/app/src/main/res/values/strings.xml", '<string name="tip">https://ko-fi.com/example</string>\n')
        self.write("App/Features/Support.swift", 'let page = URL(string: "https://buy.stripe.com/test_00example")!\n')
        self.write(".github/FUNDING.yml", "github: [example]\n")
        self.assertFails("app_store", "site/support.html:2: the apps open this page",
                         "android/app/src/main/res/values/strings.xml: the apps link to a way to pay",
                         "App/Features/Support.swift: the apps link to a way to pay",
                         ".github/FUNDING.yml")


@unittest.skipUnless(shutil.which("ruby"), "ruby is needed")
class ExternalGroupRequestTests(unittest.TestCase):
    """fastlane/Fastfile: the request that creates the external TestFlight group, evaluated by Ruby as the lane builds it."""

    def test_the_group_is_created_with_its_name_and_external_only(self):
        fastfile = (REPOSITORY / "fastlane/Fastfile").read_text(encoding="utf-8")
        start = fastfile.index("def new_external_group_body(app_id)")
        function = fastfile[start:fastfile.index("\nend\n", start) + 5]
        group = re.search(r'^EXTERNAL_GROUP = "([^"]+)"$', fastfile, re.MULTILINE).group(1)
        script = (f'require "json"\nEXTERNAL_GROUP = {json.dumps(group)}\n{function}\n'
                  'puts JSON.generate(new_external_group_body("APP-ID"))\n')
        result = subprocess.run(["ruby", "-e", script], capture_output=True, text=True, check=True)
        self.assertEqual(json.loads(result.stdout), {"data": {
            "type": "betaGroups",
            "attributes": {"name": group, "isInternalGroup": False},
            "relationships": {"app": {"data": {"type": "apps", "id": "APP-ID"}}}}})

