import unittest
import facility_translation_activate as setup


class ActivationTest(unittest.TestCase):
    def test_compose_anchor_is_unique(self):
        old = b"services:\n  api:\n    env_file:\n" + setup.ANCHOR
        new = setup.candidate(old)
        self.assertEqual(old + setup.ENTRY, new)
        for content in (old + setup.ANCHOR, b"services:\n", new):
            with self.assertRaises(ValueError):
                setup.candidate(content)

    def test_new_file_cannot_override_other_settings(self):
        data = "".join(f"{k}={v}\n" for k, v in setup.FLAGS.items()).encode()
        valid = data + b"JUSO_ENGLISH_API_KEY=abcd_1234/+==\n"
        self.assertEqual("abcd_1234/+==", setup.staged_values(valid)[setup.KEY])
        for content in (data, valid + b"OTHER_KEY=x\n", valid + valid,
                        valid.replace(b"1200", b"9000"), valid.replace(b"15000", b"15001"),
                        valid.replace(b"abcd", b"${OTHER}")):
            with self.assertRaises(ValueError):
                setup.staged_values(content)

    def test_only_api_environment_may_change(self):
        def manifest(env, image="original"):
            return {"services": {"api": {"environment": env}, "redis": {"image": image}}}

        before = manifest({"old": "stable"})
        after = manifest({"old": "stable", "new": "value"})
        setup.validate_render(before, after, {"new": "value"})
        for invalid in (before, manifest({"old": "stable", "new": "value"}, "new-image"),
                        manifest({"old": "changed", "new": "value"})):
            with self.assertRaises(ValueError):
                setup.validate_render(before, invalid, {"new": "value"})
        with self.assertRaises(ValueError):
            setup.validate_render(after, after, {"new": "value"})
